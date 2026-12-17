package com.camflow.feature.login

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.camflow.core.data.prefs.SettingsDataStore
import com.camflow.core.display.DisplayStateBroadcaster
import com.camflow.core.hardware.CameraConnectionState
import com.camflow.core.hardware.UsbDeviceMonitor
import com.camflow.core.upload.DriveAuthManager
import com.camflow.core.upload.DriveAuthState
import com.camflow.core.upload.GoogleAccountProfile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class LoginUiState(
    val authState: DriveAuthState = DriveAuthState.SignedOut,
    val cameraState: CameraConnectionState = CameraConnectionState.Disconnected,
    val isSigningIn: Boolean = false,
    val errorMessage: String? = null,
    val isOfflineReady: Boolean = false,
)

class LoginViewModel(
    private val driveAuthManager: DriveAuthManager,
    private val settingsDataStore: SettingsDataStore,
    private val usbDeviceMonitor: UsbDeviceMonitor,
    private val displayBroadcaster: DisplayStateBroadcaster,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val signInAction: suspend (uiContext: Context, serverClientId: String) -> Result<GoogleAccountProfile> =
        { uiContext, serverClientId ->
            driveAuthManager.signInWithCredentialManager(
                uiContext = uiContext,
                serverClientId = serverClientId,
            )
        },
) : ViewModel() {

    private val _isSigningIn = MutableStateFlow(false)
    private val _errorMessage = MutableStateFlow<String?>(null)

    val uiState: StateFlow<LoginUiState> = combine(
        driveAuthManager.authState,
        usbDeviceMonitor.state,
        _isSigningIn,
        _errorMessage,
        settingsDataStore.settingsFlow,
    ) { authState, cameraState, isSigningIn, errorMessage, settings ->
        LoginUiState(
            authState = authState,
            cameraState = cameraState,
            isSigningIn = isSigningIn,
            errorMessage = errorMessage,
            isOfflineReady = authState is DriveAuthState.OfflineMode || settings.offlineTetherMode,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = LoginUiState(
            authState = driveAuthManager.authState.value,
            cameraState = usbDeviceMonitor.state.value,
        ),
    )

    fun signInWithGoogle(
        uiContext: Context,
        serverClientId: String,
        onSignedIn: () -> Unit = {},
    ) {
        if (_isSigningIn.value) return
        if (serverClientId.isBlank()) {
            _errorMessage.value =
                "Google OAuth Server Client ID belum dikonfigurasi. Gunakan Offline Tether Mode untuk sesi lokal."
            return
        }

        viewModelScope.launch {
            _isSigningIn.value = true
            _errorMessage.value = null
            try {
                val result = signInAction(uiContext, serverClientId)
                result.fold(
                    onSuccess = {
                        withContext(ioDispatcher) {
                            settingsDataStore.setOfflineTetherMode(false)
                        }
                        displayBroadcaster.setOfflineMode(false)
                        onSignedIn()
                    },
                    onFailure = { err ->
                        _errorMessage.value = err.message ?: "Gagal masuk dengan Google Account."
                    },
                )
            } finally {
                _isSigningIn.value = false
            }
        }
    }

    fun startOfflineTetherMode(onEntered: () -> Unit = {}) {
        viewModelScope.launch {
            _errorMessage.value = null
            withContext(ioDispatcher) {
                settingsDataStore.setOfflineTetherMode(true)
                driveAuthManager.enterOfflineMode()
            }
            displayBroadcaster.setOfflineMode(true)
            onEntered()
        }
    }

    fun rescanUsb() {
        usbDeviceMonitor.scanConnectedDevices(autoRequestPermission = false)
    }

    fun requestUsbPermission() {
        val device = usbDeviceMonitor.currentDevice
        if (device != null) {
            usbDeviceMonitor.requestPermission(device)
        } else {
            usbDeviceMonitor.scanConnectedDevices(autoRequestPermission = true)
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    companion object {
        fun factory(
            driveAuthManager: DriveAuthManager,
            settingsDataStore: SettingsDataStore,
            usbDeviceMonitor: UsbDeviceMonitor,
            displayBroadcaster: DisplayStateBroadcaster,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return LoginViewModel(
                    driveAuthManager = driveAuthManager,
                    settingsDataStore = settingsDataStore,
                    usbDeviceMonitor = usbDeviceMonitor,
                    displayBroadcaster = displayBroadcaster,
                ) as T
            }
        }
    }
}
