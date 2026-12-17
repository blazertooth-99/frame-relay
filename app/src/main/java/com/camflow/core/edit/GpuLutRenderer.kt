package com.camflow.core.edit

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/**
 * Abstraction for applying [XmpToneParams] and an optional 3D [CubeLut3D] to a [Bitmap].
 * Implementations MUST NOT mutate [source].
 */
fun interface BitmapEditRenderer {
    fun render(
        source: Bitmap,
        tone: XmpToneParams,
        lut: CubeLut3D?,
        lutIntensity: Float,
    ): Bitmap
}

/**
 * Deterministic CPU strip renderer processing [STRIP_HEIGHT] rows at a time so 33–45MP photos
 * never allocate a full-frame `IntArray`.
 */
class SoftwareQuickEditRenderer : BitmapEditRenderer {
    override fun render(
        source: Bitmap,
        tone: XmpToneParams,
        lut: CubeLut3D?,
        lutIntensity: Float,
    ): Bitmap {
        val clampedTone = tone.clamped()
        val safeIntensity = if (lutIntensity.isFinite()) lutIntensity.coerceIn(0f, 1f) else 0f
        if (clampedTone.isIdentity && (lut == null || safeIntensity <= EditRecipe.EPSILON)) {
            return source
        }

        val width = source.width
        val height = source.height
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val stripRows = minOf(STRIP_HEIGHT, height)
        val stripBuffer = IntArray(width * stripRows)

        try {
            var y = 0
            while (y < height) {
                val rows = minOf(STRIP_HEIGHT, height - y)
                source.getPixels(stripBuffer, 0, width, 0, y, width, rows)
                CubeLutEvaluator.applyToneAndLutToArgbPixels(
                    pixels = stripBuffer,
                    tone = clampedTone,
                    lut = lut,
                    lutIntensity = safeIntensity,
                    pixelCount = width * rows,
                )
                output.setPixels(stripBuffer, 0, width, 0, y, width, rows)
                y += rows
            }
            return output
        } catch (t: Throwable) {
            if (!output.isRecycled) output.recycle()
            throw t
        }
    }

    companion object {
        const val STRIP_HEIGHT: Int = 64
    }
}

/**
 * Offscreen OpenGL ES 3.0 (`EGL14` Pbuffer + `GL_TEXTURE_3D`) shader renderer for
 * hardware-accelerated XMP Basic Panel tone + `.cube` 3D LUT trilinear interpolation.
 *
 * Automatically falls back to [SoftwareQuickEditRenderer] when EGL/GLES30 is unavailable
 * or when image/LUT dimensions exceed GPU texture limits.
 */
class GpuLutRenderer(
    private val fallback: BitmapEditRenderer = SoftwareQuickEditRenderer(),
) : BitmapEditRenderer {

    override fun render(
        source: Bitmap,
        tone: XmpToneParams,
        lut: CubeLut3D?,
        lutIntensity: Float,
    ): Bitmap {
        val clampedTone = tone.clamped()
        val safeIntensity = if (lutIntensity.isFinite()) lutIntensity.coerceIn(0f, 1f) else 0f
        if (clampedTone.isIdentity && (lut == null || safeIntensity <= EditRecipe.EPSILON)) {
            return source
        }

        val gpuResult = tryRenderGpu(source, clampedTone, lut, safeIntensity)
        return gpuResult ?: fallback.render(source, clampedTone, lut, safeIntensity)
    }

    private fun tryRenderGpu(
        source: Bitmap,
        tone: XmpToneParams,
        lut: CubeLut3D?,
        lutIntensity: Float,
    ): Bitmap? {
        val width = source.width
        val height = source.height
        if (width <= 0 || height <= 0) return null

        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var displayInitialized = false
        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        var madeCurrent = false
        var program = 0
        var vertexShader = 0
        var fragmentShader = 0
        val textures = IntArray(2)
        val vbo = IntArray(1)
        var tempArgbCopy: Bitmap? = null
        var outputBitmap: Bitmap? = null

        return try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) return null

            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
            displayInitialized = true

            val configAttribs = intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (
                !EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
                numConfigs[0] <= 0 ||
                configs[0] == null
            ) {
                return null
            }

            val eglConfig = configs[0] ?: return null

            val contextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL14.EGL_NONE,
            )
            context = EGL14.eglCreateContext(display, eglConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
            if (context == EGL14.EGL_NO_CONTEXT) return null

            val surfaceAttribs = intArrayOf(
                EGL14.EGL_WIDTH, width,
                EGL14.EGL_HEIGHT, height,
                EGL14.EGL_NONE,
            )
            surface = EGL14.eglCreatePbufferSurface(display, eglConfig, surfaceAttribs, 0)
            if (surface == EGL14.EGL_NO_SURFACE) return null

            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null
            madeCurrent = true

            val maxTexSize = IntArray(1)
            val max3dTexSize = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTexSize, 0)
            GLES30.glGetIntegerv(GLES30.GL_MAX_3D_TEXTURE_SIZE, max3dTexSize, 0)
            if (width > maxTexSize[0] || height > maxTexSize[0]) return null
            if (lut != null && lut.size > max3dTexSize[0]) return null

            vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER_SRC)
            if (vertexShader == 0) return null
            fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER_SRC)
            if (fragmentShader == 0) return null

            program = GLES30.glCreateProgram()
            if (program == 0) return null
            GLES30.glAttachShader(program, vertexShader)
            GLES30.glAttachShader(program, fragmentShader)
            GLES30.glLinkProgram(program)
            val linkStatus = IntArray(1)
            GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)
            if (linkStatus[0] == 0) return null

            GLES30.glGenTextures(2, textures, 0)
            GLES30.glGenBuffers(1, vbo, 0)

            // Upload source bitmap to 2D texture unit 0
            val uploadBitmap = if (source.config == Bitmap.Config.ARGB_8888) {
                source
            } else {
                val copied = source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
                tempArgbCopy = copied
                copied
            }
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[0])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, uploadBitmap, 0)

            // Upload 3D LUT texture to texture unit 1 (GL_UNPACK_ALIGNMENT = 1 for 17/33/65 RGB8!)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, textures[1])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)

            val activeLut = lut != null && lutIntensity > EditRecipe.EPSILON
            if (activeLut && lut != null) {
                val lutBuffer = packLutToRgb8Buffer(lut)
                GLES30.glTexImage3D(
                    GLES30.GL_TEXTURE_3D,
                    0,
                    GLES30.GL_RGB8,
                    lut.size,
                    lut.size,
                    lut.size,
                    0,
                    GLES30.GL_RGB,
                    GLES30.GL_UNSIGNED_BYTE,
                    lutBuffer,
                )
            } else {
                val dummy = ByteBuffer.allocateDirect(3).apply {
                    put(0)
                    put(0)
                    put(0)
                    rewind()
                }
                GLES30.glTexImage3D(
                    GLES30.GL_TEXTURE_3D,
                    0,
                    GLES30.GL_RGB8,
                    1,
                    1,
                    1,
                    0,
                    GLES30.GL_RGB,
                    GLES30.GL_UNSIGNED_BYTE,
                    dummy,
                )
            }

            // Fullscreen quad VBO (pos.xy, tex.uv)
            val quadBuffer: FloatBuffer = ByteBuffer
                .allocateDirect(FULLSCREEN_QUAD.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(FULLSCREEN_QUAD)
                    position(0)
                }
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
            GLES30.glBufferData(
                GLES30.GL_ARRAY_BUFFER,
                FULLSCREEN_QUAD.size * 4,
                quadBuffer,
                GLES30.GL_STATIC_DRAW,
            )

            GLES30.glViewport(0, 0, width, height)
            GLES30.glUseProgram(program)

            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uSourceTexture"), 0)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uLutTexture"), 1)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uExposure"), tone.exposure)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uContrast"), tone.contrast)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uHighlights"), tone.highlights)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uShadows"), tone.shadows)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uWhites"), tone.whites)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uBlacks"), tone.blacks)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uTemperature"), tone.temperature)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uTint"), tone.tint)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uVibrance"), tone.vibrance)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uSaturation"), tone.saturation)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uLutEnabled"), if (activeLut) 1 else 0)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uLutIntensity"), if (activeLut) lutIntensity else 0f)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uLutSize"), (lut?.size ?: 1).toFloat())
            val dMin = lut?.domainMin ?: DEFAULT_DOMAIN_MIN
            val dMax = lut?.domainMax ?: DEFAULT_DOMAIN_MAX
            GLES30.glUniform3f(GLES30.glGetUniformLocation(program, "uDomainMin"), dMin[0], dMin[1], dMin[2])
            GLES30.glUniform3f(GLES30.glGetUniformLocation(program, "uDomainMax"), dMax[0], dMax[1], dMax[2])

            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)

            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            GLES30.glFinish()

            val pixelBytes = ByteBuffer
                .allocateDirect(width * height * 4)
                .order(ByteOrder.nativeOrder())
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
            GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixelBytes)
            pixelBytes.rewind()

            if (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
                return null
            }

            val renderedBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            outputBitmap = renderedBitmap
            renderedBitmap.copyPixelsFromBuffer(pixelBytes)
            renderedBitmap
        } catch (_: Throwable) {
            outputBitmap?.takeIf { !it.isRecycled }?.recycle()
            null
        } finally {
            tempArgbCopy?.takeIf { !it.isRecycled }?.recycle()
            if (madeCurrent) {
                runCatching {
                    if (textures[0] != 0 || textures[1] != 0) {
                        GLES30.glDeleteTextures(2, textures, 0)
                    }
                    if (vbo[0] != 0) {
                        GLES30.glDeleteBuffers(1, vbo, 0)
                    }
                    if (program != 0) {
                        GLES30.glDeleteProgram(program)
                    }
                    if (vertexShader != 0) {
                        GLES30.glDeleteShader(vertexShader)
                    }
                    if (fragmentShader != 0) {
                        GLES30.glDeleteShader(fragmentShader)
                    }
                }
                runCatching {
                    EGL14.eglMakeCurrent(
                        display,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT,
                    )
                }
            }
            if (displayInitialized) {
                if (surface != EGL14.EGL_NO_SURFACE) {
                    runCatching { EGL14.eglDestroySurface(display, surface) }
                }
                if (context != EGL14.EGL_NO_CONTEXT) {
                    runCatching { EGL14.eglDestroyContext(display, context) }
                }
                runCatching { EGL14.eglTerminate(display) }
            }
        }
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        if (shader == 0) return 0
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun packLutToRgb8Buffer(lut: CubeLut3D): ByteBuffer {
        val table = lut.table
        val buffer = ByteBuffer.allocateDirect(table.size)
        for (i in table.indices) {
            val byteVal = (table[i].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            buffer.put(byteVal.toByte())
        }
        buffer.rewind()
        return buffer
    }

    companion object {
        private val DEFAULT_DOMAIN_MIN = floatArrayOf(0f, 0f, 0f)
        private val DEFAULT_DOMAIN_MAX = floatArrayOf(1f, 1f, 1f)

        // Vertex positions (x, y) paired with UV (u, v) preserving Bitmap row-0 top orientation
        private val FULLSCREEN_QUAD = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f,
        )

        private const val VERTEX_SHADER_SRC = """#version 300 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;
out vec2 vTexCoord;
void main() {
    vTexCoord = aTexCoord;
    gl_Position = vec4(aPosition, 0.0, 1.0);
}
"""

        private const val FRAGMENT_SHADER_SRC = """#version 300 es
precision highp float;
precision highp sampler3D;

in vec2 vTexCoord;
out vec4 fragColor;

uniform sampler2D uSourceTexture;
uniform sampler3D uLutTexture;

uniform float uExposure;
uniform float uContrast;
uniform float uHighlights;
uniform float uShadows;
uniform float uWhites;
uniform float uBlacks;
uniform float uTemperature;
uniform float uTint;
uniform float uVibrance;
uniform float uSaturation;

uniform int uLutEnabled;
uniform float uLutIntensity;
uniform float uLutSize;
uniform vec3 uDomainMin;
uniform vec3 uDomainMax;

void main() {
    vec4 texel = texture(uSourceTexture, vTexCoord);
    vec3 color = clamp(texel.rgb, 0.0, 1.0);

    // 1. Exposure (EV stops)
    if (abs(uExposure) > 0.0001) {
        color *= exp2(uExposure);
    }

    // 2. White Balance (Temperature & Tint)
    if (abs(uTemperature) > 0.0001 || abs(uTint) > 0.0001) {
        float temp = uTemperature / 100.0;
        float tint = uTint / 100.0;
        vec3 wbGain = max(
            vec3(
                1.0 + temp * 0.25 + tint * 0.08,
                1.0 - tint * 0.20,
                1.0 - temp * 0.25 + tint * 0.08
            ),
            vec3(0.1)
        );
        color *= wbGain;
    }
    color = clamp(color, 0.0, 1.0);

    // 3. Contrast pivot around 0.5
    if (abs(uContrast) > 0.0001) {
        float cFactor = 1.0 + (uContrast / 100.0) * 0.65;
        color = clamp((color - 0.5) * cFactor + 0.5, 0.0, 1.0);
    }

    // 4. Luminance-masked Highlights / Shadows / Whites / Blacks
    if (abs(uHighlights) > 0.0001 || abs(uShadows) > 0.0001 || abs(uWhites) > 0.0001 || abs(uBlacks) > 0.0001) {
        float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
        float hlMask = smoothstep(0.45, 0.95, luma);
        float shMask = 1.0 - smoothstep(0.05, 0.55, luma);
        float whMask = smoothstep(0.75, 1.0, luma);
        float blMask = 1.0 - smoothstep(0.0, 0.25, luma);
        float toneDelta =
            (uHighlights / 100.0) * 0.28 * hlMask +
            (uShadows / 100.0) * 0.28 * shMask +
            (uWhites / 100.0) * 0.22 * whMask +
            (uBlacks / 100.0) * 0.22 * blMask;
        color = clamp(color + vec3(toneDelta), 0.0, 1.0);
    }

    // 5. Vibrance
    if (abs(uVibrance) > 0.0001) {
        float maxC = max(color.r, max(color.g, color.b));
        float minC = min(color.r, min(color.g, color.b));
        float sat = maxC - minC;
        float avg = (color.r + color.g + color.b) / 3.0;
        float vibAmount = (uVibrance / 100.0) * (1.0 - sat) * 0.85;
        color = clamp(color + (color - vec3(avg)) * vibAmount, 0.0, 1.0);
    }

    // 6. Global Saturation
    if (abs(uSaturation) > 0.0001) {
        float satLuma = dot(color, vec3(0.2126, 0.7152, 0.0722));
        float satFactor = max(1.0 + uSaturation / 100.0, 0.0);
        color = clamp(vec3(satLuma) + (color - vec3(satLuma)) * satFactor, 0.0, 1.0);
    }

    // 7. Hardware trilinear 3D LUT with half-texel inset
    if (uLutEnabled == 1 && uLutIntensity > 0.0001) {
        vec3 normCoord = clamp((color - uDomainMin) / max(uDomainMax - uDomainMin, vec3(0.00001)), 0.0, 1.0);
        vec3 lutCoord = (normCoord * (uLutSize - 1.0) + 0.5) / uLutSize;
        vec3 lutColor = texture(uLutTexture, lutCoord).rgb;
        color = mix(color, lutColor, clamp(uLutIntensity, 0.0, 1.0));
    }

    fragColor = vec4(clamp(color, 0.0, 1.0), texel.a);
}
"""
    }
}
