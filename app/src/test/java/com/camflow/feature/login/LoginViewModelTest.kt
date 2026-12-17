package com.camflow.feature.login

import android.content.Context
import android.hardware.usb.UsbDevice
import com.camflow.core.data.prefs.AppSettings
import com.camflow.core.data.prefs.SettingsDataStore
import com.camflow.core.display.DisplayQrStatus
import com.camflow.core.display.DisplayStateBroadcaster
import com.camflow.core.hardware.CameraConnectionState
import com.camflow.core.hardware.CameraVendorProfile
import com.camflow.core.hardware.UsbDeviceMonitor
import com.camflow.core.upload.DriveAuthManager
import com.camflow.core.upload.DriveAuthState
import com.camflow.core.upload.GoogleAccountProfile
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var authStateFlow: MutableStateFlow<DriveAuthState>
    private lateinit var cameraStateFlow: MutableStateFlow<CameraConnectionState>
    private lateinit var settingsFlow: MutableStateFlow<AppSettings>

    private lateinit var driveAuthManager: DriveAuthManager
    private lateinit var settingsDataStore: SettingsDataStore
    private lateinit var usbDeviceMonitor: UsbDeviceMonitor
    private lateinit var displayBroadcaster: DisplayStateBroadcaster

    private var signInCalls: Int = 0
    private var signInHandler: suspend (Context, String) -> Result<GoogleAccountProfile> = { _, _ ->
        Result.failure(IllegalStateException("Unconfigured test sign-in handler"))
    }
    private lateinit var viewModel: LoginViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        signInCalls = 0
        authStateFlow = MutableStateFlow(DriveAuthState.SignedOut)
        cameraStateFlow = MutableStateFlow(CameraConnectionState.Disconnected)
        settingsFlow = MutableStateFlow(AppSettings())

        driveAuthManager = mockk(relaxed = true)
        every { driveAuthManager.authState } returns authStateFlow
        coEvery { driveAuthManager.enterOfflineMode() } answers {
            authStateFlow.value = DriveAuthState.OfflineMode
        }

        settingsDataStore = mockk(relaxed = true)
        every { settingsDataStore.settingsFlow } returns settingsFlow
        coEvery { settingsDataStore.setOfflineTetherMode(any()) } answers {
            val enabled = firstArg<Boolean>()
            settingsFlow.update { it.copy(offlineTetherMode = enabled) }
        }

        usbDeviceMonitor = mockk(relaxed = true)
        every { usbDeviceMonitor.state } returns cameraStateFlow
        every { usbDeviceMonitor.currentDevice } returns null

        displayBroadcaster = DisplayStateBroadcaster()

        viewModel = LoginViewModel(
            driveAuthManager = driveAuthManager,
            settingsDataStore = settingsDataStore,
            usbDeviceMonitor = usbDeviceMonitor,
            displayBroadcaster = displayBroadcaster,
            ioDispatcher = testDispatcher,
            signInAction = { ctx, clientId ->
                signInCalls++
                signInHandler(ctx, clientId)
            },
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `startOfflineTetherMode persists offline pref enters offline auth and hides Display QR`() = runTest(testDispatcher) {
        var enteredCallbackInvoked = false
        viewModel.startOfflineTetherMode { enteredCallbackInvoked = true }
        advanceUntilIdle()

        assertTrue(enteredCallbackInvoked)
        assertEquals(DriveAuthState.OfflineMode, viewModel.uiState.value.authState)
        assertTrue(viewModel.uiState.value.isOfflineReady)
        assertTrue(settingsFlow.value.offlineTetherMode)
        assertTrue(displayBroadcaster.state.value.offlineMode)
        assertFalse(displayBroadcaster.state.value.showQrPanel)
        assertEquals(DisplayQrStatus.HIDDEN_OFFLINE, displayBroadcaster.state.value.qrStatus)

        coVerify(exactly = 1) { settingsDataStore.setOfflineTetherMode(true) }
        coVerify(exactly = 1) { driveAuthManager.enterOfflineMode() }
    }

    @Test
    fun `hardware preflight reacts to Disconnected WrongUsbMode PermissionRequired and Connected`() = runTest(testDispatcher) {
        advanceUntilIdle()
        assertEquals(CameraConnectionState.Disconnected, viewModel.uiState.value.cameraState)

        val wrongMode = CameraConnectionState.WrongUsbMode(
            vendor = CameraVendorProfile.SONY,
            hint = CameraVendorProfile.SONY.pcRemoteHint,
        )
        cameraStateFlow.value = wrongMode
        advanceUntilIdle()
        assertEquals(wrongMode, viewModel.uiState.value.cameraState)

        val permRequired = CameraConnectionState.PermissionRequired(
            deviceName = "ILCE-7M4",
            vendor = CameraVendorProfile.SONY,
        )
        cameraStateFlow.value = permRequired
        advanceUntilIdle()
        assertEquals(permRequired, viewModel.uiState.value.cameraState)

        val connected = CameraConnectionState.Connected(
            deviceName = "ILCE-7M4",
            vendor = CameraVendorProfile.SONY,
        )
        cameraStateFlow.value = connected
        advanceUntilIdle()
        assertEquals(connected, viewModel.uiState.value.cameraState)
    }

    @Test
    fun `signInWithGoogle surfaces failure error and clearError resets it`() = runTest(testDispatcher) {
        val fakeContext = mockk<Context>(relaxed = true)
        signInHandler = { _, _ ->
            Result.failure(IllegalStateException("User cancelled Google sign-in"))
        }

        viewModel.signInWithGoogle(
            uiContext = fakeContext,
            serverClientId = "test-client-id.apps.googleusercontent.com",
        )
        advanceUntilIdle()

        assertEquals(1, signInCalls)
        assertFalse(viewModel.uiState.value.isSigningIn)
        assertEquals("User cancelled Google sign-in", viewModel.uiState.value.errorMessage)

        viewModel.clearError()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.errorMessage)
    }

    @Test
    fun `signInWithGoogle success disables offline mode and invokes callback`() = runTest(testDispatcher) {
        val fakeContext = mockk<Context>(relaxed = true)
        val profile = GoogleAccountProfile(email = "pro@framerelay.app", displayName = "Pro")
        signInHandler = { _, _ ->
            authStateFlow.value = DriveAuthState.SignedIn(profile)
            Result.success(profile)
        }

        var signedInCalled = false
        viewModel.signInWithGoogle(
            uiContext = fakeContext,
            serverClientId = "test-client-id.apps.googleusercontent.com",
            onSignedIn = { signedInCalled = true },
        )
        advanceUntilIdle()

        assertTrue(signedInCalled)
        assertEquals(1, signInCalls)
        assertFalse(viewModel.uiState.value.isSigningIn)
        assertNull(viewModel.uiState.value.errorMessage)
        assertEquals(DriveAuthState.SignedIn(profile), viewModel.uiState.value.authState)
        assertFalse(displayBroadcaster.state.value.offlineMode)
        coVerify(exactly = 1) { settingsDataStore.setOfflineTetherMode(false) }
    }

    @Test
    fun `blank serverClientId shows actionable error without calling CredentialManager`() = runTest(testDispatcher) {
        val fakeContext = mockk<Context>(relaxed = true)

        viewModel.signInWithGoogle(uiContext = fakeContext, serverClientId = "   ")
        advanceUntilIdle()

        assertEquals(0, signInCalls)
        assertFalse(viewModel.uiState.value.isSigningIn)
        assertTrue(viewModel.uiState.value.errorMessage?.contains("Offline Tether Mode") == true)
    }

    @Test
    fun `rescanUsb and requestUsbPermission delegate cleanly to UsbDeviceMonitor`() = runTest(testDispatcher) {
        viewModel.rescanUsb()
        verify(exactly = 1) { usbDeviceMonitor.scanConnectedDevices(autoRequestPermission = false) }

        val mockDevice = mockk<UsbDevice>(relaxed = true)
        every { usbDeviceMonitor.currentDevice } returns mockDevice
        viewModel.requestUsbPermission()
        verify(exactly = 1) { usbDeviceMonitor.requestPermission(mockDevice) }

        every { usbDeviceMonitor.currentDevice } returns null
        viewModel.requestUsbPermission()
        verify(exactly = 1) { usbDeviceMonitor.scanConnectedDevices(autoRequestPermission = true) }
    }
}
