package com.camflow.core.upload

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink

data class UploadChunkProgress(
    val photoId: Long,
    val uploadedBytes: Long,
    val totalBytes: Long,
    val bytesPerSec: Long,
)

data class DriveUploadResult(
    val driveFileId: String,
    val webViewLink: String,
    val md5Checksum: String?,
)

class Md5MismatchException(
    val expectedMd5: String,
    val actualMd5: String,
) : IOException("MD5 checksum mismatch: expected=$expectedMd5, actual=$actualMd5")

interface DriveFileUploader {
    suspend fun uploadFile(
        file: File,
        fileName: String,
        driveFolderId: String,
        accessToken: String,
        existingSessionUri: String? = null,
        startOffsetBytes: Long = 0L,
        expectedMd5Hex: String? = null,
        onSessionCreated: suspend (String) -> Unit = {},
        onChunkUploaded: suspend (uploadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): DriveUploadResult
}

/**
 * Chunked Google Drive v3 Resumable Uploader.
 *
 * Streams files in [chunkSizeBytes] slices (default 2 MiB; must be a multiple of 256 KiB)
 * using [RandomAccessFile] with zero full-file RAM buffering.
 * Persists `sessionUri` and confirmed `uploadedBytes` after every chunk so 4G/5G drops
 * resume from the exact server-confirmed byte offset.
 *
 * NEVER calls `/permissions` — folder-level public reader permission is granted once at creation.
 */
class ResumableUploader(
    private val okHttpClient: OkHttpClient,
    baseUrl: String = DriveApiClient.DEFAULT_BASE_URL,
    private val chunkSizeBytes: Int = DEFAULT_CHUNK_BYTES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DriveFileUploader {
    private val normalizedBaseUrl: String = baseUrl.trimEnd('/')

    init {
        require(chunkSizeBytes >= MIN_CHUNK_BYTES && chunkSizeBytes % MIN_CHUNK_BYTES == 0) {
            "chunkSizeBytes ($chunkSizeBytes) must be >= $MIN_CHUNK_BYTES and a multiple of $MIN_CHUNK_BYTES"
        }
    }

    override suspend fun uploadFile(
        file: File,
        fileName: String,
        driveFolderId: String,
        accessToken: String,
        existingSessionUri: String?,
        startOffsetBytes: Long,
        expectedMd5Hex: String?,
        onSessionCreated: suspend (String) -> Unit,
        onChunkUploaded: suspend (uploadedBytes: Long, totalBytes: Long) -> Unit,
    ): DriveUploadResult = withContext(ioDispatcher) {
        require(file.exists() && file.isFile) { "Upload file does not exist: ${file.absolutePath}" }
        val totalBytes = file.length()
        require(totalBytes > 0L) { "Upload file must not be empty: ${file.absolutePath}" }
        require(accessToken.isNotBlank()) { "accessToken must not be blank" }

        var sessionUri: String
        var offset: Long

        if (existingSessionUri.isNullOrBlank()) {
            sessionUri = initiateSession(
                fileName = fileName,
                driveFolderId = driveFolderId,
                totalBytes = totalBytes,
                accessToken = accessToken,
            )
            onSessionCreated(sessionUri)
            offset = 0L
        } else {
            val probe = querySessionOffset(
                sessionUri = existingSessionUri,
                totalBytes = totalBytes,
                accessToken = accessToken,
            )
            when (probe) {
                is ResumeProbe.Completed -> {
                    verifyMd5(expectedMd5Hex, probe.result.md5Checksum)
                    onChunkUploaded(totalBytes, totalBytes)
                    return@withContext probe.result
                }

                is ResumeProbe.ResumeAt -> {
                    sessionUri = existingSessionUri
                    offset = probe.nextOffsetBytes.coerceIn(0L, totalBytes)
                    if (offset != startOffsetBytes) {
                        onChunkUploaded(offset, totalBytes)
                    }
                }

                ResumeProbe.Expired -> {
                    sessionUri = initiateSession(
                        fileName = fileName,
                        driveFolderId = driveFolderId,
                        totalBytes = totalBytes,
                        accessToken = accessToken,
                    )
                    onSessionCreated(sessionUri)
                    offset = 0L
                    onChunkUploaded(0L, totalBytes)
                }
            }
        }

        var restartedOnExpiry = false
        while (offset < totalBytes) {
            coroutineContext.ensureActive()

            val remaining = totalBytes - offset
            val chunkLength = minOf(chunkSizeBytes.toLong(), remaining)
            val endInclusive = offset + chunkLength - 1L

            val chunkRequest = Request.Builder()
                .url(sessionUri)
                .header("Authorization", "Bearer $accessToken")
                .header("Content-Range", "bytes $offset-$endInclusive/$totalBytes")
                .put(FileSliceRequestBody(file, offset, chunkLength, JPEG_MEDIA_TYPE))
                .build()

            val response = executeRequest(chunkRequest)
            when (response.code) {
                HTTP_RESUME_INCOMPLETE -> {
                    val confirmedEnd = parseRangeEndOffset(response.rangeHeader)
                    val nextOffset = if (confirmedEnd != null) confirmedEnd + 1L else endInclusive + 1L
                    if (nextOffset <= offset) {
                        throw DriveApiException.TransientHttpError(
                            code = response.code,
                            message = "Resumable upload offset did not advance (offset=$offset, next=$nextOffset)",
                        )
                    }
                    offset = nextOffset.coerceAtMost(totalBytes)
                    onChunkUploaded(offset, totalBytes)
                }

                200, 201 -> {
                    val result = parseUploadResult(response.code, response.body)
                    verifyMd5(expectedMd5Hex, result.md5Checksum)
                    onChunkUploaded(totalBytes, totalBytes)
                    return@withContext result
                }

                404, 410 -> {
                    if (!restartedOnExpiry) {
                        restartedOnExpiry = true
                        sessionUri = initiateSession(
                            fileName = fileName,
                            driveFolderId = driveFolderId,
                            totalBytes = totalBytes,
                            accessToken = accessToken,
                        )
                        onSessionCreated(sessionUri)
                        offset = 0L
                        onChunkUploaded(0L, totalBytes)
                    } else {
                        throw DriveApiClient.classifyHttpError(
                            code = response.code,
                            body = response.body,
                            retryAfterHeader = response.retryAfterHeader,
                        )
                    }
                }

                else -> throw DriveApiClient.classifyHttpError(
                    code = response.code,
                    body = response.body,
                    retryAfterHeader = response.retryAfterHeader,
                )
            }
        }

        throw DriveApiException.TransientHttpError(
            code = HTTP_RESUME_INCOMPLETE,
            message = "Upload reached EOF ($totalBytes bytes) without final 200/201 response",
        )
    }

    private suspend fun initiateSession(
        fileName: String,
        driveFolderId: String,
        totalBytes: Long,
        accessToken: String,
    ): String {
        val initRequest = Request.Builder()
            .url("$normalizedBaseUrl/upload/drive/v3/files?uploadType=resumable&fields=id,webViewLink,md5Checksum")
            .header("Authorization", "Bearer $accessToken")
            .header("X-Upload-Content-Type", JPEG_MIME_TYPE)
            .header("X-Upload-Content-Length", totalBytes.toString())
            .post(
                DriveJsonCodec.encodeUploadMetadata(fileName, driveFolderId)
                    .toRequestBody(DriveApiClient.JSON_MEDIA_TYPE),
            )
            .build()

        val response = executeRequest(initRequest)
        if (response.code !in 200..299) {
            throw DriveApiClient.classifyHttpError(
                code = response.code,
                body = response.body,
                retryAfterHeader = response.retryAfterHeader,
            )
        }
        return response.resolvedLocation?.takeIf { it.isNotBlank() }
            ?: throw DriveApiException.PermanentHttpError(
                code = response.code,
                message = "Resumable session initiation missing Location header",
            )
    }

    private suspend fun querySessionOffset(
        sessionUri: String,
        totalBytes: Long,
        accessToken: String,
    ): ResumeProbe {
        val probeRequest = Request.Builder()
            .url(sessionUri)
            .header("Authorization", "Bearer $accessToken")
            .header("Content-Range", "bytes */$totalBytes")
            .put(EMPTY_BODY)
            .build()

        val response = executeRequest(probeRequest)
        return when (response.code) {
            HTTP_RESUME_INCOMPLETE -> {
                val endOffset = parseRangeEndOffset(response.rangeHeader)
                ResumeProbe.ResumeAt(nextOffsetBytes = if (endOffset != null) endOffset + 1L else 0L)
            }

            200, 201 -> ResumeProbe.Completed(parseUploadResult(response.code, response.body))
            404, 410 -> ResumeProbe.Expired
            else -> throw DriveApiClient.classifyHttpError(
                code = response.code,
                body = response.body,
                retryAfterHeader = response.retryAfterHeader,
            )
        }
    }

    private suspend fun executeRequest(request: Request): HttpResponseSnapshot {
        val call = okHttpClient.newCall(request)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        return try {
            call.execute().use { response ->
                val rawLocation = response.header("Location")
                val resolvedLocation = rawLocation?.let { loc ->
                    response.request.url.resolve(loc)?.toString() ?: loc
                }
                HttpResponseSnapshot(
                    code = response.code,
                    body = response.body?.string().orEmpty(),
                    resolvedLocation = resolvedLocation,
                    rangeHeader = response.header("Range"),
                    retryAfterHeader = response.header("Retry-After"),
                )
            }
        } catch (io: IOException) {
            coroutineContext.ensureActive()
            throw io
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun parseUploadResult(code: Int, body: String): DriveUploadResult {
        val fileId = DriveJsonCodec.extractStringField(body, "id")?.takeIf { it.isNotBlank() }
            ?: throw DriveApiException.PermanentHttpError(
                code = code,
                message = "Drive upload response missing 'id'",
            )
        val webViewLink = DriveJsonCodec.extractStringField(body, "webViewLink")?.takeIf { it.isNotBlank() }
            ?: "https://drive.google.com/file/d/$fileId/view"
        val md5Checksum = DriveJsonCodec.extractStringField(body, "md5Checksum")?.takeIf { it.isNotBlank() }
        return DriveUploadResult(
            driveFileId = fileId,
            webViewLink = webViewLink,
            md5Checksum = md5Checksum,
        )
    }

    private fun verifyMd5(expectedMd5Hex: String?, actualMd5Hex: String?) {
        if (!expectedMd5Hex.isNullOrBlank() && !actualMd5Hex.isNullOrBlank()) {
            if (!expectedMd5Hex.equals(actualMd5Hex, ignoreCase = true)) {
                throw Md5MismatchException(
                    expectedMd5 = expectedMd5Hex,
                    actualMd5 = actualMd5Hex,
                )
            }
        }
    }

    private sealed interface ResumeProbe {
        data class ResumeAt(val nextOffsetBytes: Long) : ResumeProbe
        data class Completed(val result: DriveUploadResult) : ResumeProbe
        data object Expired : ResumeProbe
    }

    private data class HttpResponseSnapshot(
        val code: Int,
        val body: String,
        val resolvedLocation: String?,
        val rangeHeader: String?,
        val retryAfterHeader: String?,
    )

    private class FileSliceRequestBody(
        private val file: File,
        private val offset: Long,
        private val length: Long,
        private val contentType: MediaType,
    ) : RequestBody() {
        override fun contentType(): MediaType = contentType
        override fun contentLength(): Long = length

        override fun writeTo(sink: BufferedSink) {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset)
                val buffer = ByteArray(STREAM_BUFFER_BYTES)
                var remaining = length
                while (remaining > 0L) {
                    val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                    val read = raf.read(buffer, 0, toRead)
                    if (read == -1) {
                        throw EOFException(
                            "Unexpected EOF reading ${file.name} at offset=${offset + (length - remaining)}",
                        )
                    }
                    sink.write(buffer, 0, read)
                    remaining -= read
                }
            }
        }
    }

    companion object {
        const val MIN_CHUNK_BYTES: Int = 256 * 1024
        const val DEFAULT_CHUNK_BYTES: Int = 2 * 1024 * 1024
        private const val HTTP_RESUME_INCOMPLETE = 308
        private const val STREAM_BUFFER_BYTES = 16 * 1024
        private const val JPEG_MIME_TYPE = "image/jpeg"

        private val JPEG_MEDIA_TYPE: MediaType = JPEG_MIME_TYPE.toMediaType()
        private val EMPTY_BODY: RequestBody = ByteArray(0).toRequestBody(null, 0, 0)
        private val RANGE_HEADER_REGEX = Regex("""bytes=\d+-(\d+)""", RegexOption.IGNORE_CASE)

        internal fun parseRangeEndOffset(rangeHeader: String?): Long? {
            if (rangeHeader.isNullOrBlank()) return null
            return RANGE_HEADER_REGEX.find(rangeHeader)?.groupValues?.getOrNull(1)?.toLongOrNull()
        }
    }
}
