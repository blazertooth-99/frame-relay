package com.camflow.core.upload

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import com.camflow.CamFlowApp
import java.util.concurrent.TimeUnit

/**
 * WorkManager fallback for offline/unplugged upload retries.
 *
 * Per Android 15 FGS rules, [TetherForegroundService] stops when the USB cable disconnects
 * and delegates draining remaining pending/failed photos to this [CoroutineWorker] with
 * [NetworkType.CONNECTED] constraint.
 */
class RetryUploadWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val coordinator = coordinatorProvider?.invoke(applicationContext)
            ?: (applicationContext as? CamFlowApp)?.uploadCoordinator
            ?: return Result.failure()

        coordinator.recoverStuckUploads()
        coordinator.retryFailed()
        coordinator.drainPendingAndAwait()

        val state = coordinator.poolState.value
        if (state.poolError is UploadPoolError.AuthExpired ||
            state.poolError is UploadPoolError.DriveQuotaFull
        ) {
            // Requires user intervention (re-authenticate or free Google Drive quota).
            return Result.failure()
        }

        val remainingFailed = coordinator.countFailedUploads()
        val remainingPending = coordinator.countPendingUploads()
        return if (remainingFailed > 0 || remainingPending > 0) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME: String = "camflow_retry_uploads"

        @Volatile
        var coordinatorProvider: ((Context) -> FifoUploadCoordinator?)? = null

        fun buildWorkRequest(): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<RetryUploadWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS,
                )
                .build()

        fun enqueue(context: Context) {
            val appContext = context.applicationContext ?: context
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                buildWorkRequest(),
            )
        }
    }
}
