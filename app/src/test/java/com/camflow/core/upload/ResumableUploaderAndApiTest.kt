package com.camflow.core.upload

import com.camflow.core.imaging.FastExportPipeline
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ResumableUploaderAndApiTest {

    private lateinit var server: MockWebServer
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var baseUrl: String

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        okHttpClient = OkHttpClient.Builder().build()
        baseUrl = server.url("/").toString().trimEnd('/')
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `createPublicEventFolder creates folder and grants public reader permission exactly once`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"folder_123","webViewLink":"https://drive.google.com/drive/folders/folder_123"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"anyoneWithLink"}"""),
        )

        val client = DriveApiClient(
            okHttpClient = okHttpClient,
            baseUrl = baseUrl,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val result = client.createPublicEventFolder(
            folderName = """Wedding "A" \ Studio""",
            accessToken = "token-abc",
        )

        assertEquals("folder_123", result.folderId)
        assertEquals("https://drive.google.com/drive/folders/folder_123", result.webViewLink)
        assertEquals(2, server.requestCount)

        val createReq = server.takeRequest()
        assertEquals("POST", createReq.method)
        assertEquals("/drive/v3/files?fields=id,webViewLink", createReq.path)
        assertEquals("Bearer token-abc", createReq.getHeader("Authorization"))
        val createBody = createReq.body.readUtf8()
        assertEquals("""Wedding "A" \ Studio""", DriveJsonCodec.extractStringField(createBody, "name"))
        assertEquals("application/vnd.google-apps.folder", DriveJsonCodec.extractStringField(createBody, "mimeType"))

        val permReq = server.takeRequest()
        assertEquals("POST", permReq.method)
        assertEquals("/drive/v3/files/folder_123/permissions", permReq.path)
        assertEquals("Bearer token-abc", permReq.getHeader("Authorization"))
        assertEquals("""{"role":"reader","type":"anyone"}""", permReq.body.readUtf8())
    }

    @Test
    fun `multi-chunk resumable upload streams 256 KiB slices, verifies MD5, and makes zero permissions calls`(
        @TempDir tempDir: Path,
    ) = runTest {
        val totalBytes = 600 * 1024 // 614,400 bytes -> 256 KiB + 256 KiB + 88 KiB
        val sourceBytes = ByteArray(totalBytes) { i -> ((i * 31 + 7) and 0xFF).toByte() }
        val file = File(tempDir.toFile(), "DSC_0001.JPG").apply { writeBytes(sourceBytes) }
        val expectedMd5 = FastExportPipeline.computeMd5Hex(file)
        val sessionUrl = "$baseUrl/upload/session/sess-1"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Location", sessionUrl),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(308)
                .addHeader("Range", "bytes=0-262143"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(308)
                .addHeader("Range", "bytes=0-524287"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"id":"file_999","webViewLink":"https://drive.google.com/file/d/file_999/view","md5Checksum":"$expectedMd5"}""",
                ),
        )

        val uploader = ResumableUploader(
            okHttpClient = okHttpClient,
            baseUrl = baseUrl,
            chunkSizeBytes = ResumableUploader.MIN_CHUNK_BYTES,
            ioDispatcher = Dispatchers.Unconfined,
        )

        var createdSession: String? = null
        val progressEvents = mutableListOf<Pair<Long, Long>>()

        val result = uploader.uploadFile(
            file = file,
            fileName = "DSC_0001.JPG",
            driveFolderId = "folder_123",
            accessToken = "token-xyz",
            expectedMd5Hex = expectedMd5,
            onSessionCreated = { createdSession = it },
            onChunkUploaded = { uploaded, total -> progressEvents.add(uploaded to total) },
        )

        assertEquals("file_999", result.driveFileId)
        assertEquals("https://drive.google.com/file/d/file_999/view", result.webViewLink)
        assertEquals(expectedMd5, result.md5Checksum)
        assertEquals(sessionUrl, createdSession)
        assertEquals(
            listOf(
                262_144L to 614_400L,
                524_288L to 614_400L,
                614_400L to 614_400L,
            ),
            progressEvents,
        )
        assertEquals(4, server.requestCount)

        val initReq = server.takeRequest()
        assertEquals("POST", initReq.method)
        assertEquals(
            "/upload/drive/v3/files?uploadType=resumable&fields=id,webViewLink,md5Checksum",
            initReq.path,
        )
        assertEquals("image/jpeg", initReq.getHeader("X-Upload-Content-Type"))
        assertEquals("614400", initReq.getHeader("X-Upload-Content-Length"))
        assertFalse(initReq.path.orEmpty().contains("/permissions"))

        val chunk1 = server.takeRequest()
        val chunk2 = server.takeRequest()
        val chunk3 = server.takeRequest()

        assertEquals("PUT", chunk1.method)
        assertEquals("bytes 0-262143/614400", chunk1.getHeader("Content-Range"))
        assertEquals("bytes 262144-524287/614400", chunk2.getHeader("Content-Range"))
        assertEquals("bytes 524288-614399/614400", chunk3.getHeader("Content-Range"))

        // Verify zero calls to /permissions during photo upload
        listOf(initReq, chunk1, chunk2, chunk3).forEach { req ->
            assertFalse(
                req.path.orEmpty().contains("/permissions"),
                "Photo upload MUST NEVER call /permissions (path=${req.path})",
            )
        }

        // Verify exact reassembled bytes match source file
        val reassembled = ByteArrayOutputStream().apply {
            write(chunk1.body.readByteArray())
            write(chunk2.body.readByteArray())
            write(chunk3.body.readByteArray())
        }.toByteArray()
        assertArrayEquals(sourceBytes, reassembled)
    }

    @Test
    fun `mid-upload drop at chunk 2 resumes from exact server offset without re-uploading chunk 1`(
        @TempDir tempDir: Path,
    ) = runTest {
        val totalBytes = 600 * 1024
        val sourceBytes = ByteArray(totalBytes) { i -> ((i * 17 + 3) and 0xFF).toByte() }
        val file = File(tempDir.toFile(), "DSC_0002.JPG").apply { writeBytes(sourceBytes) }
        val expectedMd5 = FastExportPipeline.computeMd5Hex(file)
        val sessionUrl = "$baseUrl/upload/session/sess-drop"

        // Attempt 1: init succeeds, chunk 1 succeeds (308), chunk 2 drops with 503
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", sessionUrl))
        server.enqueue(MockResponse().setResponseCode(308).addHeader("Range", "bytes=0-262143"))
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Backend down"}}"""))

        val uploader = ResumableUploader(
            okHttpClient = okHttpClient,
            baseUrl = baseUrl,
            chunkSizeBytes = ResumableUploader.MIN_CHUNK_BYTES,
            ioDispatcher = Dispatchers.Unconfined,
        )

        var persistedSessionUri: String? = null
        var persistedOffset = 0L

        val failure = assertThrowsSuspend<DriveApiException.TransientHttpError> {
            uploader.uploadFile(
                file = file,
                fileName = "DSC_0002.JPG",
                driveFolderId = "folder_123",
                accessToken = "token-1",
                expectedMd5Hex = expectedMd5,
                onSessionCreated = { persistedSessionUri = it },
                onChunkUploaded = { uploaded, _ -> persistedOffset = uploaded },
            )
        }
        assertEquals(503, failure.code)
        assertEquals(sessionUrl, persistedSessionUri)
        assertEquals(262_144L, persistedOffset)

        // Drain the 3 requests from attempt 1
        repeat(3) { server.takeRequest() }

        // Attempt 2: server answers offset probe with bytes=0-262143, then accepts remaining chunks
        server.enqueue(MockResponse().setResponseCode(308).addHeader("Range", "bytes=0-262143"))
        server.enqueue(MockResponse().setResponseCode(308).addHeader("Range", "bytes=0-524287"))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"id":"file_resumed","webViewLink":"https://drive.google.com/file/d/file_resumed/view","md5Checksum":"$expectedMd5"}""",
                ),
        )

        val resumedResult = uploader.uploadFile(
            file = file,
            fileName = "DSC_0002.JPG",
            driveFolderId = "folder_123",
            accessToken = "token-1",
            existingSessionUri = persistedSessionUri,
            startOffsetBytes = persistedOffset,
            expectedMd5Hex = expectedMd5,
            onSessionCreated = { persistedSessionUri = it },
            onChunkUploaded = { uploaded, _ -> persistedOffset = uploaded },
        )

        assertEquals("file_resumed", resumedResult.driveFileId)
        assertEquals(totalBytes.toLong(), persistedOffset)

        val probeReq = server.takeRequest()
        assertEquals("PUT", probeReq.method)
        assertEquals("/upload/session/sess-drop", probeReq.path)
        assertEquals("bytes */614400", probeReq.getHeader("Content-Range"))
        assertEquals(0L, probeReq.bodySize)

        val resumedChunk2 = server.takeRequest()
        assertEquals("PUT", resumedChunk2.method)
        assertEquals("bytes 262144-524287/614400", resumedChunk2.getHeader("Content-Range"))
        assertEquals(262_144L, resumedChunk2.bodySize)
        assertArrayEquals(
            sourceBytes.copyOfRange(262_144, 524_288),
            resumedChunk2.body.readByteArray(),
        )

        val resumedChunk3 = server.takeRequest()
        assertEquals("PUT", resumedChunk3.method)
        assertEquals("bytes 524288-614399/614400", resumedChunk3.getHeader("Content-Range"))
        assertEquals(90_112L, resumedChunk3.bodySize)
        assertArrayEquals(
            sourceBytes.copyOfRange(524_288, 614_400),
            resumedChunk3.body.readByteArray(),
        )
    }

    @Test
    fun `md5 checksum mismatch throws Md5MismatchException`(@TempDir tempDir: Path) = runTest {
        val file = File(tempDir.toFile(), "DSC_0003.JPG").apply {
            writeBytes(ByteArray(ResumableUploader.MIN_CHUNK_BYTES) { 0x42 })
        }
        val expectedMd5 = FastExportPipeline.computeMd5Hex(file)
        val corruptMd5 = "00000000000000000000000000000000"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Location", "$baseUrl/upload/session/sess-md5"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"file_bad","webViewLink":"https://drive.google.com/file/d/file_bad/view","md5Checksum":"$corruptMd5"}"""),
        )

        val uploader = ResumableUploader(
            okHttpClient = okHttpClient,
            baseUrl = baseUrl,
            chunkSizeBytes = ResumableUploader.MIN_CHUNK_BYTES,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val ex = assertThrowsSuspend<Md5MismatchException> {
            uploader.uploadFile(
                file = file,
                fileName = "DSC_0003.JPG",
                driveFolderId = "folder_123",
                accessToken = "token-1",
                expectedMd5Hex = expectedMd5,
            )
        }
        assertEquals(expectedMd5, ex.expectedMd5)
        assertEquals(corruptMd5, ex.actualMd5)
    }

    @Test
    fun `http 401, 403 storageQuotaExceeded, and 429 map to typed DriveApiException`(@TempDir tempDir: Path) = runTest {
        val file = File(tempDir.toFile(), "DSC_0004.JPG").apply {
            writeBytes(ByteArray(1024) { 0x55 })
        }
        val uploader = ResumableUploader(
            okHttpClient = okHttpClient,
            baseUrl = baseUrl,
            chunkSizeBytes = ResumableUploader.MIN_CHUNK_BYTES,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // 401 Unauthorized
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Invalid Credentials"}}"""))
        assertThrowsSuspend<DriveApiException.Unauthorized> {
            uploader.uploadFile(file, "DSC_0004.JPG", "folder_123", "bad-token")
        }

        // 403 storageQuotaExceeded
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody(
                    """{"error":{"code":403,"message":"The user's Drive storage quota has been exceeded.","errors":[{"domain":"global","reason":"storageQuotaExceeded"}]}}""",
                ),
        )
        assertThrowsSuspend<DriveApiException.QuotaExceeded> {
            uploader.uploadFile(file, "DSC_0004.JPG", "folder_123", "valid-token")
        }

        // 429 RateLimited with Retry-After
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "12")
                .setBody("""{"error":{"message":"Too Many Requests"}}"""),
        )
        val rateLimited = assertThrowsSuspend<DriveApiException.RateLimited> {
            uploader.uploadFile(file, "DSC_0004.JPG", "folder_123", "valid-token")
        }
        assertEquals(12L, rateLimited.retryAfterSeconds)
    }

    @Test
    fun `pure-JVM DriveJsonCodec ignores keys inside string values and handles escapes`() {
        val json = """{"message":"ignored \"id\":\"fake\"","id":"real\/id","nested":{"reason":"storageQuotaExceeded"}}"""
        assertEquals("real/id", DriveJsonCodec.extractStringField(json, "id"))
        assertEquals("storageQuotaExceeded", DriveJsonCodec.extractStringField(json, "reason"))
        assertTrue(DriveJsonCodec.encodePublicReaderPermission().contains(""""role":"reader""""))
        assertTrue(DriveJsonCodec.encodePublicReaderPermission().contains(""""type":"anyone""""))
    }

    @Test
    fun `ResumableUploader rejects chunk sizes not a multiple of 256 KiB`() {
        assertThrows(IllegalArgumentException::class.java) {
            ResumableUploader(okHttpClient = okHttpClient, chunkSizeBytes = 100_000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ResumableUploader(okHttpClient = okHttpClient, chunkSizeBytes = 300_000)
        }
    }

    @Test
    fun `probe 410 expired session creates fresh session and uploads from offset 0`(
        @TempDir tempDir: Path,
    ) = runTest {
        val bytes = ByteArray(ResumableUploader.MIN_CHUNK_BYTES) { (it and 0xFF).toByte() }
        val file = File(tempDir.toFile(), "DSC_EXPIRED_PROBE.JPG").apply { writeBytes(bytes) }
        val expectedMd5 = FastExportPipeline.computeMd5Hex(file)
        val freshSession = "$baseUrl/upload/session/fresh-after-410"

        server.enqueue(MockResponse().setResponseCode(410))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", freshSession))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"file_fresh","webViewLink":"https://drive.google.com/file/d/file_fresh/view","md5Checksum":"$expectedMd5"}"""),
        )

        val uploader = ResumableUploader(
            okHttpClient = okHttpClient,
            baseUrl = baseUrl,
            chunkSizeBytes = ResumableUploader.MIN_CHUNK_BYTES,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val sessions = mutableListOf<String>()
        val offsets = mutableListOf<Long>()

        val result = uploader.uploadFile(
            file = file,
            fileName = "DSC_EXPIRED_PROBE.JPG",
            driveFolderId = "folder_123",
            accessToken = "tok-1",
            existingSessionUri = "$baseUrl/upload/session/expired-old",
            startOffsetBytes = 131_072L,
            expectedMd5Hex = expectedMd5,
            onSessionCreated = { sessions.add(it) },
            onChunkUploaded = { uploaded, _ -> offsets.add(uploaded) },
        )

        assertEquals("file_fresh", result.driveFileId)
        assertEquals(listOf(freshSession), sessions)
        assertEquals(listOf(0L, bytes.size.toLong()), offsets)

        val probeReq = server.takeRequest()
        assertEquals("bytes */262144", probeReq.getHeader("Content-Range"))
        val initReq = server.takeRequest()
        assertEquals("POST", initReq.method)
        val putReq = server.takeRequest()
        assertEquals("PUT", putReq.method)
        assertEquals("bytes 0-262143/262144", putReq.getHeader("Content-Range"))
    }

    @Test
    fun `mid-chunk 404 restarts fresh session once from offset 0 and fails on second 404`(
        @TempDir tempDir: Path,
    ) = runTest {
        val totalBytes = ResumableUploader.MIN_CHUNK_BYTES + 40_960
        val bytes = ByteArray(totalBytes) { ((it * 7) and 0xFF).toByte() }
        val file = File(tempDir.toFile(), "DSC_MID_404.JPG").apply { writeBytes(bytes) }
        val expectedMd5 = FastExportPipeline.computeMd5Hex(file)
        val initialSession = "$baseUrl/upload/session/mid-1"
        val restartedSession = "$baseUrl/upload/session/mid-2"

        // First mid-chunk 404 restarts cleanly from byte 0
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", initialSession))
        server.enqueue(MockResponse().setResponseCode(308).addHeader("Range", "bytes=0-262143"))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"message":"Session expired"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", restartedSession))
        server.enqueue(MockResponse().setResponseCode(308).addHeader("Range", "bytes=0-262143"))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"file_restarted","webViewLink":"https://drive.google.com/file/d/file_restarted/view","md5Checksum":"$expectedMd5"}"""),
        )

        val uploader = ResumableUploader(
            okHttpClient = okHttpClient,
            baseUrl = baseUrl,
            chunkSizeBytes = ResumableUploader.MIN_CHUNK_BYTES,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val sessions = mutableListOf<String>()
        val offsets = mutableListOf<Long>()

        val result = uploader.uploadFile(
            file = file,
            fileName = "DSC_MID_404.JPG",
            driveFolderId = "folder_123",
            accessToken = "tok-1",
            expectedMd5Hex = expectedMd5,
            onSessionCreated = { sessions.add(it) },
            onChunkUploaded = { uploaded, _ -> offsets.add(uploaded) },
        )

        assertEquals("file_restarted", result.driveFileId)
        assertEquals(listOf(initialSession, restartedSession), sessions)
        assertEquals(listOf(262_144L, 0L, 262_144L, totalBytes.toLong()), offsets)
        repeat(6) { server.takeRequest() }

        // Second 404 after single restart must fail instead of looping infinitely
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", "$baseUrl/upload/session/loop-1"))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", "$baseUrl/upload/session/loop-2"))
        server.enqueue(MockResponse().setResponseCode(404))

        val error = assertThrowsSuspend<DriveApiException.PermanentHttpError> {
            uploader.uploadFile(
                file = file,
                fileName = "DSC_MID_404.JPG",
                driveFolderId = "folder_123",
                accessToken = "tok-1",
            )
        }
        assertEquals(404, error.code)
    }

    @Test
    fun `308 probe without Range header resumes from offset 0`(@TempDir tempDir: Path) = runTest {
        val bytes = ByteArray(ResumableUploader.MIN_CHUNK_BYTES) { 0x11 }
        val file = File(tempDir.toFile(), "DSC_NO_RANGE.JPG").apply { writeBytes(bytes) }
        val expectedMd5 = FastExportPipeline.computeMd5Hex(file)

        server.enqueue(MockResponse().setResponseCode(308)) // No Range header -> server received 0 bytes
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"file_zero","webViewLink":"https://drive.google.com/file/d/file_zero/view","md5Checksum":"$expectedMd5"}"""),
        )

        val uploader = ResumableUploader(
            okHttpClient = okHttpClient,
            baseUrl = baseUrl,
            chunkSizeBytes = ResumableUploader.MIN_CHUNK_BYTES,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val offsets = mutableListOf<Long>()
        val result = uploader.uploadFile(
            file = file,
            fileName = "DSC_NO_RANGE.JPG",
            driveFolderId = "folder_123",
            accessToken = "tok-1",
            existingSessionUri = "$baseUrl/upload/session/no-range",
            startOffsetBytes = 65_536L,
            expectedMd5Hex = expectedMd5,
            onChunkUploaded = { uploaded, _ -> offsets.add(uploaded) },
        )

        assertEquals("file_zero", result.driveFileId)
        assertEquals(listOf(0L, bytes.size.toLong()), offsets)
        server.takeRequest() // probe
        val chunkReq = server.takeRequest()
        assertEquals("bytes 0-262143/262144", chunkReq.getHeader("Content-Range"))
    }

    @Test
    fun `zero-byte file is rejected before any network call`(@TempDir tempDir: Path) = runTest {
        val emptyFile = File(tempDir.toFile(), "EMPTY.JPG").apply { writeBytes(ByteArray(0)) }
        val uploader = ResumableUploader(
            okHttpClient = okHttpClient,
            baseUrl = baseUrl,
            chunkSizeBytes = ResumableUploader.MIN_CHUNK_BYTES,
            ioDispatcher = Dispatchers.Unconfined,
        )

        assertThrowsSuspend<IllegalArgumentException> {
            uploader.uploadFile(
                file = emptyFile,
                fileName = "EMPTY.JPG",
                driveFolderId = "folder_123",
                accessToken = "tok-1",
            )
        }
        assertEquals(0, server.requestCount)
    }

    private suspend inline fun <reified T : Throwable> assertThrowsSuspend(
        block: suspend () -> Unit,
    ): T {
        val thrown = try {
            block()
            null
        } catch (t: Throwable) {
            t
        }
        assertTrue(
            thrown is T,
            "Expected ${T::class.java.simpleName} but got ${thrown?.javaClass?.simpleName ?: "no exception"}",
        )
        return thrown as T
    }
}
