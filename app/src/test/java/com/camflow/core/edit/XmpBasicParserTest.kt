package com.camflow.core.edit

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class XmpBasicParserTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `parses valid Lightroom XMP with attribute syntax and Kelvin temperature mapping`() {
        val xmp = """
            <?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description
                  xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/"
                  crs:Exposure2012="+0.75"
                  crs:Contrast2012="+18"
                  crs:Highlights2012="-42"
                  crs:Shadows2012="+35"
                  crs:Whites2012="+12"
                  crs:Blacks2012="-16"
                  crs:Temperature="6400"
                  crs:Tint="+8"
                  crs:Vibrance="+22"
                  crs:Saturation="-6" />
              </rdf:RDF>
            </x:xmpmeta>
            <?xpacket end="w"?>
        """.trimIndent()

        val result = XmpBasicParser.parse(xmp)
        assertTrue(result.isSuccess)
        val tone = result.getOrThrow()

        assertEquals(0.75f, tone.exposure, 1e-4f)
        assertEquals(18f, tone.contrast, 1e-4f)
        assertEquals(-42f, tone.highlights, 1e-4f)
        assertEquals(35f, tone.shadows, 1e-4f)
        assertEquals(12f, tone.whites, 1e-4f)
        assertEquals(-16f, tone.blacks, 1e-4f)
        // (6400 - 5500) / 45 = +20.0
        assertEquals(20.0f, tone.temperature, 1e-4f)
        assertEquals(8f, tone.tint, 1e-4f)
        assertEquals(22f, tone.vibrance, 1e-4f)
        assertEquals(-6f, tone.saturation, 1e-4f)
    }

    @Test
    fun `parses child-element syntax with custom namespace prefix and IncrementalTemperature precedence`() {
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description xmlns:camraw="http://ns.adobe.com/camera-raw-settings/1.0/">
                  <camraw:Exposure2012>-0.50</camraw:Exposure2012>
                  <camraw:Contrast2012>25</camraw:Contrast2012>
                  <camraw:Temperature>7300</camraw:Temperature>
                  <camraw:IncrementalTemperature>-14</camraw:IncrementalTemperature>
                  <camraw:Tint>+10</camraw:Tint>
                  <camraw:IncrementalTint>-5</camraw:IncrementalTint>
                  <camraw:Saturation>+15</camraw:Saturation>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        val file = File(tempDir, "custom_ns.xmp").apply { writeText(xmp, Charsets.UTF_8) }
        val result = XmpBasicParser.parseFile(file)
        assertTrue(result.isSuccess)
        val tone = result.getOrThrow()

        assertEquals(-0.5f, tone.exposure, 1e-4f)
        assertEquals(25f, tone.contrast, 1e-4f)
        assertEquals(-14f, tone.temperature, 1e-4f)
        assertEquals(-5f, tone.tint, 1e-4f)
        assertEquals(15f, tone.saturation, 1e-4f)
        assertEquals(0f, tone.highlights, 1e-4f)
        assertEquals(0f, tone.shadows, 1e-4f)
        assertEquals(0f, tone.whites, 1e-4f)
        assertEquals(0f, tone.blacks, 1e-4f)
        assertEquals(0f, tone.vibrance, 1e-4f)
    }

    @Test
    fun `parses partial XMP preset with defaults of 0f for omitted tags`() {
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description
                  xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/"
                  crs:Exposure2012="+1.25"
                  crs:Shadows2012="+40" />
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        val tone = XmpBasicParser.parse(xmp).getOrThrow()
        assertEquals(1.25f, tone.exposure, 1e-4f)
        assertEquals(40f, tone.shadows, 1e-4f)
        assertEquals(0f, tone.contrast, 1e-4f)
        assertEquals(0f, tone.highlights, 1e-4f)
        assertEquals(0f, tone.whites, 1e-4f)
        assertEquals(0f, tone.blacks, 1e-4f)
        assertEquals(0f, tone.temperature, 1e-4f)
        assertEquals(0f, tone.tint, 1e-4f)
        assertEquals(0f, tone.vibrance, 1e-4f)
        assertEquals(0f, tone.saturation, 1e-4f)
    }

    @Test
    fun `rejects blank, malformed XML, non-XMP XML, missing Camera Raw tags, and XXE DOCTYPE`() {
        val invalidInputs = listOf(
            "   \n\t ",
            "<x:xmpmeta><rdf:RDF><unclosed>",
            "<settings><exposure>1.0</exposure></settings>",
            """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description xmlns:dc="http://purl.org/dc/elements/1.1/" dc:title="No CRS"/>
              </rdf:RDF>
            </x:xmpmeta>
            """.trimIndent(),
            """
            <?xml version="1.0"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/" crs:Exposure2012="+1.0"/>
              </rdf:RDF>
            </x:xmpmeta>
            """.trimIndent(),
            """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/" crs:Exposure2012="not_a_number"/>
              </rdf:RDF>
            </x:xmpmeta>
            """.trimIndent(),
        )

        for (payload in invalidInputs) {
            val result = XmpBasicParser.parse(payload)
            assertTrue(result.isFailure, "Expected failure for payload: ${payload.take(60)}")
            assertInstanceOf(XmpParseException::class.java, result.exceptionOrNull())
        }
    }

    @Test
    fun `ignores non-Camera-Raw namespace attributes like exif Saturation and exifEX Temperature`() {
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description
                  xmlns:exif="http://ns.adobe.com/exif/1.0/"
                  xmlns:exifEX="http://cipa.jp/exif/1.0/"
                  xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/"
                  exif:Saturation="Normal"
                  exifEX:Temperature="25.0"
                  crs:Saturation="+12"
                  crs:Temperature="6400" />
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        val tone = XmpBasicParser.parse(xmp).getOrThrow()
        assertEquals(12f, tone.saturation, 1e-4f)
        assertEquals(20f, tone.temperature, 1e-4f)
    }

    @Test
    fun `ignores nested crs Look rdf Description blocks in Lightroom 7_3+ presets`() {
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description
                  xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/"
                  crs:Exposure2012="+0.85"
                  crs:Contrast2012="+22">
                  <crs:Look>
                    <rdf:Description crs:Name="Adobe Color">
                      <crs:Parameters>
                        <rdf:Description
                          crs:Exposure2012="0"
                          crs:Contrast2012="-50"
                          crs:Saturation="-100" />
                      </crs:Parameters>
                    </rdf:Description>
                  </crs:Look>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        val tone = XmpBasicParser.parse(xmp).getOrThrow()
        assertEquals(0.85f, tone.exposure, 1e-4f)
        assertEquals(22f, tone.contrast, 1e-4f)
        assertEquals(0f, tone.saturation, 1e-4f)
    }
}
