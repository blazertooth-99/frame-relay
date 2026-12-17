package com.camflow

import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.camflow.ui.navigation.FrameRelayAppRoot

class MainActivity : ComponentActivity() {

    private val camFlowApp: CamFlowApp
        get() = application as CamFlowApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleUsbAttachIntent(intent)
        setContent {
            FrameRelayAppRoot(app = camFlowApp)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleUsbAttachIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        camFlowApp.usbDeviceMonitor.startMonitoring()
        camFlowApp.deviceTelemetryMonitor.start()
        camFlowApp.hdmiPresentationManager.attachActivity(this)
    }

    override fun onStop() {
        camFlowApp.hdmiPresentationManager.detachActivity(this)
        camFlowApp.usbDeviceMonitor.stopMonitoring()
        camFlowApp.deviceTelemetryMonitor.stop()
        super.onStop()
    }

    private fun handleUsbAttachIntent(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            camFlowApp.usbDeviceMonitor.scanConnectedDevices(autoRequestPermission = false)
        }
    }
}
