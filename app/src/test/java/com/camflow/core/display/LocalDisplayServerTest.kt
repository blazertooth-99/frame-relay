package com.camflow.core.display

import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.UploadStatus
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class LocalDisplayServerTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var allowedFilesDir: File
    private lateinit var allowedCacheDir: File
    private lateinit var forbiddenDir: File
    private lateinit var broadcaster: DisplayStateBroadcaster
    private lateinit var photoStore: ConcurrentHashMap<Long, PhotoItemEntity>
    private lateinit var serverScope: CoroutineScope
    private lateinit var server: LocalDisplayServer
    private lateinit var client: OkHttpClient

    private class TestWsClient(
        val webSocket: WebSocket,
        val messages: Channel<String>,
        val opened: CompletableDeferred<Unit>,
        val closed: CompletableDeferred<Unit>,
    )

    private fun openWsClient(port: Int): TestWsClient {
        val messages = Channel<String>(capacity = Channel.UNLIMITED)
        val opened = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val request = Request.Builder().url("ws://127.0.0.1:$port/ws").build()
        val ws = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened.complete(Unit)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    messages.trySend(text)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    closed.complete(Unit)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!opened.isCompleted) opened.completeExceptionally(t)
                    if (!closed.isCompleted) closed.complete(Unit)
                }
            },
        )
        return TestWsClient(ws, messages, opened, closed)
    }

    @BeforeEach
    fun setUp() {
        allowedFilesDir = File(tempDir, "files").apply { mkdirs() }
        allowedCacheDir = File(tempDir, "cache").apply { mkdirs() }
        forbiddenDir = File(tempDir, "outside").apply { mkdirs() }

        broadcaster = DisplayStateBroadcaster()
        photoStore = ConcurrentHashMap()
        serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        server = LocalDisplayServer(
            broadcaster = broadcaster,
            photoLookup = { id -> photoStore[id] },
            allowedRoots = listOf(allowedFilesDir, allowedCacheDir),
            scope = serverScope,
            hostAddressProvider = { "127.0.0.1" },
            bindHost = "127.0.0.1",
        )
        client = OkHttpClient.Builder().build()
    }

    @AfterEach
    fun tearDown() = runBlocking {
        server.stop()
        serverScope.cancel()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    @Test
    fun `start and stop are idempotent, support clean restart, and serve pro-camera HTML5 viewer`() = runBlocking {
        val started = server.start(port = 0)
        assertTrue(started.isRunning)
        assertTrue(started.port > 0)
        assertEquals("http://127.0.0.1:${started.port}", started.url)
        assertEquals(0, started.connectedClients)
        assertNull(started.lastError)

        // Idempotent second start returns same running state
        val secondStart = server.start(port = 0)
        assertEquals(started, secondStart)

        val htmlRequest = Request.Builder().url("${started.url}/").get().build()
        client.newCall(htmlRequest).execute().use { response ->
            assertEquals(200, response.code)
            val body = response.body?.string().orEmpty()
            assertTrue(body.contains("<title>FrameRelay External Display</title>"))
            assertTrue(body.contains("FRAMERELAY LIVE"))
            assertTrue(body.contains(">FRAMERELAY<"))
            assertTrue(body.contains("65fr 35fr"))
            assertTrue(body.contains("#FFFFFF"))
            assertTrue(body.contains("const RECONNECT_DELAY_MS = 3000;"))
            assertTrue(body.contains("if (ws !== socket) return;"))
            assertFalse(body.contains("<script src=\"http"))
            assertFalse(body.contains("https://fonts."))
        }

        val healthRequest = Request.Builder().url("${started.url}/health").get().build()
        client.newCall(healthRequest).execute().use { response ->
            assertEquals(200, response.code)
            assertEquals("""{"status":"ok","clients":0}""", response.body?.string())
        }

        // Idempotent stop
        server.stop()
        server.stop()
        val stopped = server.serverState.value
        assertFalse(stopped.isRunning)
        assertNull(stopped.url)
        assertEquals(0, stopped.connectedClients)

        // Clean restart after stop
        val restarted = server.start(port = 0)
        assertTrue(restarted.isRunning)
        assertTrue(restarted.port > 0)
        client.newCall(Request.Builder().url("${restarted.url}/health").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
    }

    @Test
    fun `websocket receives initial snapshot, live capture, upload QR ready, offline toggle, and decrements client count on close`() = runBlocking {
        val started = server.start(port = 0)
        val wsClient = openWsClient(started.port)

        withTimeout(5_000L) {
            wsClient.opened.await()
            val initialMsg = wsClient.messages.receive()
            assertTrue(initialMsg.contains(""""state":"IDLE""""))
            assertTrue(initialMsg.contains(""""showQrPanel":true"""))

            val connectedState = server.serverState.first { it.connectedClients == 1 }
            assertEquals(1, connectedState.connectedClients)

            val captured = PhotoItemEntity(
                id = 101L,
                eventId = 1L,
                fileName = "DSC00101.JPG",
                captureDateKey = "2026-04-17",
                localFullPath = File(allowedFilesDir, "DSC00101.JPG").absolutePath,
                uploadStatus = UploadStatus.PENDING,
                localState = LocalStorageState.LOCAL_FULL,
            )
            photoStore[captured.id] = captured
            broadcaster.onPhotoCaptured(captured)

            val captureMsg = wsClient.messages.receive()
            assertTrue(captureMsg.contains(""""state":"PHOTO""""))
            assertTrue(captureMsg.contains(""""id":101"""))
            assertTrue(captureMsg.contains(""""imageUrl":"/api/photo/101?v=1""""))
            assertTrue(captureMsg.contains(""""qrStatus":"GENERATING""""))
            assertTrue(captureMsg.contains(""""qrSvgUrl":null"""))

            val uploaded = captured.copy(
                uploadStatus = UploadStatus.UPLOADED,
                driveFileId = "drv_101",
                driveFileUrl = "https://drive.google.com/file/d/drv_101/view",
            )
            photoStore[uploaded.id] = uploaded
            broadcaster.onPhotoUploaded(uploaded)

            val uploadedMsg = wsClient.messages.receive()
            assertTrue(uploadedMsg.contains(""""imageUrl":"/api/photo/101?v=1""""))
            assertTrue(uploadedMsg.contains(""""qrStatus":"READY""""))
            assertTrue(uploadedMsg.contains(""""qrSvgUrl":"/api/qr/101?v="""))

            broadcaster.setOfflineMode(true)
            val offlineMsg = wsClient.messages.receive()
            assertTrue(offlineMsg.contains(""""offlineMode":true"""))
            assertTrue(offlineMsg.contains(""""showQrPanel":false"""))
            assertTrue(offlineMsg.contains(""""qrStatus":"HIDDEN_OFFLINE""""))
            assertTrue(offlineMsg.contains(""""qrSvgUrl":null"""))

            wsClient.webSocket.close(1000, "test complete")
            wsClient.closed.await()

            val disconnectedState = server.serverState.first { it.connectedClients == 0 }
            assertEquals(0, disconnectedState.connectedClients)
        }
    }

    @Test
    fun `multiple concurrent websocket clients receive independent updates and isolate single-client disconnect`() = runBlocking {
        val started = server.start(port = 0)
        val clientA = openWsClient(started.port)
        val clientB = openWsClient(started.port)

        withTimeout(5_000L) {
            clientA.opened.await()
            clientB.opened.await()
            assertTrue(clientA.messages.receive().contains(""""state":"IDLE""""))
            assertTrue(clientB.messages.receive().contains(""""state":"IDLE""""))
            assertEquals(2, server.serverState.first { it.connectedClients == 2 }.connectedClients)

            val photo1 = PhotoItemEntity(
                id = 201L,
                eventId = 1L,
                fileName = "MULTI_1.JPG",
                captureDateKey = "2026-04-17",
                localFullPath = File(allowedFilesDir, "MULTI_1.JPG").absolutePath,
                uploadStatus = UploadStatus.PENDING,
                localState = LocalStorageState.LOCAL_FULL,
            )
            photoStore[photo1.id] = photo1
            broadcaster.onPhotoCaptured(photo1)

            assertTrue(clientA.messages.receive().contains(""""id":201"""))
            assertTrue(clientB.messages.receive().contains(""""id":201"""))

            // Disconnect client A; client B must remain connected and keep receiving broadcasts
            clientA.webSocket.close(1000, "client A leaving")
            clientA.closed.await()
            assertEquals(1, server.serverState.first { it.connectedClients == 1 }.connectedClients)

            val photo2 = photo1.copy(id = 202L, fileName = "MULTI_2.JPG")
            photoStore[photo2.id] = photo2
            broadcaster.onPhotoCaptured(photo2)

            assertTrue(clientB.messages.receive().contains(""""id":202"""))

            clientB.webSocket.close(1000, "client B leaving")
            clientB.closed.await()
            assertEquals(0, server.serverState.first { it.connectedClients == 0 }.connectedClients)
        }
    }

    @Test
    fun `photo and qr endpoints enforce allowedRoots, THUMB_ONLY and missing-full fallback, REJECTED and LOCAL_TRASH 404, and offline QR 404`() = runBlocking {
        val started = server.start(port = 0)
        val baseUrl = requireNotNull(started.url)

        val fullBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        val thumbBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDB.toByte(), 9, 8, 7)

        val fullFile = File(allowedFilesDir, "full.jpg").apply { writeBytes(fullBytes) }
        val thumbFile = File(allowedCacheDir, "thumb.jpg").apply { writeBytes(thumbBytes) }
        val outsideFile = File(forbiddenDir, "secret.jpg").apply { writeBytes(fullBytes) }

        photoStore[1L] = PhotoItemEntity(
            id = 1L,
            eventId = 1L,
            fileName = "full.jpg",
            captureDateKey = "2026-04-17",
            localFullPath = fullFile.absolutePath,
            thumbPath = thumbFile.absolutePath,
            uploadStatus = UploadStatus.UPLOADED,
            localState = LocalStorageState.LOCAL_FULL,
            driveFileUrl = "https://drive.google.com/file/d/drv_1/view",
        )
        photoStore[2L] = PhotoItemEntity(
            id = 2L,
            eventId = 1L,
            fileName = "thumb_only.jpg",
            captureDateKey = "2026-04-17",
            localFullPath = null,
            thumbPath = thumbFile.absolutePath,
            uploadStatus = UploadStatus.PENDING,
            localState = LocalStorageState.THUMB_ONLY,
        )
        photoStore[3L] = PhotoItemEntity(
            id = 3L,
            eventId = 1L,
            fileName = "trashed.jpg",
            captureDateKey = "2026-04-17",
            localFullPath = fullFile.absolutePath,
            uploadStatus = UploadStatus.UPLOADED,
            localState = LocalStorageState.LOCAL_TRASH,
            driveFileUrl = "https://drive.google.com/file/d/drv_3/view",
        )
        photoStore[4L] = PhotoItemEntity(
            id = 4L,
            eventId = 1L,
            fileName = "escape.jpg",
            captureDateKey = "2026-04-17",
            localFullPath = File(allowedFilesDir, "../outside/secret.jpg").path,
            uploadStatus = UploadStatus.PENDING,
            localState = LocalStorageState.LOCAL_FULL,
        )
        photoStore[5L] = PhotoItemEntity(
            id = 5L,
            eventId = 1L,
            fileName = "rejected.jpg",
            captureDateKey = "2026-04-17",
            localFullPath = fullFile.absolutePath,
            thumbPath = thumbFile.absolutePath,
            uploadStatus = UploadStatus.REJECTED,
            localState = LocalStorageState.LOCAL_FULL,
        )
        photoStore[6L] = PhotoItemEntity(
            id = 6L,
            eventId = 1L,
            fileName = "missing_full_fallback.jpg",
            captureDateKey = "2026-04-17",
            localFullPath = File(allowedFilesDir, "deleted_from_disk.jpg").absolutePath,
            thumbPath = thumbFile.absolutePath,
            uploadStatus = UploadStatus.UPLOADED,
            localState = LocalStorageState.LOCAL_FULL,
            driveFileUrl = "https://drive.google.com/file/d/drv_6/view",
        )
        assertTrue(outsideFile.exists())

        // 1. Authorized full JPG served with exact bytes & Cache-Control: no-store
        client.newCall(Request.Builder().url("$baseUrl/api/photo/1").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("no-store", resp.header("Cache-Control"))
            assertArrayEquals(fullBytes, resp.body?.bytes())
        }

        // 2. THUMB_ONLY falls back to thumbPath in cacheDir
        client.newCall(Request.Builder().url("$baseUrl/api/photo/2").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertArrayEquals(thumbBytes, resp.body?.bytes())
        }

        // 3. LOCAL_TRASH returns 404
        client.newCall(Request.Builder().url("$baseUrl/api/photo/3").get().build()).execute().use { resp ->
            assertEquals(404, resp.code)
        }

        // 4. Path traversal outside allowedRoots returns 403
        client.newCall(Request.Builder().url("$baseUrl/api/photo/4").get().build()).execute().use { resp ->
            assertEquals(403, resp.code)
        }

        // 5. REJECTED photo returns 404
        client.newCall(Request.Builder().url("$baseUrl/api/photo/5").get().build()).execute().use { resp ->
            assertEquals(404, resp.code)
        }

        // 6. Missing localFullPath on disk falls back to authorized thumbPath
        client.newCall(Request.Builder().url("$baseUrl/api/photo/6").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertArrayEquals(thumbBytes, resp.body?.bytes())
        }

        // 7. QR endpoint returns 200 image/svg+xml with locked #FFFFFF / #09090B for uploaded photo
        client.newCall(Request.Builder().url("$baseUrl/api/qr/1").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val contentType = resp.header("Content-Type")
            assertNotNull(contentType)
            assertTrue(contentType!!.startsWith("image/svg+xml"))
            val svg = resp.body?.string().orEmpty()
            assertTrue(svg.contains("""fill="#FFFFFF""""))
            assertTrue(svg.contains("""fill="#09090B""""))
        }

        // 8. QR endpoint returns 404 when photo is PENDING
        client.newCall(Request.Builder().url("$baseUrl/api/qr/2").get().build()).execute().use { resp ->
            assertEquals(404, resp.code)
        }

        // 9. QR endpoint returns 404 when Offline Mode is enabled
        broadcaster.setOfflineMode(true)
        client.newCall(Request.Builder().url("$baseUrl/api/qr/1").get().build()).execute().use { resp ->
            assertEquals(404, resp.code)
        }
    }
}
