package com.camflow.core.edit

import java.io.File
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException

class XmpParseException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Pure-JVM defensive Adobe Lightroom / Camera Raw `.xmp` Basic Panel parser.
 *
 * Security & compatibility:
 * - Blocks XXE / DOCTYPE / ENTITY expansion unconditionally before and during DOM parsing.
 * - Supports both attribute syntax (`<rdf:Description crs:Exposure2012="+0.75"/>`)
 *   and child-element syntax (`<crs:Exposure2012>+0.75</crs:Exposure2012>`).
 * - Matches Camera Raw tags by XML local name across any namespace prefix (`crs:`, custom, or URI).
 */
object XmpBasicParser {

    private const val CAMERA_RAW_NS_URI = "http://ns.adobe.com/camera-raw-settings/1.0/"
    private const val MAX_XMP_FILE_BYTES: Long = 2L * 1024L * 1024L

    private val FORBIDDEN_XML_CONSTRUCTS = Regex("""<!\s*(DOCTYPE|ENTITY)\b""", RegexOption.IGNORE_CASE)

    fun parseFile(file: File): Result<XmpToneParams> {
        if (!file.exists() || !file.isFile) {
            return Result.failure(XmpParseException("XMP file does not exist: ${file.absolutePath}"))
        }
        if (file.length() > MAX_XMP_FILE_BYTES) {
            return Result.failure(
                XmpParseException("XMP file exceeds max allowed size (${MAX_XMP_FILE_BYTES} bytes)"),
            )
        }
        val content = try {
            file.readText(Charsets.UTF_8)
        } catch (t: Throwable) {
            return Result.failure(XmpParseException("Failed to read XMP file: ${file.name}", t))
        }
        return parse(content)
    }

    fun parse(xmpContent: String): Result<XmpToneParams> {
        if (xmpContent.length > MAX_XMP_FILE_BYTES) {
            return Result.failure(
                XmpParseException("XMP content exceeds max allowed size ($MAX_XMP_FILE_BYTES chars)"),
            )
        }
        val cleaned = xmpContent.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) {
            return Result.failure(XmpParseException("XMP content is blank"))
        }
        if (FORBIDDEN_XML_CONSTRUCTS.containsMatchIn(cleaned)) {
            return Result.failure(XmpParseException("DOCTYPE and ENTITY declarations are forbidden in XMP"))
        }

        val document = try {
            val factory = createSecureDocumentBuilderFactory()
            val builder = factory.newDocumentBuilder()
            // Suppress default stderr logging on malformed XML while still failing strictly
            builder.setErrorHandler(
                object : ErrorHandler {
                    override fun warning(exception: SAXParseException) = Unit
                    override fun error(exception: SAXParseException) = throw exception
                    override fun fatalError(exception: SAXParseException) = throw exception
                },
            )
            builder.parse(InputSource(StringReader(cleaned)))
        } catch (t: Throwable) {
            return Result.failure(XmpParseException("Malformed XMP XML: ${t.message}", t))
        }

        val root = document.documentElement
            ?: return Result.failure(XmpParseException("XMP document has no root element"))

        var hasXmpOrRdfContainer = false
        val descriptions = ArrayList<Element>()

        fun collectStructure(element: Element) {
            val local = localNameOf(element)
            if (local == "xmpmeta") {
                hasXmpOrRdfContainer = true
            }
            if (local == "RDF") {
                hasXmpOrRdfContainer = true
                val children = element.childNodes
                for (i in 0 until children.length) {
                    val child = children.item(i)
                    if (child.nodeType == Node.ELEMENT_NODE) {
                        val childEl = child as Element
                        if (localNameOf(childEl) == "Description") {
                            descriptions.add(childEl)
                        }
                    }
                }
                return
            }
            val children = element.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i)
                if (child.nodeType == Node.ELEMENT_NODE) {
                    collectStructure(child as Element)
                }
            }
        }

        collectStructure(root)

        if (!hasXmpOrRdfContainer || descriptions.isEmpty()) {
            return Result.failure(
                XmpParseException("XML is not a valid XMP preset (missing <xmpmeta>/<RDF>/<Description>)"),
            )
        }

        var exposure = 0f
        var contrast = 0f
        var highlights = 0f
        var shadows = 0f
        var whites = 0f
        var blacks = 0f
        var rawTemperature: Float? = null
        var incrementalTemperature: Float? = null
        var rawTint: Float? = null
        var incrementalTint: Float? = null
        var vibrance = 0f
        var saturation = 0f
        var foundCameraRawTag = false

        fun applyField(localName: String, rawValue: String, namespaceUri: String?, prefix: String?) {
            val trimmed = rawValue.trim()
            if (trimmed.isEmpty()) return

            val isCameraRawNs = namespaceUri == CAMERA_RAW_NS_URI || prefix == "crs"
            if (!isCameraRawNs) return

            when (localName) {
                "Exposure2012" -> {
                    exposure = parseFiniteFloat(localName, trimmed)
                    foundCameraRawTag = true
                }
                "Contrast2012" -> {
                    contrast = parseFiniteFloat(localName, trimmed)
                    foundCameraRawTag = true
                }
                "Highlights2012" -> {
                    highlights = parseFiniteFloat(localName, trimmed)
                    foundCameraRawTag = true
                }
                "Shadows2012" -> {
                    shadows = parseFiniteFloat(localName, trimmed)
                    foundCameraRawTag = true
                }
                "Whites2012" -> {
                    whites = parseFiniteFloat(localName, trimmed)
                    foundCameraRawTag = true
                }
                "Blacks2012" -> {
                    blacks = parseFiniteFloat(localName, trimmed)
                    foundCameraRawTag = true
                }
                "Temperature" -> {
                    rawTemperature = parseFiniteFloat(localName, trimmed)
                    foundCameraRawTag = true
                }
                "IncrementalTemperature" -> {
                    incrementalTemperature = parseFiniteFloat(localName, trimmed)
                    foundCameraRawTag = true
                }
                "Tint" -> {
                    rawTint = parseFiniteFloat(localName, trimmed)
                    foundCameraRawTag = true
                }
                "IncrementalTint" -> {
                    incrementalTint = parseFiniteFloat(localName, trimmed)
                    foundCameraRawTag = true
                }
                "Vibrance" -> {
                    vibrance = parseFiniteFloat(localName, trimmed)
                    foundCameraRawTag = true
                }
                "Saturation" -> {
                    saturation = parseFiniteFloat(localName, trimmed)
                    foundCameraRawTag = true
                }
                else -> {
                    if (isCameraRawNs && localName != "xmlns") {
                        foundCameraRawTag = true
                    }
                }
            }
        }

        try {
            for (description in descriptions) {
                val attrs = description.attributes
                for (i in 0 until attrs.length) {
                    val attr = attrs.item(i)
                    val nodeName = attr.nodeName
                    if (nodeName == "xmlns" || nodeName.startsWith("xmlns:")) continue
                    val local = attr.localName ?: nodeName.substringAfter(':')
                    val prefix = attr.prefix ?: nodeName.substringBefore(':', missingDelimiterValue = "")
                        .takeIf { it.isNotEmpty() }
                    applyField(local, attr.nodeValue.orEmpty(), attr.namespaceURI, prefix)
                }

                val children = description.childNodes
                for (i in 0 until children.length) {
                    val child = children.item(i)
                    if (child.nodeType != Node.ELEMENT_NODE) continue
                    val childEl = child as Element
                    if (hasChildElements(childEl)) continue
                    val local = localNameOf(childEl)
                    val prefix = childEl.prefix ?: childEl.nodeName.substringBefore(':', missingDelimiterValue = "")
                        .takeIf { it.isNotEmpty() }
                    applyField(local, childEl.textContent.orEmpty(), childEl.namespaceURI, prefix)
                }
            }
        } catch (e: XmpParseException) {
            return Result.failure(e)
        }

        if (!foundCameraRawTag) {
            return Result.failure(
                XmpParseException("XMP preset contains no Camera Raw attributes or tone parameters"),
            )
        }

        val resolvedTemperature = when {
            incrementalTemperature != null -> incrementalTemperature!!.coerceIn(-100f, 100f)
            rawTemperature != null -> mapTemperature(rawTemperature!!)
            else -> 0f
        }
        val resolvedTint = (incrementalTint ?: rawTint ?: 0f).coerceIn(-100f, 100f)

        val params = XmpToneParams(
            exposure = exposure,
            contrast = contrast,
            highlights = highlights,
            shadows = shadows,
            whites = whites,
            blacks = blacks,
            temperature = resolvedTemperature,
            tint = resolvedTint,
            vibrance = vibrance,
            saturation = saturation,
        ).clamped()

        return Result.success(params)
    }

    internal fun mapTemperature(raw: Float): Float =
        if (raw in 1000f..50000f) {
            ((raw - 5500f) / 45f).coerceIn(-100f, 100f)
        } else {
            raw.coerceIn(-100f, 100f)
        }

    private fun parseFiniteFloat(tagName: String, raw: String): Float {
        val parsed = raw.toFloatOrNull()
            ?: throw XmpParseException("Invalid numeric value '$raw' for XMP tag '$tagName'")
        if (!parsed.isFinite()) {
            throw XmpParseException("Non-finite value '$raw' for XMP tag '$tagName'")
        }
        return parsed
    }

    private fun localNameOf(element: Element): String =
        element.localName ?: element.nodeName.substringAfter(':')

    private fun hasChildElements(element: Element): Boolean {
        val children = element.childNodes
        for (i in 0 until children.length) {
            if (children.item(i).nodeType == Node.ELEMENT_NODE) return true
        }
        return false
    }

    private fun createSecureDocumentBuilderFactory(): DocumentBuilderFactory {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isExpandEntityReferences = false
        factory.isXIncludeAware = false

        setFeatureIfSupported(factory, XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeatureIfSupported(factory, "http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeatureIfSupported(factory, "http://xml.org/sax/features/external-general-entities", false)
        setFeatureIfSupported(factory, "http://xml.org/sax/features/external-parameter-entities", false)
        setFeatureIfSupported(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        return factory
    }

    private fun setFeatureIfSupported(
        factory: DocumentBuilderFactory,
        feature: String,
        value: Boolean,
    ) {
        try {
            factory.setFeature(feature, value)
        } catch (_: ParserConfigurationException) {
            // Some Android XML parsers do not recognize Xerces-specific feature URIs;
            // pre-parse FORBIDDEN_XML_CONSTRUCTS check still rejects DOCTYPE/ENTITY.
        }
    }
}
