package com.camflow.core.hardware

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.StatFs
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class DeviceTelemetry(
    val batteryPercent: Int = 100,
    val temperatureCelsius: Float = 25.0f,
    val isCharging: Boolean = false,
    val storageTotalBytes: Long = 0L,
    val storageUsedBytes: Long = 0L,
)

/**
 * Monitors device battery level, charging state, thermal temperature (tenths of C),
 * and internal storage usage via StatFs on [ioDispatcher] (zero Main Thread I/O).
 */
class DeviceTelemetryMonitor(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val appContext: Context = context.applicationContext ?: context
    private val _telemetry = MutableStateFlow(DeviceTelemetry())
    val telemetry: StateFlow<DeviceTelemetry> = _telemetry.asStateFlow()

    private var isRegistered: Boolean = false
    private var monitorScope: CoroutineScope? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                applyBatteryIntent(intent)
            }
        }
    }

    fun start() {
        if (!isRegistered) {
            val stickyIntent = ContextCompat.registerReceiver(
                appContext,
                batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            isRegistered = true
            if (stickyIntent != null) {
                applyBatteryIntent(stickyIntent)
            }
        }
        val scope = monitorScope ?: CoroutineScope(SupervisorJob() + ioDispatcher).also {
            monitorScope = it
        }
        scope.launch {
            refreshStorage()
        }
    }

    suspend fun refreshStorage() {
        val (totalBytes, usedBytes) = withContext(ioDispatcher) {
            runCatching {
                val statFs = StatFs(appContext.filesDir.absolutePath)
                val total = statFs.totalBytes.coerceAtLeast(0L)
                val available = statFs.availableBytes.coerceAtLeast(0L)
                total to (total - available).coerceAtLeast(0L)
            }.getOrDefault(0L to 0L)
        }
        _telemetry.update { current ->
            current.copy(
                storageTotalBytes = totalBytes,
                storageUsedBytes = usedBytes,
            )
        }
    }

    fun stop() {
        if (isRegistered) {
            runCatching { appContext.unregisterReceiver(batteryReceiver) }
            isRegistered = false
        }
        monitorScope?.cancel()
        monitorScope = null
    }

    private fun applyBatteryIntent(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (level >= 0 && scale > 0) {
            ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
        } else {
            _telemetry.value.batteryPercent
        }

        val rawTemp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val tempC = if (rawTemp != Int.MIN_VALUE) {
            rawTemp / 10f
        } else {
            _telemetry.value.temperatureCelsius
        }

        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        _telemetry.update { current ->
            current.copy(
                batteryPercent = percent,
                temperatureCelsius = tempC,
                isCharging = charging,
            )
        }
    }

    companion object {
        private const val BYTES_PER_KB = 1_024L
        private const val BYTES_PER_MB = 1_048_576L
        private const val BYTES_PER_GB = 1_073_741_824L

        fun formatBytesCompact(bytes: Long): String = com.camflow.core.hardware.formatBytesCompact(bytes)

        fun formatSpeedMbps(bytesPerSec: Long): String = com.camflow.core.hardware.formatSpeedMbps(bytesPerSec)

        internal fun formatBytesInternal(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe >= BYTES_PER_GB -> String.format(Locale.US, "%.2f GB", safe / BYTES_PER_GB.toDouble())
                safe >= BYTES_PER_MB -> String.format(Locale.US, "%.1f MB", safe / BYTES_PER_MB.toDouble())
                safe >= BYTES_PER_KB -> String.format(Locale.US, "%d KB", safe / BYTES_PER_KB)
                else -> "$safe B"
            }
        }
    }
}

fun formatBytesCompact(bytes: Long): String = DeviceTelemetryMonitor.formatBytesInternal(bytes)

fun formatSpeedMbps(bytesPerSec: Long): String {
    val safe = bytesPerSec.coerceAtLeast(0L)
    val mbps = (safe * 8.0) / 1_000_000.0
    return String.format(Locale.US, "%.1f Mbps", mbps)
}
