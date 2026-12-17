package com.camflow.core.hardware

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Transport boundary for PTP wire operations so unit tests can inject mock burst streams.
 */
interface PtpTransport : Closeable {
    fun openSession(sessionId: Int): Boolean
    fun readNextEvent(timeoutMs: Int): ByteArray?
    fun getObjectInfo(handle: Int): ByteArray?
    fun getObjectBytes(handle: Int): ByteArray?
}

/**
 * Android USB-C OTG bulk/interrupt PTP transport handling multi-packet reads via container header length.
 */
class UsbBulkPtpTransport(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val bulkOut: UsbEndpoint,
    private val bulkIn: UsbEndpoint,
    private val interruptIn: UsbEndpoint?,
    private val transferTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
) : PtpTransport {

    private var transactionId: Int = 0

    @Volatile
    private var sessionOpen: Boolean = false

    @Volatile
    private var closed: Boolean = false

    val isClosed: Boolean
        get() = closed

    override fun openSession(sessionId: Int): Boolean {
        if (closed) return false
        // ISO 15740 §9.3.1: OpenSession MUST use TransactionID = 0.
        transactionId = 0
        val cmd = PtpPacketCodec.encodeCommand(PtpConstants.OP_OPEN_SESSION, 0, sessionId)
        if (!writeBulk(cmd)) return false
        val response = readBulkContainer() ?: return false
        val code = PtpPacketCodec.decodeResponseCode(response) ?: return false
        val ok = code == PtpConstants.RESP_OK || code == PtpConstants.RESP_SESSION_ALREADY_OPEN
        if (ok) sessionOpen = true
        return ok
    }

    override fun readNextEvent(timeoutMs: Int): ByteArray? {
        if (closed) return null
        val endpoint = interruptIn ?: return null
        val buffer = ByteArray(endpoint.maxPacketSize.coerceAtLeast(64))
        val read = connection.bulkTransfer(endpoint, buffer, buffer.size, timeoutMs)
        if (read <= 0) return null
        return buffer.copyOf(read)
    }

    override fun getObjectInfo(handle: Int): ByteArray? {
        if (closed) return null
        val txId = nextTransactionId()
        val cmd = PtpPacketCodec.encodeCommand(PtpConstants.OP_GET_OBJECT_INFO, txId, handle)
        if (!writeBulk(cmd)) return null
        val firstContainer = readBulkContainer() ?: return null
        if (PtpPacketCodec.decodeContainerType(firstContainer) != PtpConstants.TYPE_DATA) {
            return null
        }
        val response = readBulkContainer() ?: return null
        if (PtpPacketCodec.decodeResponseCode(response) != PtpConstants.RESP_OK) return null
        return firstContainer
    }

    override fun getObjectBytes(handle: Int): ByteArray? {
        if (closed) return null
        val txId = nextTransactionId()
        val cmd = PtpPacketCodec.encodeCommand(PtpConstants.OP_GET_OBJECT, txId, handle)
        if (!writeBulk(cmd)) return null
        val firstContainer = readBulkContainer() ?: return null
        if (PtpPacketCodec.decodeContainerType(firstContainer) != PtpConstants.TYPE_DATA) {
            return null
        }
        val response = readBulkContainer() ?: return null
        if (PtpPacketCodec.decodeResponseCode(response) != PtpConstants.RESP_OK) return null
        return PtpPacketCodec.extractDataPayload(firstContainer)
    }

    override fun close() {
        if (closed) return
        closed = true
        if (sessionOpen) {
            runCatching {
                val cmd = PtpPacketCodec.encodeCommand(
                    PtpConstants.OP_CLOSE_SESSION,
                    nextTransactionId(),
                )
                if (writeBulk(cmd)) {
                    connection.bulkTransfer(
                        bulkIn,
                        ByteArray(CLOSE_DRAIN_BUFFER_BYTES),
                        CLOSE_DRAIN_BUFFER_BYTES,
                        CLOSE_DRAIN_TIMEOUT_MS,
                    )
                }
            }
            sessionOpen = false
        }
        runCatching { connection.releaseInterface(usbInterface) }
        runCatching { connection.close() }
    }

    private fun nextTransactionId(): Int {
        var next = transactionId + 1
        if (next == 0 || next == -1) {
            next = 1
        }
        transactionId = next
        return next
    }

    private fun writeBulk(bytes: ByteArray): Boolean {
        var offset = 0
        while (offset < bytes.size) {
            val written = connection.bulkTransfer(
                bulkOut,
                bytes,
                offset,
                bytes.size - offset,
                transferTimeoutMs,
            )
            if (written <= 0) return false
            offset += written
        }
        return true
    }

    private fun readBulkContainer(): ByteArray? {
        val chunkSize = bulkIn.maxPacketSize.coerceAtLeast(DEFAULT_CHUNK_SIZE)
        val firstChunk = ByteArray(chunkSize)
        var firstRead = connection.bulkTransfer(bulkIn, firstChunk, firstChunk.size, transferTimeoutMs)
        // USB Still Image devices send a trailing Zero-Length Packet (ZLP, 0 bytes) after
        // maxPacketSize-aligned DATA containers; consume one ZLP before reading the next container.
        if (firstRead == 0) {
            firstRead = connection.bulkTransfer(bulkIn, firstChunk, firstChunk.size, transferTimeoutMs)
        }
        if (firstRead < PtpConstants.HEADER_SIZE) return null

        val totalLength = PtpPacketCodec.decodeContainerLength(firstChunk) ?: return null
        if (totalLength < PtpConstants.HEADER_SIZE || totalLength > MAX_CONTAINER_BYTES) {
            return null
        }

        val result = ByteArray(totalLength)
        val initialCopy = minOf(firstRead, totalLength)
        firstChunk.copyInto(result, destinationOffset = 0, startIndex = 0, endIndex = initialCopy)

        var received = initialCopy
        while (received < totalLength) {
            val toRead = minOf(chunkSize, totalLength - received)
            val n = connection.bulkTransfer(bulkIn, result, received, toRead, transferTimeoutMs)
            if (n <= 0) return null
            received += n
        }
        return result
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 5_000
        private const val DEFAULT_CHUNK_SIZE = 16_384
        private const val MAX_CONTAINER_BYTES = 100 * 1024 * 1024
        private const val CLOSE_DRAIN_BUFFER_BYTES = 64
        private const val CLOSE_DRAIN_TIMEOUT_MS = 200

        fun fromDevice(
            connection: UsbDeviceConnection,
            device: UsbDevice,
            transferTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
        ): UsbBulkPtpTransport? {
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass != PtpConstants.USB_CLASS_STILL_IMAGE) continue

                var bulkOut: UsbEndpoint? = null
                var bulkIn: UsbEndpoint? = null
                var interruptIn: UsbEndpoint? = null

                for (e in 0 until intf.endpointCount) {
                    val endpoint = intf.getEndpoint(e)
                    when (endpoint.type) {
                        UsbConstants.USB_ENDPOINT_XFER_BULK -> {
                            if (endpoint.direction == UsbConstants.USB_DIR_OUT) {
                                bulkOut = endpoint
                            } else if (endpoint.direction == UsbConstants.USB_DIR_IN) {
                                bulkIn = endpoint
                            }
                        }

                        UsbConstants.USB_ENDPOINT_XFER_INT -> {
                            if (endpoint.direction == UsbConstants.USB_DIR_IN) {
                                interruptIn = endpoint
                            }
                        }
                    }
                }

                if (bulkOut != null && bulkIn != null && connection.claimInterface(intf, true)) {
                    return UsbBulkPtpTransport(
                        connection = connection,
                        usbInterface = intf,
                        bulkOut = bulkOut,
                        bulkIn = bulkIn,
                        interruptIn = interruptIn,
                        transferTimeoutMs = transferTimeoutMs,
                    )
                }
            }
            return null
        }
    }
}

data class CapturedPhotoEvent(
    val eventId: Long,
    val fileName: String,
    val captureDateKey: String,
    val localFullPath: String,
    val thumbPath: String?,
    val fullFileSizeBytes: Long,
    val thumbFileSizeBytes: Long,
    val exifJson: String,
    val capturedAtMillis: Long,
)

/**
 * Custom Kotlin PTP capture engine:
 * ObjectAdded -> GetObjectInfo -> JPG-only filter (skip RAW before transfer) -> GetObject -> atomic write -> EXIF + optional thumb.
 */
class UsbPtpEngine(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultExifExtractor: (File, Long) -> ExtractedExif = { file, now ->
        ExifDateExtractor.extractFromFile(file, now)
    },
) {
    private val _capturedPhotos = MutableSharedFlow<CapturedPhotoEvent>(extraBufferCapacity = 64)
    val capturedPhotos: SharedFlow<CapturedPhotoEvent> = _capturedPhotos.asSharedFlow()

    suspend fun processObjectAddedEvent(
        eventBytes: ByteArray,
        transport: PtpTransport,
        eventId: Long,
        originalsDir: File,
        thumbsDir: File,
        nowMillis: Long,
        thumbnailGenerator: ((File, File) -> File?)? = null,
        exifExtractor: ((File, Long) -> ExtractedExif)? = null,
    ): CapturedPhotoEvent? {
        val objectHandle = PtpPacketCodec.decodeObjectAddedHandle(eventBytes) ?: return null

        val infoBytes = withContext(ioDispatcher) { transport.getObjectInfo(objectHandle) } ?: return null
        val objectInfo = PtpPacketCodec.decodeObjectInfo(objectHandle, infoBytes) ?: return null

        // Non-negotiable invariant: reject RAW/video BEFORE requesting object bytes over USB.
        if (!PtpFormatFilter.isSupportedJpg(objectInfo.fileName, objectInfo.objectFormat)) {
            return null
        }

        val imageBytes = withContext(ioDispatcher) { transport.getObjectBytes(objectHandle) } ?: return null
        if (imageBytes.isEmpty()) return null

        val captured = withContext(ioDispatcher) {
            if (!originalsDir.exists()) originalsDir.mkdirs()
            val targetFile = resolveUniqueTargetFile(
                originalsDir = originalsDir,
                rawFileName = objectInfo.fileName,
                objectHandle = objectHandle,
                nowMillis = nowMillis,
            )
            writeAtomically(targetFile, imageBytes)

            val extractedExif = (exifExtractor ?: defaultExifExtractor).invoke(targetFile, nowMillis)
            val thumbFile = thumbnailGenerator?.let { generator ->
                if (!thumbsDir.exists()) thumbsDir.mkdirs()
                generator(targetFile, thumbsDir)
            }

            CapturedPhotoEvent(
                eventId = eventId,
                fileName = targetFile.name,
                captureDateKey = extractedExif.captureDateKey,
                localFullPath = targetFile.absolutePath,
                thumbPath = thumbFile?.absolutePath,
                fullFileSizeBytes = targetFile.length(),
                thumbFileSizeBytes = thumbFile?.length() ?: 0L,
                exifJson = extractedExif.toJson(),
                capturedAtMillis = nowMillis,
            )
        }

        _capturedPhotos.emit(captured)
        return captured
    }

    fun startCaptureLoop(
        scope: CoroutineScope,
        transport: PtpTransport,
        vendorProfile: CameraVendorProfile,
        eventId: Long,
        originalsDir: File,
        thumbsDir: File,
        sessionId: Int = 1,
        eventPollTimeoutMs: Int = 1_000,
        clock: () -> Long = { System.currentTimeMillis() },
        thumbnailGenerator: ((File, File) -> File?)? = null,
        exifExtractor: ((File, Long) -> ExtractedExif)? = null,
        onError: ((Throwable) -> Unit)? = null,
    ): Job = scope.launch(ioDispatcher) {
        try {
            val sessionOpened = transport.openSession(sessionId)
            if (!sessionOpened) {
                onError?.invoke(IllegalStateException("Failed to open PTP session $sessionId"))
                return@launch
            }

            var consecutiveFastNulls = 0
            while (isActive) {
                if (transport is UsbBulkPtpTransport && transport.isClosed) break
                val pollStartNs = System.nanoTime()
                val eventBytes = transport.readNextEvent(eventPollTimeoutMs)
                if (eventBytes == null) {
                    val elapsedMs = (System.nanoTime() - pollStartNs) / 1_000_000L
                    if (elapsedMs < FAST_NULL_THRESHOLD_MS) {
                        consecutiveFastNulls++
                        val backoffMs = (FAST_NULL_BACKOFF_BASE_MS * consecutiveFastNulls)
                            .coerceAtMost(FAST_NULL_BACKOFF_MAX_MS)
                        delay(backoffMs)
                    } else {
                        consecutiveFastNulls = 0
                    }
                    continue
                }
                consecutiveFastNulls = 0

                if (vendorProfile.objectAddedDelayMs > 0L &&
                    PtpPacketCodec.decodeObjectAddedHandle(eventBytes) != null
                ) {
                    delay(vendorProfile.objectAddedDelayMs)
                }
                processObjectAddedEvent(
                    eventBytes = eventBytes,
                    transport = transport,
                    eventId = eventId,
                    originalsDir = originalsDir,
                    thumbsDir = thumbsDir,
                    nowMillis = clock(),
                    thumbnailGenerator = thumbnailGenerator,
                    exifExtractor = exifExtractor,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            onError?.invoke(t)
        }
    }

    private fun resolveUniqueTargetFile(
        originalsDir: File,
        rawFileName: String,
        objectHandle: Int,
        nowMillis: Long,
    ): File {
        val baseOnly = rawFileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace("..", "")
            .trim()
            .trimEnd('.')
        val normalizedName = when {
            baseOnly.isEmpty() -> "IMG_${objectHandle}_$nowMillis.jpg"
            baseOnly.lastIndexOf('.') <= 0 -> "$baseOnly.jpg"
            else -> baseOnly
        }

        val initial = File(originalsDir, normalizedName)
        if (!initial.exists()) return initial

        val dotIdx = normalizedName.lastIndexOf('.')
        val stem = normalizedName.substring(0, dotIdx)
        val ext = normalizedName.substring(dotIdx)
        return File(originalsDir, "${stem}_${objectHandle}_$nowMillis$ext")
    }

    private fun writeAtomically(targetFile: File, data: ByteArray) {
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(data)
                fos.fd.sync()
            }
            if (!tempFile.renameTo(targetFile)) {
                if (targetFile.exists() && targetFile.delete() && tempFile.renameTo(targetFile)) {
                    return
                }
                throw IllegalStateException("Atomic rename failed for ${targetFile.absolutePath}")
            }
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }

    companion object {
        private const val FAST_NULL_THRESHOLD_MS = 50L
        private const val FAST_NULL_BACKOFF_BASE_MS = 50L
        private const val FAST_NULL_BACKOFF_MAX_MS = 250L
    }
}
