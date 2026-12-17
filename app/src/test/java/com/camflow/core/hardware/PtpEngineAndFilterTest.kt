package com.camflow.core.hardware

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PtpEngineAndFilterTest {

    @Test
    fun `encodeCommand serializes little-endian header and parameters`() {
        val bytes = PtpPacketCodec.encodeCommand(
            opcode = PtpConstants.OP_GET_OBJECT_INFO,
            transactionId = 42,
            0x0001_0007,
        )

        assertEquals(16, bytes.size)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(16, buf.getInt(0))
        assertEquals(PtpConstants.TYPE_COMMAND, buf.getShort(4).toInt() and 0xFFFF)
        assertEquals(PtpConstants.OP_GET_OBJECT_INFO, buf.getShort(6).toInt() and 0xFFFF)
        assertEquals(42, buf.getInt(8))
        assertEquals(0x0001_0007, buf.getInt(12))
    }

    @Test
    fun `decodeResponseCode and decodeObjectAddedHandle parse valid packets and reject invalid types`() {
        val okResp = buildResponseContainer(PtpConstants.RESP_OK)
        assertEquals(PtpConstants.RESP_OK, PtpPacketCodec.decodeResponseCode(okResp))
        assertNull(PtpPacketCodec.decodeResponseCode(ByteArray(4)))

        val eventPacket = buildObjectAddedEvent(handle = 0x1234_5678)
        assertEquals(0x1234_5678, PtpPacketCodec.decodeObjectAddedHandle(eventPacket))
        assertNull(PtpPacketCodec.decodeObjectAddedHandle(okResp))
        assertNull(PtpPacketCodec.decodeObjectAddedHandle(ByteArray(12)))
    }

    @Test
    fun `decodeObjectInfo parses objectFormat, compressedSize, and UTF-16LE filename`() {
        val container = buildObjectInfoDataContainer(
            objectFormat = PtpConstants.FORMAT_EXIF_JPEG,
            compressedSize = 4_850_123L,
            fileName = "DSC04812.JPG",
        )

        val info = PtpPacketCodec.decodeObjectInfo(objectHandle = 99, dataContainerBytes = container)
        assertNotNull(info)
        assertEquals(99, info!!.objectHandle)
        assertEquals(PtpConstants.FORMAT_EXIF_JPEG, info.objectFormat)
        assertEquals(4_850_123L, info.compressedSize)
        assertEquals("DSC04812.JPG", info.fileName)
    }

    @Test
    fun `PtpFormatFilter accepts JPG and rejects all RAW, video, and HEIF formats`() {
        assertTrue(PtpFormatFilter.isSupportedJpg("DSC0001.JPG", PtpConstants.FORMAT_EXIF_JPEG))
        assertTrue(PtpFormatFilter.isSupportedJpg("photo_01.jpeg", 0x0000))
        assertTrue(PtpFormatFilter.isSupportedJpg("NO_EXTENSION_OBJ", PtpConstants.FORMAT_EXIF_JPEG))
        assertTrue(PtpFormatFilter.isSupportedJpg("", PtpConstants.FORMAT_JFIF))

        // Must reject RAW/video even if camera reports JPEG format code
        val rejectedNames = listOf(
            "DSC0001.ARW",
            "IMG_0002.CR2",
            "IMG_0003.CR3",
            "DSC_0004.NEF",
            "DSC_0005.NRW",
            "DSCF0006.RAF",
            "L1000007.DNG",
            "P1010008.ORF",
            "P1010009.RW2",
            "SAM_0010.SRW",
            "IMGP0011.PEF",
            "C0001.MP4",
            "MVI_0002.MOV",
            "CLIP.AVI",
            "DSC0012.HIF",
            "DSC0013.HEIF",
        )
        for (name in rejectedNames) {
            assertFalse(
                PtpFormatFilter.isSupportedJpg(name, PtpConstants.FORMAT_EXIF_JPEG),
                "Expected $name to be rejected",
            )
        }
        assertFalse(PtpFormatFilter.isSupportedJpg("NO_EXT", 0xB101))
    }

    @Test
    fun `CameraVendorProfile resolves Sony, Canon, Nikon, Fujifilm and falls back to generic`() {
        assertEquals(CameraVendorProfile.SONY, CameraVendorProfile.fromVendorId(0x054C))
        assertEquals(CameraVendorProfile.CANON, CameraVendorProfile.fromVendorId(0x04A9))
        assertEquals(CameraVendorProfile.NIKON, CameraVendorProfile.fromVendorId(0x04B0))
        assertEquals(CameraVendorProfile.FUJIFILM, CameraVendorProfile.fromVendorId(0x04CB))
        assertEquals(CameraVendorProfile.GENERIC, CameraVendorProfile.fromVendorId(0x9999))
    }

    @Test
    fun `UsbDeviceMonitor assessInterfaceClasses distinguishes PTP_READY, MASS_STORAGE_DETECTED, and UNSUPPORTED`() {
        assertEquals(
            UsbModeAssessment.PTP_READY,
            UsbDeviceMonitor.assessInterfaceClasses(listOf(PtpConstants.USB_CLASS_STILL_IMAGE)),
        )
        assertEquals(
            UsbModeAssessment.PTP_READY,
            UsbDeviceMonitor.assessInterfaceClasses(
                listOf(PtpConstants.USB_CLASS_MASS_STORAGE, PtpConstants.USB_CLASS_STILL_IMAGE),
            ),
        )
        assertEquals(
            UsbModeAssessment.MASS_STORAGE_DETECTED,
            UsbDeviceMonitor.assessInterfaceClasses(listOf(PtpConstants.USB_CLASS_MASS_STORAGE)),
        )
        assertEquals(
            UsbModeAssessment.UNSUPPORTED,
            UsbDeviceMonitor.assessInterfaceClasses(listOf(3, 10)),
        )
        assertEquals(
            UsbModeAssessment.UNSUPPORTED,
            UsbDeviceMonitor.assessInterfaceClasses(emptyList()),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `burst of 50 RAW plus 50 JPG transfers only 50 JPGs with zero RAW getObjectBytes calls`(
        @TempDir tempDir: Path,
    ) = runTest {
        val originalsDir = File(tempDir.toFile(), "originals")
        val thumbsDir = File(tempDir.toFile(), "thumbs")
        val transport = mockk<PtpTransport>(relaxed = true)
        val rawExtensions = listOf("ARW", "CR3", "NEF", "RAF", "DNG")
        val fixedNow = 1_797_500_000_000L // 2026-12-17 UTC

        val jpgHandles = (1..50).map { it }
        val rawHandles = (101..150).map { it }

        for (handle in jpgHandles) {
            val infoBytes = buildObjectInfoDataContainer(
                objectFormat = PtpConstants.FORMAT_EXIF_JPEG,
                compressedSize = 256L,
                fileName = "DSC_%04d.JPG".format(handle),
            )
            every { transport.getObjectInfo(handle) } returns infoBytes
            every { transport.getObjectBytes(handle) } returns ByteArray(256) { (handle and 0xFF).toByte() }
        }

        for ((index, handle) in rawHandles.withIndex()) {
            val ext = rawExtensions[index % rawExtensions.size]
            val infoBytes = buildObjectInfoDataContainer(
                objectFormat = PtpConstants.FORMAT_EXIF_JPEG, // Even misleading format code must be blocked
                compressedSize = 48_000_000L,
                fileName = "DSC_%04d.$ext".format(handle),
            )
            every { transport.getObjectInfo(handle) } returns infoBytes
        }

        val engine = UsbPtpEngine(ioDispatcher = Dispatchers.Unconfined)
        val emitted = mutableListOf<CapturedPhotoEvent>()
        val collectorJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            engine.capturedPhotos.collect { emitted.add(it) }
        }

        // Interleave RAW + JPG burst events (50 pairs = 100 events)
        var capturedCount = 0
        for (i in 0 until 50) {
            val rawResult = engine.processObjectAddedEvent(
                eventBytes = buildObjectAddedEvent(rawHandles[i]),
                transport = transport,
                eventId = 7L,
                originalsDir = originalsDir,
                thumbsDir = thumbsDir,
                nowMillis = fixedNow,
                exifExtractor = { _, ts ->
                    ExtractedExif(
                        captureDateKey = ExifDateExtractor.parseExifDateToKey(null, ts, ZoneOffset.UTC),
                        dateTimeOriginal = null,
                        shutterSpeed = "1/500s",
                        aperture = "f/2.8",
                        iso = "400",
                        focalLength = "50mm",
                        cameraModel = "ILCE-7M4",
                    )
                },
            )
            assertNull(rawResult, "RAW handle ${rawHandles[i]} must be skipped")

            val jpgResult = engine.processObjectAddedEvent(
                eventBytes = buildObjectAddedEvent(jpgHandles[i]),
                transport = transport,
                eventId = 7L,
                originalsDir = originalsDir,
                thumbsDir = thumbsDir,
                nowMillis = fixedNow,
                exifExtractor = { _, ts ->
                    ExtractedExif(
                        captureDateKey = ExifDateExtractor.parseExifDateToKey(
                            "2026:12:17 14:30:05",
                            ts,
                            ZoneOffset.UTC,
                        ),
                        dateTimeOriginal = "2026:12:17 14:30:05",
                        shutterSpeed = "1/500s",
                        aperture = "f/2.8",
                        iso = "400",
                        focalLength = "50mm",
                        cameraModel = "ILCE-7M4",
                    )
                },
            )
            assertNotNull(jpgResult, "JPG handle ${jpgHandles[i]} must be captured")
            assertEquals("2026-12-17", jpgResult!!.captureDateKey)
            assertEquals(256L, jpgResult.fullFileSizeBytes)
            assertTrue(File(jpgResult.localFullPath).exists())
            capturedCount++
        }

        collectorJob.cancel()

        assertEquals(50, capturedCount)
        assertEquals(50, emitted.size)
        verify(exactly = 50) { transport.getObjectBytes(any()) }
        for (rawHandle in rawHandles) {
            verify(exactly = 0) { transport.getObjectBytes(rawHandle) }
        }
        val writtenFiles = originalsDir.listFiles().orEmpty()
        assertEquals(50, writtenFiles.size)
        assertTrue(writtenFiles.none { it.name.endsWith(".tmp") }, "No leftover .tmp files allowed")
    }

    @Test
    fun `UsbBulkPtpTransport consumes trailing ZLP between DATA and RESP_OK containers`() {
        val connection = mockk<UsbDeviceConnection>(relaxed = true)
        val usbInterface = mockk<UsbInterface>(relaxed = true)
        val bulkOut = mockk<UsbEndpoint>(relaxed = true)
        val bulkIn = mockk<UsbEndpoint>(relaxed = true)
        every { bulkIn.maxPacketSize } returns 512

        val expectedPayload = ByteArray(500) { idx -> (idx and 0xFF).toByte() }
        val dataContainer = buildDataContainer(PtpConstants.OP_GET_OBJECT, transactionId = 1, payload = expectedPayload)
        assertEquals(512, dataContainer.size) // Exact maxPacketSize multiple triggers USB ZLP
        val okResp = buildResponseContainer(PtpConstants.RESP_OK, transactionId = 1)

        every { connection.bulkTransfer(bulkOut, any(), any(), any(), any()) } answers { arg<Int>(3) }

        var readCall = 0
        every { connection.bulkTransfer(bulkIn, any(), any(), any()) } answers {
            val dest = arg<ByteArray>(1)
            when (readCall++) {
                0 -> {
                    dataContainer.copyInto(dest)
                    dataContainer.size
                }
                1 -> 0 // Trailing Zero-Length Packet (ZLP)
                2 -> {
                    okResp.copyInto(dest)
                    okResp.size
                }
                else -> -1
            }
        }

        val transport = UsbBulkPtpTransport(connection, usbInterface, bulkOut, bulkIn, interruptIn = null)
        val result = transport.getObjectBytes(handle = 7)

        assertNotNull(result)
        assertEquals(500, result!!.size)
        assertTrue(expectedPayload.contentEquals(result))
        verify(exactly = 3) { connection.bulkTransfer(bulkIn, any(), any(), any()) }
    }

    @Test
    fun `UsbBulkPtpTransport fast-fails on immediate TYPE_RESPONSE error without stalling on second read`() {
        val connection = mockk<UsbDeviceConnection>(relaxed = true)
        val usbInterface = mockk<UsbInterface>(relaxed = true)
        val bulkOut = mockk<UsbEndpoint>(relaxed = true)
        val bulkIn = mockk<UsbEndpoint>(relaxed = true)
        every { bulkIn.maxPacketSize } returns 512

        val busyResp = buildResponseContainer(code = 0x2019, transactionId = 1) // DeviceBusy
        every { connection.bulkTransfer(bulkOut, any(), any(), any(), any()) } answers { arg<Int>(3) }
        every { connection.bulkTransfer(bulkIn, any(), any(), any()) } answers {
            val dest = arg<ByteArray>(1)
            busyResp.copyInto(dest)
            busyResp.size
        }

        val transport = UsbBulkPtpTransport(connection, usbInterface, bulkOut, bulkIn, interruptIn = null)
        assertNull(transport.getObjectInfo(handle = 7))
        verify(exactly = 1) { connection.bulkTransfer(bulkIn, any(), any(), any()) }

        assertNull(transport.getObjectBytes(handle = 7))
        verify(exactly = 2) { connection.bulkTransfer(bulkIn, any(), any(), any()) }
    }

    @Test
    fun `UsbBulkPtpTransport uses txId 0 for OP_OPEN_SESSION, starts next txId at 1, and sends OP_CLOSE_SESSION on close`() {
        val connection = mockk<UsbDeviceConnection>(relaxed = true)
        val usbInterface = mockk<UsbInterface>(relaxed = true)
        val bulkOut = mockk<UsbEndpoint>(relaxed = true)
        val bulkIn = mockk<UsbEndpoint>(relaxed = true)
        every { bulkIn.maxPacketSize } returns 512

        val writtenCommands = mutableListOf<ByteArray>()
        every { connection.bulkTransfer(bulkOut, any(), any(), any(), any()) } answers {
            writtenCommands.add(arg<ByteArray>(1).copyOf())
            arg<Int>(3)
        }
        val okResp = buildResponseContainer(PtpConstants.RESP_OK, transactionId = 0)
        every { connection.bulkTransfer(bulkIn, any(), any(), any()) } answers {
            val dest = arg<ByteArray>(1)
            okResp.copyInto(dest)
            okResp.size
        }

        val transport = UsbBulkPtpTransport(connection, usbInterface, bulkOut, bulkIn, interruptIn = null)
        assertTrue(transport.openSession(sessionId = 1))

        // Trigger a subsequent command (returns null fast due to TYPE_RESPONSE mock, which is expected here)
        transport.getObjectInfo(handle = 9)
        transport.close()

        assertTrue(transport.isClosed)
        assertEquals(3, writtenCommands.size)

        val openBuf = ByteBuffer.wrap(writtenCommands[0]).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(PtpConstants.OP_OPEN_SESSION, openBuf.getShort(6).toInt() and 0xFFFF)
        assertEquals(0, openBuf.getInt(8), "ISO 15740 §9.3.1 requires TransactionID=0 for OpenSession")
        assertEquals(1, openBuf.getInt(12))

        val infoBuf = ByteBuffer.wrap(writtenCommands[1]).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(PtpConstants.OP_GET_OBJECT_INFO, infoBuf.getShort(6).toInt() and 0xFFFF)
        assertEquals(1, infoBuf.getInt(8), "First post-open transaction must start at TransactionID=1")

        val closeBuf = ByteBuffer.wrap(writtenCommands[2]).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(PtpConstants.OP_CLOSE_SESSION, closeBuf.getShort(6).toInt() and 0xFFFF)
        assertEquals(2, closeBuf.getInt(8))
    }

    @Test
    fun `UsbPtpEngine normalizes extensionless FORMAT_EXIF_JPEG filenames to jpg on first write and collision`(
        @TempDir tempDir: Path,
    ) = runTest {
        val originalsDir = File(tempDir.toFile(), "originals")
        val thumbsDir = File(tempDir.toFile(), "thumbs")
        val transport = mockk<PtpTransport>(relaxed = true)
        val fixedNow = 1_797_500_000_000L

        for (handle in listOf(201, 202)) {
            every { transport.getObjectInfo(handle) } returns buildObjectInfoDataContainer(
                objectFormat = PtpConstants.FORMAT_EXIF_JPEG,
                compressedSize = 128L,
                fileName = "OBJ001",
            )
            every { transport.getObjectBytes(handle) } returns ByteArray(128) { handle.toByte() }
        }

        val engine = UsbPtpEngine(ioDispatcher = Dispatchers.Unconfined)
        val stubExif: (File, Long) -> ExtractedExif = { _, ts ->
            ExtractedExif(
                captureDateKey = ExifDateExtractor.parseExifDateToKey(null, ts, ZoneOffset.UTC),
                dateTimeOriginal = null,
                shutterSpeed = null,
                aperture = null,
                iso = null,
                focalLength = null,
                cameraModel = null,
            )
        }

        val first = engine.processObjectAddedEvent(
            eventBytes = buildObjectAddedEvent(201),
            transport = transport,
            eventId = 1L,
            originalsDir = originalsDir,
            thumbsDir = thumbsDir,
            nowMillis = fixedNow,
            exifExtractor = stubExif,
        )
        val second = engine.processObjectAddedEvent(
            eventBytes = buildObjectAddedEvent(202),
            transport = transport,
            eventId = 1L,
            originalsDir = originalsDir,
            thumbsDir = thumbsDir,
            nowMillis = fixedNow,
            exifExtractor = stubExif,
        )

        assertNotNull(first)
        assertNotNull(second)
        assertEquals("OBJ001.jpg", first!!.fileName)
        assertEquals("OBJ001_202_$fixedNow.jpg", second!!.fileName)
        assertTrue(File(first.localFullPath).exists())
        assertTrue(File(second.localFullPath).exists())
    }

    private fun buildDataContainer(opcode: Int, transactionId: Int, payload: ByteArray): ByteArray {
        val totalLength = PtpConstants.HEADER_SIZE + payload.size
        return ByteBuffer.allocate(totalLength)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(totalLength)
            .putShort(PtpConstants.TYPE_DATA.toShort())
            .putShort(opcode.toShort())
            .putInt(transactionId)
            .put(payload)
            .array()
    }

    private fun buildResponseContainer(code: Int, transactionId: Int = 1): ByteArray =
        ByteBuffer.allocate(PtpConstants.HEADER_SIZE)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(PtpConstants.HEADER_SIZE)
            .putShort(PtpConstants.TYPE_RESPONSE.toShort())
            .putShort(code.toShort())
            .putInt(transactionId)
            .array()

    private fun buildObjectAddedEvent(handle: Int): ByteArray =
        ByteBuffer.allocate(PtpConstants.HEADER_SIZE + 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(PtpConstants.HEADER_SIZE + 4)
            .putShort(PtpConstants.TYPE_EVENT.toShort())
            .putShort(PtpConstants.EVENT_OBJECT_ADDED.toShort())
            .putInt(-1)
            .putInt(handle)
            .array()

    private fun buildObjectInfoDataContainer(
        objectFormat: Int,
        compressedSize: Long,
        fileName: String,
    ): ByteArray {
        val nameWithNull = if (fileName.isEmpty()) "" else "$fileName\u0000"
        val numChars = nameWithNull.length
        val nameBytes = nameWithNull.toByteArray(Charsets.UTF_16LE)
        val payloadSize = 52 + 1 + nameBytes.size
        val totalSize = PtpConstants.HEADER_SIZE + payloadSize

        val buffer = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        // 12-byte PTP Data container header
        buffer.putInt(totalSize)
        buffer.putShort(PtpConstants.TYPE_DATA.toShort())
        buffer.putShort(PtpConstants.OP_GET_OBJECT_INFO.toShort())
        buffer.putInt(1)
        // Payload offsets 0..51
        buffer.putInt(0x0001_0001) // StorageID (0..3)
        buffer.putShort(objectFormat.toShort()) // ObjectFormat (4..5)
        buffer.putShort(0) // ProtectionStatus (6..7)
        buffer.putInt(compressedSize.toInt()) // ObjectCompressedSize (8..11)
        buffer.put(ByteArray(40)) // Remaining fixed ObjectInfo fields (12..51)
        // Payload offset 52: PTP String
        buffer.put(numChars.toByte())
        buffer.put(nameBytes)
        return buffer.array()
    }
}
