package com.camflow.core.upload

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.camflow.CamFlowApp
import com.camflow.core.data.db.UploadStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android 15 compliant USB tethering Foreground Service.
 *
 * Strictly uses `ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` (NEVER `dataSync`,
 * which is capped at 6h/24h on Android 15). When the USB cable is unplugged, this service
 * stops foreground mode cleanly and hands off any remaining pending/failed photos to
 * [RetryUploadWorker] (`WorkManager`).
 */
class TetherForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateObserverJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_USB_UNPLUGGED, ACTION_STOP_TETHER -> {
                handleStopAndHandoff()
                return START_NOT_STICKY
            }
        }

        val uploadingCount = intent?.getIntExtra(EXTRA_UPLOADING_COUNT, 0) ?: 0
        val pendingCount = intent?.getIntExtra(EXTRA_PENDING_COUNT, 0) ?: 0

        promoteToForeground(uploadingCount = uploadingCount, pendingCount = pendingCount)
        observeUploadPoolIfNeeded()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stateObserverJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun promoteToForeground(uploadingCount: Int, pendingCount: Int) {
        val notification = buildNotification(uploadingCount, pendingCount)
        val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            foregroundType,
        )
    }

    private fun observeUploadPoolIfNeeded() {
        if (stateObserverJob?.isActive == true) return
        val app = applicationContext as? CamFlowApp ?: return
        stateObserverJob = serviceScope.launch {
            app.uploadCoordinator.poolState.collectLatest { poolState ->
                val uploading = poolState.activeUploads.size
                val pending = withContext(Dispatchers.IO) {
                    app.database.photoDao().countByUploadStatus(UploadStatus.PENDING)
                }
                updateNotification(uploadingCount = uploading, pendingCount = pending)
            }
        }
    }

    private fun handleStopAndHandoff() {
        stateObserverJob?.cancel()
        stateObserverJob = null

        val app = applicationContext as? CamFlowApp
        if (app == null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        serviceScope.launch {
            val remainingCount = withContext(Dispatchers.IO) {
                val dao = app.database.photoDao()
                dao.countByUploadStatus(UploadStatus.PENDING) +
                    dao.countByUploadStatus(UploadStatus.FAILED) +
                    dao.countByUploadStatus(UploadStatus.UPLOADING)
            }
            if (remainingCount > 0) {
                RetryUploadWorker.enqueue(applicationContext)
            }
            ServiceCompat.stopForeground(this@TetherForegroundService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Live USB-C tether and Google Drive upload status"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(uploadingCount: Int, pendingCount: Int): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(NOTIFICATION_TITLE)
            .setContentText(formatNotificationText(uploadingCount, pendingCount))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

    private fun updateNotification(uploadingCount: Int, pendingCount: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(uploadingCount, pendingCount))
    }

    companion object {
        const val CHANNEL_ID: String = "camflow_tether_channel"
        const val NOTIFICATION_ID: Int = 3001
        private const val CHANNEL_NAME = "FrameRelay USB Tether"
        private const val NOTIFICATION_TITLE = "FrameRelay Tether"

        const val ACTION_START_TETHER: String = "com.camflow.action.START_TETHER"
        const val ACTION_UPDATE_STATUS: String = "com.camflow.action.UPDATE_TETHER_STATUS"
        const val ACTION_USB_UNPLUGGED: String = "com.camflow.action.USB_UNPLUGGED"
        const val ACTION_STOP_TETHER: String = "com.camflow.action.STOP_TETHER"

        const val EXTRA_UPLOADING_COUNT: String = "extra_uploading_count"
        const val EXTRA_PENDING_COUNT: String = "extra_pending_count"

        fun formatNotificationText(uploadingCount: Int, pendingCount: Int): String =
            "FrameRelay Tether · $uploadingCount uploading · $pendingCount pending"

        fun start(context: Context, uploadingCount: Int = 0, pendingCount: Int = 0) {
            val appContext = context.applicationContext ?: context
            val intent = Intent(appContext, TetherForegroundService::class.java).apply {
                action = ACTION_START_TETHER
                putExtra(EXTRA_UPLOADING_COUNT, uploadingCount)
                putExtra(EXTRA_PENDING_COUNT, pendingCount)
            }
            ContextCompat.startForegroundService(appContext, intent)
        }

        fun stopOnUsbUnplugged(context: Context) {
            val appContext = context.applicationContext ?: context
            val intent = Intent(appContext, TetherForegroundService::class.java).apply {
                action = ACTION_USB_UNPLUGGED
            }
            val delivered = runCatching { appContext.startService(intent) != null }.getOrDefault(false)
            if (!delivered) {
                appContext.stopService(Intent(appContext, TetherForegroundService::class.java))
                RetryUploadWorker.enqueue(appContext)
            }
        }
    }
}
