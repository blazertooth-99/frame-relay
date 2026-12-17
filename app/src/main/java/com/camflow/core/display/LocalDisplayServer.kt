package com.camflow.core.display

import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.UploadStatus
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Embedded Ktor CIO HTTP + WebSocket server for the External Display Engine (`http://<ip>:8080`).
 *
 * Each `/ws` session runs an independent collector on [DisplayStateBroadcaster.state], eliminating
 * initial-snapshot ordering races and cross-client head-of-line blocking.
 */
class LocalDisplayServer(
    private val broadcaster: DisplayStateBroadcaster,
    private val photoLookup: suspend (Long) -> PhotoItemEntity?,
    private val allowedRoots: List<File>,
    @Suppress("UNUSED_PARAMETER")
    scope: CoroutineScope,
    private val hostAddressProvider: () -> String = { LocalNetworkAddressResolver.resolveLocalIpv4() },
    private val bindHost: String = "0.0.0.0",
) {
    private val lifecycleMutex = Mutex()
    private val sessions: MutableSet<DefaultWebSocketServerSession> = ConcurrentHashMap.newKeySet()

    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    private val _serverState = MutableStateFlow(DisplayServerState())
    val serverState: StateFlow<DisplayServerState> = _serverState.asStateFlow()

    suspend fun start(port: Int = 8080): DisplayServerState = lifecycleMutex.withLock {
        if (server != null && _serverState.value.isRunning) {
            return@withLock _serverState.value
        }

        val createdServer = embeddedServer(CIO, port = port, host = bindHost) {
            install(WebSockets) {
                pingPeriod = 15.seconds
                timeout = 15.seconds
                maxFrameSize = Long.MAX_VALUE
                masking = false
            }

            routing {
                get("/") {
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    call.respondText(
                        text = ExternalDisplayHtml.render(),
                        contentType = ContentType.Text.Html,
                        status = HttpStatusCode.OK,
                    )
                }

                get("/health") {
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    val payload = """{"status":"ok","clients":${sessions.size}}"""
                    call.respondText(
                        text = payload,
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.OK,
                    )
                }

                get("/api/state") {
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    call.respondText(
                        text = DisplayJsonCodec.encodeState(broadcaster.state.value),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.OK,
                    )
                }

                get("/api/photo/{id}") {
                    val photoId = call.parameters["id"]?.toLongOrNull()
                    if (photoId == null) {
                        call.respond(HttpStatusCode.NotFound)
                        return@get
                    }
                    val photo = photoLookup(photoId)
                    if (
                        photo == null ||
                        photo.localState == LocalStorageState.LOCAL_TRASH ||
                        photo.uploadStatus == UploadStatus.REJECTED
                    ) {
                        call.respond(HttpStatusCode.NotFound)
                        return@get
                    }

                    val candidates = listOfNotNull(
                        photo.localFullPath?.takeIf { it.isNotBlank() },
                        photo.thumbPath?.takeIf { it.isNotBlank() },
                    )
                    for (candidatePath in candidates) {
                        when (val result = resolveAuthorizedPhotoFile(candidatePath, allowedRoots)) {
                            is AuthorizedFileResult.Authorized -> {
                                call.response.header(HttpHeaders.CacheControl, "no-store")
                                call.respondFile(result.file)
                                return@get
                            }
                            AuthorizedFileResult.Forbidden -> {
                                call.respond(HttpStatusCode.Forbidden)
                                return@get
                            }
                            AuthorizedFileResult.NotFound -> continue
                        }
                    }
                    call.respond(HttpStatusCode.NotFound)
                }

                get("/api/qr/{id}") {
                    if (broadcaster.state.value.offlineMode) {
                        call.respond(HttpStatusCode.NotFound)
                        return@get
                    }
                    val photoId = call.parameters["id"]?.toLongOrNull()
                    if (photoId == null) {
                        call.respond(HttpStatusCode.NotFound)
                        return@get
                    }
                    val photo = photoLookup(photoId)
                    val driveUrl = photo?.driveFileUrl?.trim()?.takeIf { it.isNotEmpty() }
                    if (
                        photo == null ||
                        photo.localState == LocalStorageState.LOCAL_TRASH ||
                        photo.uploadStatus != UploadStatus.UPLOADED ||
                        driveUrl == null
                    ) {
                        call.respond(HttpStatusCode.NotFound)
                        return@get
                    }
                    val svg = DisplayJsonCodec.encodeQrSvg(driveUrl)
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    call.respondText(
                        text = svg,
                        contentType = ContentType.Image.SVG,
                        status = HttpStatusCode.OK,
                    )
                }

                webSocket("/ws") {
                    sessions.add(this)
                    updateConnectedClients()
                    val senderJob = launch {
                        try {
                            broadcaster.state.collect { frameState ->
                                val json = DisplayJsonCodec.encodeState(frameState)
                                send(Frame.Text(json))
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            runCatching { close() }
                        }
                    }
                    try {
                        for (frame in incoming) {
                            if (frame is Frame.Close) break
                        }
                    } finally {
                        senderJob.cancel()
                        sessions.remove(this)
                        updateConnectedClients()
                    }
                }
            }
        }

        try {
            createdServer.start(wait = false)
            val resolvedPort = createdServer.engine.resolvedConnectors().firstOrNull()?.port ?: port
            val hostAddress = hostAddressProvider().ifBlank { "127.0.0.1" }

            server = createdServer

            val nextState = DisplayServerState(
                isRunning = true,
                hostAddress = hostAddress,
                port = resolvedPort,
                url = "http://$hostAddress:$resolvedPort",
                connectedClients = sessions.size,
                lastError = null,
            )
            _serverState.value = nextState
            nextState
        } catch (ce: CancellationException) {
            runCatching { createdServer.stop(gracePeriodMillis = 100L, timeoutMillis = 500L) }
            throw ce
        } catch (err: Exception) {
            runCatching { createdServer.stop(gracePeriodMillis = 100L, timeoutMillis = 500L) }
            val errorState = _serverState.value.copy(
                isRunning = false,
                url = null,
                connectedClients = 0,
                lastError = err.message ?: err::class.java.simpleName,
            )
            _serverState.value = errorState
            errorState
        }
    }

    suspend fun stop() = lifecycleMutex.withLock {
        val activeSessions = sessions.toList()
        sessions.clear()
        for (session in activeSessions) {
            runCatching {
                session.close(CloseReason(CloseReason.Codes.GOING_AWAY, "Display server stopped"))
            }
        }

        val currentServer = server
        server = null
        if (currentServer != null) {
            runCatching {
                currentServer.stop(gracePeriodMillis = 250L, timeoutMillis = 1000L)
            }
        }

        _serverState.update { current ->
            DisplayServerState(
                isRunning = false,
                hostAddress = current.hostAddress,
                port = current.port,
                url = null,
                connectedClients = 0,
                lastError = null,
            )
        }
    }

    private fun updateConnectedClients() {
        val count = sessions.size
        _serverState.update { current ->
            if (current.connectedClients == count) current else current.copy(connectedClients = count)
        }
    }
}

internal sealed interface AuthorizedFileResult {
    data class Authorized(val file: File) : AuthorizedFileResult
    data object Forbidden : AuthorizedFileResult
    data object NotFound : AuthorizedFileResult
}

internal fun resolveAuthorizedPhotoFile(
    path: String?,
    allowedRoots: List<File>,
): AuthorizedFileResult {
    if (path.isNullOrBlank()) return AuthorizedFileResult.NotFound
    if (allowedRoots.isEmpty()) return AuthorizedFileResult.Forbidden
    val candidateFile = runCatching { File(path).canonicalFile }.getOrNull()
        ?: return AuthorizedFileResult.Forbidden
    val candidateCanonical = candidateFile.path
    val withinRoots = allowedRoots.any { root ->
        val rootCanonical = runCatching { root.canonicalPath }.getOrNull() ?: return@any false
        val prefix = if (rootCanonical.endsWith(File.separator)) {
            rootCanonical
        } else {
            rootCanonical + File.separator
        }
        candidateCanonical == rootCanonical || candidateCanonical.startsWith(prefix)
    }
    if (!withinRoots) return AuthorizedFileResult.Forbidden
    return if (candidateFile.isFile && candidateFile.canRead()) {
        AuthorizedFileResult.Authorized(candidateFile)
    } else {
        AuthorizedFileResult.NotFound
    }
}
