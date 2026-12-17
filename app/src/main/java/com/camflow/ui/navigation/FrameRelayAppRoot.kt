package com.camflow.ui.navigation

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.camflow.CamFlowApp
import com.camflow.core.data.prefs.AppSettings
import com.camflow.core.data.prefs.DisplayMode
import com.camflow.core.theme.CamFlowTheme
import com.camflow.core.theme.CamFlowThemeTokens
import com.camflow.core.theme.CamFlowTypography
import com.camflow.core.upload.DriveAuthState
import com.camflow.feature.dashboard.DashboardScreen
import com.camflow.feature.dashboard.DashboardViewModel
import com.camflow.feature.gallery.GalleryScreen
import com.camflow.feature.gallery.GalleryViewModel
import com.camflow.feature.login.LoginScreen
import com.camflow.feature.login.LoginViewModel
import com.camflow.feature.preview.LivePreviewScreen
import com.camflow.feature.preview.LivePreviewViewModel
import com.camflow.feature.settings.SettingsScreen
import com.camflow.feature.settings.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

@Composable
fun FrameRelayAppRoot(
    app: CamFlowApp,
    serverClientId: String = "",
) {
    val settings by app.settingsDataStore.settingsFlow.collectAsStateWithLifecycle(
        initialValue = AppSettings(),
    )

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    var autoStartAttempted by remember { mutableStateOf(false) }
    var pendingPreviewPhotoId by remember { mutableStateOf<Long?>(null) }

    // Collect persisted DataStore settings directly (never applying synthetic default initialValue)
    // and run one-shot 24h trash auto-purge when enabled.
    LaunchedEffect(app) {
        var trashPurged = false
        app.settingsDataStore.settingsFlow.collect { persisted ->
            app.displayBroadcaster.applySettings(persisted)
            if (!trashPurged) {
                trashPurged = true
                if (persisted.autoPurgeTrash24h) {
                    withContext(Dispatchers.IO) {
                        app.storageManager.purgeTrashOlderThan24h()
                    }
                    app.deviceTelemetryMonitor.refreshStorage()
                }
            }
        }
    }

    // Auto-start External Display once when entering Dashboard if displayAutoStart is enabled.
    LaunchedEffect(app, currentRoute) {
        if (!autoStartAttempted && currentRoute != null && currentRoute != FrameRelayDestination.Login.route) {
            autoStartAttempted = true
            val persisted = withContext(Dispatchers.IO) {
                app.settingsDataStore.settingsFlow.first()
            }
            if (persisted.displayAutoStart && !app.localDisplayServer.serverState.value.isRunning) {
                val started = withContext(Dispatchers.IO) {
                    app.localDisplayServer.start(port = persisted.displayPort)
                }
                if (started.isRunning && persisted.displayMode == DisplayMode.HDMI_PRESENTATION) {
                    app.hdmiPresentationManager.start()
                }
            }
        }
    }

    val authState by app.driveAuthManager.authState.collectAsStateWithLifecycle()
    val startDestination = remember {
        if (authState !is DriveAuthState.SignedOut) {
            FrameRelayDestination.Dashboard.route
        } else {
            FrameRelayDestination.Login.route
        }
    }

    val showBottomBar = currentRoute != null && currentRoute != FrameRelayDestination.Login.route

    CamFlowTheme(themeMode = settings.themeMode) {
        val colors = CamFlowThemeTokens.colors
        val view = LocalView.current
        if (!view.isInEditMode) {
            SideEffect {
                val window = (view.context as? Activity)?.window ?: return@SideEffect
                val insetsController = WindowInsetsControllerCompat(window, view)
                insetsController.isAppearanceLightStatusBars = !colors.isDark
                insetsController.isAppearanceLightNavigationBars = !colors.isDark
            }
        }

        Scaffold(
            containerColor = colors.bgCanvas,
            bottomBar = {
                if (showBottomBar) {
                    FrameRelayBottomBar(
                        currentRoute = currentRoute,
                        onSelectTab = { tab ->
                            navController.navigate(tab.destination.route) {
                                popUpTo(FrameRelayDestination.Dashboard.route) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                    )
                }
            },
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = startDestination,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                composable(FrameRelayDestination.Login.route) {
                    val loginViewModel: LoginViewModel = viewModel(
                        factory = LoginViewModel.factory(
                            driveAuthManager = app.driveAuthManager,
                            settingsDataStore = app.settingsDataStore,
                            usbDeviceMonitor = app.usbDeviceMonitor,
                            displayBroadcaster = app.displayBroadcaster,
                        ),
                    )
                    LoginScreen(
                        viewModel = loginViewModel,
                        serverClientId = serverClientId,
                        onNavigateToDashboard = {
                            navController.navigate(FrameRelayDestination.Dashboard.route) {
                                popUpTo(FrameRelayDestination.Login.route) { inclusive = true }
                                launchSingleTop = true
                            }
                        },
                    )
                }

                composable(FrameRelayDestination.Dashboard.route) {
                    val dashboardViewModel: DashboardViewModel = viewModel(
                        factory = DashboardViewModel.factory(
                            settingsDataStore = app.settingsDataStore,
                            eventDao = app.database.eventDao(),
                            photoDao = app.database.photoDao(),
                            usbDeviceMonitor = app.usbDeviceMonitor,
                            driveAuthManager = app.driveAuthManager,
                            driveApiClient = app.driveApiClient,
                            uploadCoordinator = app.uploadCoordinator,
                            displayBroadcaster = app.displayBroadcaster,
                            localDisplayServer = app.localDisplayServer,
                            hdmiPresentationManager = app.hdmiPresentationManager,
                            deviceTelemetryMonitor = app.deviceTelemetryMonitor,
                        ),
                    )
                    DashboardScreen(
                        viewModel = dashboardViewModel,
                        onNavigateToGallery = {
                            navController.navigate(FrameRelayDestination.Gallery.route) {
                                popUpTo(FrameRelayDestination.Dashboard.route) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onNavigateToLogin = {
                            navController.navigate(FrameRelayDestination.Login.route) {
                                launchSingleTop = true
                            }
                        },
                    )
                }

                composable(FrameRelayDestination.Preview.route) {
                    val livePreviewViewModel: LivePreviewViewModel = viewModel(
                        factory = LivePreviewViewModel.factory(
                            settingsDataStore = app.settingsDataStore,
                            eventDao = app.database.eventDao(),
                            photoDao = app.database.photoDao(),
                            editPresetManager = app.editPresetManager,
                            quickEditProcessor = app.quickEditProcessor,
                            editRecipeClipboard = app.editRecipeClipboard,
                            displayBroadcaster = app.displayBroadcaster,
                            uploadCoordinator = app.uploadCoordinator,
                            driveAuthManager = app.driveAuthManager,
                            deviceTelemetryMonitor = app.deviceTelemetryMonitor,
                        ),
                    )
                    LivePreviewScreen(
                        viewModel = livePreviewViewModel,
                        initialPhotoId = pendingPreviewPhotoId,
                        onInitialPhotoConsumed = { pendingPreviewPhotoId = null },
                    )
                }

                composable(FrameRelayDestination.Gallery.route) {
                    val galleryViewModel: GalleryViewModel = viewModel(
                        factory = GalleryViewModel.factory(
                            settingsDataStore = app.settingsDataStore,
                            eventDao = app.database.eventDao(),
                            photoDao = app.database.photoDao(),
                            storageManager = app.storageManager,
                            editPresetManager = app.editPresetManager,
                            editRecipeClipboard = app.editRecipeClipboard,
                            displayBroadcaster = app.displayBroadcaster,
                            uploadCoordinator = app.uploadCoordinator,
                            deviceTelemetryMonitor = app.deviceTelemetryMonitor,
                        ),
                    )
                    GalleryScreen(
                        viewModel = galleryViewModel,
                        onOpenPhotoPreview = { photoId ->
                            pendingPreviewPhotoId = photoId
                            navController.navigate(FrameRelayDestination.Preview.route) {
                                popUpTo(FrameRelayDestination.Dashboard.route) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                    )
                }

                composable(FrameRelayDestination.Settings.route) {
                    val settingsViewModel: SettingsViewModel = viewModel(
                        factory = SettingsViewModel.factory(
                            settingsDataStore = app.settingsDataStore,
                            editPresetManager = app.editPresetManager,
                            storageManager = app.storageManager,
                            eventDao = app.database.eventDao(),
                            photoDao = app.database.photoDao(),
                            uploadCoordinator = app.uploadCoordinator,
                            onStorageMutated = { app.deviceTelemetryMonitor.refreshStorage() },
                        ),
                    )
                    SettingsScreen(viewModel = settingsViewModel)
                }
            }
        }
    }
}

@Composable
private fun FrameRelayBottomBar(
    currentRoute: String?,
    onSelectTab: (BottomNavTab) -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.bgSurface)
            .navigationBarsPadding(),
    ) {
        HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BottomNavTab.entries.forEach { tab ->
                val selected = currentRoute == tab.destination.route
                val tint = if (selected) colors.accentPrimary else colors.textSecondary
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 56.dp)
                        .clickable { onSelectTab(tab) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Top,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(if (selected) colors.accentPrimary else colors.bgSurface),
                    )
                    Spacer(modifier = Modifier.height(7.dp))
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        tint = tint,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = tab.label,
                        style = CamFlowTypography.labelSmall,
                        color = tint,
                        maxLines = 1,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }
    }
}
