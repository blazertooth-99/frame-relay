package com.camflow.core.upload

/**
 * Exponential backoff schedule for transient upload failures: 5s -> 15s -> 30s (capped at 30s).
 */
object UploadBackoffPolicy {

    val BACKOFF_SCHEDULE_MS: LongArray = longArrayOf(5_000L, 15_000L, 30_000L)

    fun delayForAttempt(retryAttempt: Int): Long {
        val index = (retryAttempt.coerceAtLeast(1) - 1).coerceAtMost(BACKOFF_SCHEDULE_MS.lastIndex)
        return BACKOFF_SCHEDULE_MS[index]
    }
}
