package com.camflow.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.graphics.vector.ImageVector

sealed class FrameRelayDestination(val route: String) {
    data object Login : FrameRelayDestination("login")
    data object Dashboard : FrameRelayDestination("dashboard")
    data object Preview : FrameRelayDestination("preview")
    data object Gallery : FrameRelayDestination("gallery")
    data object Settings : FrameRelayDestination("settings")
}

enum class BottomNavTab(
    val destination: FrameRelayDestination,
    val label: String,
    val icon: ImageVector,
) {
    DASHBOARD(
        destination = FrameRelayDestination.Dashboard,
        label = "Dashboard",
        icon = Icons.Outlined.Dashboard,
    ),
    PREVIEW(
        destination = FrameRelayDestination.Preview,
        label = "Preview",
        icon = Icons.Outlined.PhotoCamera,
    ),
    GALLERY(
        destination = FrameRelayDestination.Gallery,
        label = "Gallery",
        icon = Icons.Outlined.PhotoLibrary,
    ),
    SETTINGS(
        destination = FrameRelayDestination.Settings,
        label = "Settings",
        icon = Icons.Outlined.Settings,
    ),
}
