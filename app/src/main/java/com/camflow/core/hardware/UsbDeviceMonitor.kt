package com.camflow.core.hardware

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class UsbModeAssessment {
    PTP_READY,
    MASS_STORAGE_DETECTED,
    UNSUPPORTED,
}

sealed interface CameraConnectionState {
    data object Disconnected : CameraConnectionState
    data class WrongUsbMode(
        val vendor: CameraVendorProfile,
        val hint: String,
    ) : CameraConnectionState

    data class PermissionRequired(
        val deviceName: String,
        val vendor: CameraVendorProfile,
    ) : CameraConnectionState

    data class Connected(
        val deviceName: String,
        val vendor: CameraVendorProfile,
    ) : CameraConnectionState
}

/**
 * Monitors USB-C OTG camera attach/detach/permission events and detects MSC vs PTP/MTP mode.
 */
class UsbDeviceMonitor(
    context: Context,
    private val usbManager: UsbManager =
        (context.applicationContext ?: context).getSystemService(Context.USB_SERVICE) as UsbManager,
) {
    private val appContext: Context = context.applicationContext ?: context
    private val _state = MutableStateFlow<CameraConnectionState>(CameraConnectionState.Disconnected)
    val state: StateFlow<CameraConnectionState> = _state.asStateFlow()

    @Volatile
    private var activeDevice: UsbDevice? = null
    val currentDevice: UsbDevice?
        get() = activeDevice

    private var isRegistered: Boolean = false

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val device = extractUsbDevice(intent)
                    if (device != null) {
                        evaluateDevice(device, autoRequestPermission = true)
                    } else {
                        scanConnectedDevices(autoRequestPermission = true)
                    }
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val detached = extractUsbDevice(intent)
                    if (detached == null || activeDevice == null || detached.deviceName == activeDevice?.deviceName) {
                        activeDevice = null
                        scanConnectedDevices(autoRequestPermission = false)
                    }
                }

                ACTION_USB_PERMISSION -> {
                    val device = extractUsbDevice(intent)
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (device != null) {
                        val vendor = CameraVendorProfile.fromVendorId(device.vendorId)
                        if (granted && assessDevice(device) == UsbModeAssessment.PTP_READY) {
                            activeDevice = device
                            _state.value = CameraConnectionState.Connected(
                                deviceName = displayNameFor(device, vendor),
                                vendor = vendor,
                            )
                        } else if (assessDevice(device) == UsbModeAssessment.PTP_READY) {
                            activeDevice = device
                            _state.value = CameraConnectionState.PermissionRequired(
                                deviceName = displayNameFor(device, vendor),
                                vendor = vendor,
                            )
                        }
                    }
                }
            }
        }
    }

    fun startMonitoring() {
        if (!isRegistered) {
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                addAction(ACTION_USB_PERMISSION)
            }
            ContextCompat.registerReceiver(
                appContext,
                usbReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            isRegistered = true
        }
        scanConnectedDevices(autoRequestPermission = false)
    }

    fun stopMonitoring() {
        if (isRegistered) {
            runCatching { appContext.unregisterReceiver(usbReceiver) }
            isRegistered = false
        }
    }

    fun scanConnectedDevices(autoRequestPermission: Boolean = false) {
        val devices = usbManager.deviceList.values
        val ptpDevice = devices.firstOrNull { assessDevice(it) == UsbModeAssessment.PTP_READY }
        if (ptpDevice != null) {
            evaluateDevice(ptpDevice, autoRequestPermission = autoRequestPermission)
            return
        }

        val mscDevice = devices.firstOrNull { assessDevice(it) == UsbModeAssessment.MASS_STORAGE_DETECTED }
        if (mscDevice != null) {
            activeDevice = null
            val vendor = CameraVendorProfile.fromVendorId(mscDevice.vendorId)
            _state.value = CameraConnectionState.WrongUsbMode(
                vendor = vendor,
                hint = vendor.pcRemoteHint,
            )
            return
        }

        activeDevice = null
        _state.value = CameraConnectionState.Disconnected
    }

    fun requestPermission(device: UsbDevice) {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val permissionIntent = Intent(ACTION_USB_PERMISSION).apply {
            setPackage(appContext.packageName)
        }
        val pendingIntent = PendingIntent.getBroadcast(appContext, 0, permissionIntent, flags)
        usbManager.requestPermission(device, pendingIntent)
    }

    fun openConnection(device: UsbDevice): UsbDeviceConnection? {
        if (!usbManager.hasPermission(device)) return null
        return usbManager.openDevice(device)
    }

    private fun evaluateDevice(device: UsbDevice, autoRequestPermission: Boolean) {
        val vendor = CameraVendorProfile.fromVendorId(device.vendorId)
        when (assessDevice(device)) {
            UsbModeAssessment.PTP_READY -> {
                activeDevice = device
                val name = displayNameFor(device, vendor)
                if (usbManager.hasPermission(device)) {
                    _state.value = CameraConnectionState.Connected(
                        deviceName = name,
                        vendor = vendor,
                    )
                } else {
                    _state.value = CameraConnectionState.PermissionRequired(
                        deviceName = name,
                        vendor = vendor,
                    )
                    if (autoRequestPermission) {
                        requestPermission(device)
                    }
                }
            }

            UsbModeAssessment.MASS_STORAGE_DETECTED -> {
                // Protect an already-active PTP camera when a USB-C PD Hub's SD card reader attaches.
                if (activeDevice == null) {
                    _state.value = CameraConnectionState.WrongUsbMode(
                        vendor = vendor,
                        hint = vendor.pcRemoteHint,
                    )
                }
            }

            UsbModeAssessment.UNSUPPORTED -> {
                if (activeDevice == null) {
                    _state.value = CameraConnectionState.Disconnected
                }
            }
        }
    }

    private fun assessDevice(device: UsbDevice): UsbModeAssessment {
        val classes = (0 until device.interfaceCount).map { idx ->
            device.getInterface(idx).interfaceClass
        }
        return assessInterfaceClasses(classes)
    }

    private fun displayNameFor(device: UsbDevice, vendor: CameraVendorProfile): String =
        device.productName?.trim()?.takeIf { it.isNotEmpty() }
            ?: "${vendor.name} (${device.deviceName})"

    private fun extractUsbDevice(intent: Intent): UsbDevice? =
        IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)

    companion object {
        const val ACTION_USB_PERMISSION: String = "com.camflow.USB_PERMISSION"

        /**
         * Pure JVM interface class evaluator for Hardware Preflight MSC vs MTP/PTP detection.
         */
        fun assessInterfaceClasses(interfaceClasses: List<Int>): UsbModeAssessment = when {
            PtpConstants.USB_CLASS_STILL_IMAGE in interfaceClasses -> UsbModeAssessment.PTP_READY
            PtpConstants.USB_CLASS_MASS_STORAGE in interfaceClasses -> UsbModeAssessment.MASS_STORAGE_DETECTED
            else -> UsbModeAssessment.UNSUPPORTED
        }
    }
}
