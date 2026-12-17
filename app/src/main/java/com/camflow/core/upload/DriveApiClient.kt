package com.camflow.core.upload

import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class DriveFolderResult(
    val folderId: String,
    val webViewLink: String,
)

sealed class DriveApiException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause) {
    class Unauthorized(
        message: String = "Google Drive OAuth token unauthorized (HTTP 401)",
    ) : DriveApiException(message)

    class QuotaExceeded(
        message: String = "Google Drive storage quota exceeded (HTTP 403)",
    ) : DriveApiException(message)

    class RateLimited(
        val retryAfterSeconds: Long? = null,
        message: String = "Google Drive API rate limited (HTTP 429)",
    ) : DriveApiException(message)

    class TransientHttpError(
        val code: Int,
        message: String,
    ) : DriveApiException(message)

    class PermanentHttpError(
        val code: Int,
        message: String,
    ) : DriveApiException(message)
}

/**
 * OkHttp-based Google Drive REST API v3 client.
 *
 * Anti rate-limit invariant: calls `permissions.create(type="anyone", role="reader")`
 * ONLY ONCE when creating an Event Folder — never per uploaded photo.
 */
class DriveApiClient(
    private val okHttpClient: OkHttpClient,
    baseUrl: String = DEFAULT_BASE_URL,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val normalizedBaseUrl: String = baseUrl.trimEnd('/')

    suspend fun createPublicEventFolder(
        folderName: String,
        accessToken: String,
    ): DriveFolderResult = withContext(ioDispatcher) {
        require(folderName.isNotBlank()) { "folderName must not be blank" }
        require(accessToken.isNotBlank()) { "accessToken must not be blank" }

        // 1. Create folder metadata
        val createRequest = Request.Builder()
            .url("$normalizedBaseUrl/drive/v3/files?fields=id,webViewLink")
            .header("Authorization", "Bearer $accessToken")
            .post(DriveJsonCodec.encodeFolderMetadata(folderName).toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val (folderId, webViewLink) = executeCancellable(createRequest) { code, body, retryAfter ->
            if (code !in 200..299) {
                throw classifyHttpError(code, body, retryAfter)
            }
            val id = DriveJsonCodec.extractStringField(body, "id")?.takeIf { it.isNotBlank() }
                ?: throw DriveApiException.PermanentHttpError(
                    code = code,
                    message = "Drive folder creation response missing 'id'",
                )
            val link = DriveJsonCodec.extractStringField(body, "webViewLink")?.takeIf { it.isNotBlank() }
                ?: "https://drive.google.com/drive/folders/$id"
            id to link
        }

        // 2. Grant public reader permission ONCE at the Event Folder level
        val permissionRequest = Request.Builder()
            .url("$normalizedBaseUrl/drive/v3/files/$folderId/permissions")
            .header("Authorization", "Bearer $accessToken")
            .post(DriveJsonCodec.encodePublicReaderPermission().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        executeCancellable(permissionRequest) { code, body, retryAfter ->
            if (code !in 200..299) {
                throw classifyHttpError(code, body, retryAfter)
            }
        }

        DriveFolderResult(folderId = folderId, webViewLink = webViewLink)
    }

    private suspend fun <T> executeCancellable(
        request: Request,
        handler: (code: Int, body: String, retryAfter: String?) -> T,
    ): T {
        val call = okHttpClient.newCall(request)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        return try {
            call.execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                handler(response.code, bodyString, response.header("Retry-After"))
            }
        } catch (io: IOException) {
            coroutineContext.ensureActive()
            throw io
        } finally {
            cancelHandle?.dispose()
        }
    }

    companion object {
        const val DEFAULT_BASE_URL: String = "https://www.googleapis.com"
        internal val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun classifyHttpError(
            code: Int,
            body: String,
            retryAfterHeader: String? = null,
        ): DriveApiException {
            val reasons = DriveJsonCodec.extractAllStringFields(body, "reason")
            val apiMessage = DriveJsonCodec.extractStringField(body, "message")
            val detail = apiMessage ?: body.take(200).ifBlank { "HTTP $code" }

            return when (code) {
                401 -> DriveApiException.Unauthorized("HTTP 401: $detail")
                403 -> when {
                    reasons.any { it.equals("storageQuotaExceeded", ignoreCase = true) } ||
                        body.contains("storageQuotaExceeded", ignoreCase = true) ->
                        DriveApiException.QuotaExceeded("HTTP 403 storageQuotaExceeded: $detail")

                    reasons.any {
                        it.equals("userRateLimitExceeded", ignoreCase = true) ||
                            it.equals("rateLimitExceeded", ignoreCase = true)
                    } -> DriveApiException.RateLimited(
                        retryAfterSeconds = retryAfterHeader?.trim()?.toLongOrNull(),
                        message = "HTTP 403 rateLimitExceeded: $detail",
                    )

                    else -> DriveApiException.PermanentHttpError(code, "HTTP 403: $detail")
                }

                429 -> DriveApiException.RateLimited(
                    retryAfterSeconds = retryAfterHeader?.trim()?.toLongOrNull(),
                    message = "HTTP 429: $detail",
                )

                408, in 500..599 -> DriveApiException.TransientHttpError(code, "HTTP $code: $detail")
                else -> DriveApiException.PermanentHttpError(code, "HTTP $code: $detail")
            }
        }
    }
}
