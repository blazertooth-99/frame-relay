package com.camflow.feature.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.camflow.core.data.db.PresetEntity
import com.camflow.core.data.db.PresetType
import com.camflow.core.data.prefs.AppSettings
import com.camflow.core.data.prefs.DisplayMode
import com.camflow.core.data.prefs.ResizeProfile
import com.camflow.core.data.prefs.WatermarkPosition
import com.camflow.core.theme.AppThemeMode
import com.camflow.core.theme.CamFlowMonoStyles
import com.camflow.core.theme.CamFlowTheme
import com.camflow.core.theme.CamFlowThemeTokens
import com.camflow.core.theme.CamFlowTypography
import com.camflow.core.theme.camFlowColorsFor
import com.camflow.ui.components.BadgeVariant
import com.camflow.ui.components.StatusBadge
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val presetPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            coroutineScope.launch {
                val staged = withContext(Dispatchers.IO) {
                    stageUriToTempFile(context, uri, subDir = "preset_import_tmp")
                }
                if (staged != null) {
                    val (displayName, tempFile) = staged
                    viewModel.importPresetFile(
                        name = displayName.substringBeforeLast('.').ifBlank { "Preset" },
                        file = tempFile,
                        deleteSourceAfterImport = true,
                    )
                } else {
                    viewModel.reportError("Gagal membaca file preset dari penyimpanan perangkat.")
                }
            }
        }
    }

    val logoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            coroutineScope.launch {
                val savedLogo = withContext(Dispatchers.IO) {
                    saveWatermarkLogo(context, uri)
                }
                if (savedLogo != null) {
                    val s = uiState.settings
                    viewModel.setWatermarkConfig(
                        enabled = true,
                        logoPath = savedLogo.absolutePath,
                        position = s.watermarkPosition,
                        opacity = s.watermarkOpacity,
                        text = s.watermarkText,
                    )
                } else {
                    viewModel.reportError("Gagal menyimpan file logo watermark dari penyimpanan perangkat.")
                }
            }
        }
    }

    SettingsScreenContent(
        uiState = uiState,
        onThemeSelected = viewModel::setThemeMode,
        onResizeProfileSelected = viewModel::setResizeProfile,
        onWatermarkConfigChanged = { enabled, logoPath, position, opacity, text ->
            viewModel.setWatermarkConfig(
                enabled = enabled,
                logoPath = logoPath,
                position = position,
                opacity = opacity,
                text = text,
            )
        },
        onPickWatermarkLogo = {
            logoPickerLauncher.launch(arrayOf("image/png", "image/webp", "image/jpeg"))
        },
        onImportPresetClick = {
            presetPickerLauncher.launch(arrayOf("*/*"))
        },
        onDeletePreset = viewModel::deletePreset,
        onDisplayModeSelected = viewModel::setDisplayMode,
        onSaveDisplayPort = viewModel::setDisplayPort,
        onDisplayAutoStartChanged = viewModel::setDisplayAutoStart,
        onAutoPurgeTrashChanged = viewModel::setAutoPurgeTrash24h,
        onCleanUploadedCache = viewModel::cleanUploadedCache,
        onResetDatabaseConfirmed = viewModel::resetAndVacuumDatabase,
        onDismissMessages = viewModel::clearMessages,
        modifier = modifier,
    )
}

@Composable
fun SettingsScreenContent(
    uiState: SettingsUiState,
    onThemeSelected: (AppThemeMode) -> Unit,
    onResizeProfileSelected: (ResizeProfile) -> Unit,
    onWatermarkConfigChanged: (
        enabled: Boolean,
        logoPath: String?,
        position: WatermarkPosition,
        opacity: Float,
        text: String,
    ) -> Unit,
    onPickWatermarkLogo: () -> Unit,
    onImportPresetClick: () -> Unit,
    onDeletePreset: (Long) -> Unit,
    onDisplayModeSelected: (DisplayMode) -> Unit,
    onSaveDisplayPort: (Int) -> Unit,
    onDisplayAutoStartChanged: (Boolean) -> Unit,
    onAutoPurgeTrashChanged: (Boolean) -> Unit,
    onCleanUploadedCache: () -> Unit,
    onResetDatabaseConfirmed: () -> Unit,
    onDismissMessages: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors
    val settings = uiState.settings
    var showResetDialog by remember { mutableStateOf(false) }
    var portInput by remember(settings.displayPort) { mutableStateOf(settings.displayPort.toString()) }
    var watermarkTextInput by remember(settings.watermarkText) { mutableStateOf(settings.watermarkText) }
    var sliderOpacity by remember(settings.watermarkOpacity) {
        mutableFloatStateOf(settings.watermarkOpacity)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgCanvas),
    ) {
        // Screen Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.bgSurface),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "Settings & Field Setup",
                        style = CamFlowTypography.titleMedium,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "Tema Lingkungan · Export · Preset · Display · DB",
                        style = CamFlowMonoStyles.ExifReadout,
                        color = colors.textSecondary,
                    )
                }
                StatusBadge(
                    label = when (settings.themeMode) {
                        AppThemeMode.INDOOR_STUDIO -> "INDOOR"
                        AppThemeMode.OUTDOOR_DAYLIGHT -> "OUTDOOR"
                        AppThemeMode.NIGHT_DARKROOM -> "NIGHT"
                    },
                    variant = BadgeVariant.UPLOADING,
                )
            }
            HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Feedback banner (status or error)
            val feedbackText = uiState.errorMessage ?: uiState.statusMessage
            val isError = !uiState.errorMessage.isNullOrBlank()
            if (!feedbackText.isNullOrBlank()) {
                item(key = "feedback_banner") {
                    val accent = if (isError) colors.statusError else colors.statusSuccess
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(4.dp),
                        color = colors.bgSurface,
                        border = BorderStroke(1.dp, accent),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = feedbackText,
                                style = CamFlowTypography.bodySmall,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = onDismissMessages,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Tutup notifikasi",
                                    tint = colors.textSecondary,
                                )
                            }
                        }
                    }
                }
            }

            // 1. 3-Theme Environmental Switcher
            item(key = "section_theme") {
                SettingsSectionCard(title = "Tema Lingkungan (3-Theme Switcher)") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemeSwatchOption(
                            label = "Indoor Studio",
                            mode = AppThemeMode.INDOOR_STUDIO,
                            selected = settings.themeMode == AppThemeMode.INDOOR_STUDIO,
                            onClick = { onThemeSelected(AppThemeMode.INDOOR_STUDIO) },
                            modifier = Modifier.weight(1f),
                        )
                        ThemeSwatchOption(
                            label = "Outdoor AAA",
                            mode = AppThemeMode.OUTDOOR_DAYLIGHT,
                            selected = settings.themeMode == AppThemeMode.OUTDOOR_DAYLIGHT,
                            onClick = { onThemeSelected(AppThemeMode.OUTDOOR_DAYLIGHT) },
                            modifier = Modifier.weight(1f),
                        )
                        ThemeSwatchOption(
                            label = "Night OLED",
                            mode = AppThemeMode.NIGHT_DARKROOM,
                            selected = settings.themeMode == AppThemeMode.NIGHT_DARKROOM,
                            onClick = { onThemeSelected(AppThemeMode.NIGHT_DARKROOM) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // 2. Export & Watermark Settings
            item(key = "section_export_watermark") {
                SettingsSectionCard(title = "Export & Watermark Non-Destructive") {
                    Text(
                        text = "Profil Kompresi Upload",
                        style = CamFlowTypography.bodySmall,
                        color = colors.textSecondary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ProfileChoiceButton(
                            label = "2048px Q85",
                            selected = settings.resizeProfile == ResizeProfile.FAST_2048,
                            onClick = { onResizeProfileSelected(ResizeProfile.FAST_2048) },
                            modifier = Modifier.weight(1f),
                        )
                        ProfileChoiceButton(
                            label = "1200px Q80",
                            selected = settings.resizeProfile == ResizeProfile.WEB_1200,
                            onClick = { onResizeProfileSelected(ResizeProfile.WEB_1200) },
                            modifier = Modifier.weight(1f),
                        )
                        ProfileChoiceButton(
                            label = "Original Q95",
                            selected = settings.resizeProfile == ResizeProfile.ORIGINAL,
                            onClick = { onResizeProfileSelected(ResizeProfile.ORIGINAL) },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Aktifkan Watermark Export",
                                style = CamFlowTypography.titleSmall,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = "File JPG asli lokal tidak pernah diubah.",
                                style = CamFlowTypography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }
                        Switch(
                            checked = settings.watermarkEnabled,
                            onCheckedChange = { enabled ->
                                onWatermarkConfigChanged(
                                    enabled,
                                    settings.watermarkLogoPath,
                                    settings.watermarkPosition,
                                    settings.watermarkOpacity,
                                    watermarkTextInput,
                                )
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color(0xFFFFFFFF),
                                checkedTrackColor = colors.accentPrimary,
                            ),
                        )
                    }

                    // Position Selector
                    Text(
                        text = "Posisi Watermark",
                        style = CamFlowTypography.bodySmall,
                        color = colors.textSecondary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            WatermarkPosition.TOP_LEFT to "TL",
                            WatermarkPosition.TOP_RIGHT to "TR",
                            WatermarkPosition.BOTTOM_LEFT to "BL",
                            WatermarkPosition.BOTTOM_CENTER to "BC",
                            WatermarkPosition.BOTTOM_RIGHT to "BR",
                        ).forEach { (position, shortLabel) ->
                            ProfileChoiceButton(
                                label = shortLabel,
                                selected = settings.watermarkPosition == position,
                                onClick = {
                                    onWatermarkConfigChanged(
                                        settings.watermarkEnabled,
                                        settings.watermarkLogoPath,
                                        position,
                                        settings.watermarkOpacity,
                                        watermarkTextInput,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    // Opacity Slider
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Opasitas Watermark",
                            style = CamFlowTypography.bodySmall,
                            color = colors.textSecondary,
                        )
                        Text(
                            text = "${(sliderOpacity * 100f).roundToInt()}%",
                            style = CamFlowMonoStyles.ExifReadout,
                            color = colors.textPrimary,
                        )
                    }
                    Slider(
                        value = sliderOpacity,
                        onValueChange = { opacity -> sliderOpacity = opacity },
                        onValueChangeFinished = {
                            onWatermarkConfigChanged(
                                settings.watermarkEnabled,
                                settings.watermarkLogoPath,
                                settings.watermarkPosition,
                                sliderOpacity,
                                watermarkTextInput,
                            )
                        },
                        valueRange = 0.1f..1f,
                        colors = SliderDefaults.colors(
                            thumbColor = colors.accentPrimary,
                            activeTrackColor = colors.accentPrimary,
                            inactiveTrackColor = colors.bgSurfaceSubtle,
                        ),
                    )

                    // Watermark Text + Save
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = watermarkTextInput,
                            onValueChange = { watermarkTextInput = it },
                            label = { Text("Teks Watermark (Opsional)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = {
                                onWatermarkConfigChanged(
                                    settings.watermarkEnabled,
                                    settings.watermarkLogoPath,
                                    settings.watermarkPosition,
                                    settings.watermarkOpacity,
                                    watermarkTextInput,
                                )
                            },
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(1.dp, colors.borderDefault),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = "Simpan",
                                style = CamFlowTypography.labelLarge,
                                color = colors.textPrimary,
                            )
                        }
                    }

                    // Logo SAF Picker
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = onPickWatermarkLogo,
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(1.dp, colors.borderDefault),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.UploadFile,
                                contentDescription = "Pilih logo PNG watermark",
                                tint = colors.textPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (settings.watermarkLogoPath.isNullOrBlank()) {
                                    "Pilih Logo PNG"
                                } else {
                                    "Ganti Logo PNG"
                                },
                                style = CamFlowTypography.labelLarge,
                                color = colors.textPrimary,
                            )
                        }
                        if (!settings.watermarkLogoPath.isNullOrBlank()) {
                            OutlinedButton(
                                onClick = {
                                    onWatermarkConfigChanged(
                                        settings.watermarkEnabled,
                                        null,
                                        settings.watermarkPosition,
                                        settings.watermarkOpacity,
                                        watermarkTextInput,
                                    )
                                },
                                shape = RoundedCornerShape(4.dp),
                                border = BorderStroke(1.dp, colors.statusError),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    text = "Hapus Logo",
                                    style = CamFlowTypography.labelLarge,
                                    color = colors.statusError,
                                )
                            }
                        }
                    }
                }
            }

            // 3. Preset .xmp & .cube Manager
            item(key = "section_presets_header") {
                SettingsSectionCard(title = "Preset .xmp & .cube 3D LUT Manager") {
                    Text(
                        text = "Impor Lightroom/ACR .xmp atau .cube 3D LUT (17/33/65) untuk Quick Edit GPU.",
                        style = CamFlowTypography.bodySmall,
                        color = colors.textSecondary,
                    )
                    Button(
                        onClick = onImportPresetClick,
                        enabled = !uiState.isBusy,
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = Color(0xFFFFFFFF),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.UploadFile,
                            contentDescription = "Impor preset xmp atau cube",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Impor File .xmp / .cube",
                            style = CamFlowTypography.labelLarge,
                        )
                    }

                    if (uiState.presets.isEmpty()) {
                        Text(
                            text = "Belum ada preset tersimpan.",
                            style = CamFlowMonoStyles.ExifReadout,
                            color = colors.textSecondary,
                        )
                    }
                }
            }

            items(
                items = uiState.presets,
                key = { preset -> "preset_${preset.id}" },
            ) { preset ->
                PresetRow(
                    preset = preset,
                    onDelete = { onDeletePreset(preset.id) },
                )
            }

            // 4. External Display Settings
            item(key = "section_display") {
                SettingsSectionCard(title = "Pengaturan External Display") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ProfileChoiceButton(
                            label = "WebSocket LAN",
                            selected = settings.displayMode == DisplayMode.LOCAL_WEBSOCKET,
                            onClick = { onDisplayModeSelected(DisplayMode.LOCAL_WEBSOCKET) },
                            modifier = Modifier.weight(1f),
                        )
                        ProfileChoiceButton(
                            label = "HDMI Backup",
                            selected = settings.displayMode == DisplayMode.HDMI_PRESENTATION,
                            onClick = { onDisplayModeSelected(DisplayMode.HDMI_PRESENTATION) },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = { raw -> portInput = raw.filter { it.isDigit() }.take(5) },
                            label = { Text("Port Server (1024-65535)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = {
                                val parsed = portInput.toIntOrNull() ?: -1
                                onSaveDisplayPort(parsed)
                            },
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(1.dp, colors.borderDefault),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = "Simpan Port",
                                style = CamFlowTypography.labelLarge,
                                color = colors.textPrimary,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Auto-Start Display Server",
                                style = CamFlowTypography.titleSmall,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = "Jalankan server :${settings.displayPort} otomatis saat sesi dimulai.",
                                style = CamFlowTypography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }
                        Switch(
                            checked = settings.displayAutoStart,
                            onCheckedChange = onDisplayAutoStartChanged,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color(0xFFFFFFFF),
                                checkedTrackColor = colors.accentPrimary,
                            ),
                        )
                    }
                }
            }

            // 5. Storage & Database Maintenance
            item(key = "section_storage_db") {
                SettingsSectionCard(title = "Penyimpanan & Pemeliharaan Database") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Auto-Purge Trash 24 Jam",
                                style = CamFlowTypography.titleSmall,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = "Hapus file lokal di Sampah setelah 24 jam (file Drive tidak terhapus).",
                                style = CamFlowTypography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }
                        Switch(
                            checked = settings.autoPurgeTrash24h,
                            onCheckedChange = onAutoPurgeTrashChanged,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color(0xFFFFFFFF),
                                checkedTrackColor = colors.accentPrimary,
                            ),
                        )
                    }

                    OutlinedButton(
                        onClick = onCleanUploadedCache,
                        enabled = !uiState.isBusy,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, colors.borderDefault),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CleaningServices,
                            contentDescription = "Bersihkan cache uploaded",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Bersihkan Cache Uploaded (Keep ${settings.autoCleanKeepLastN})",
                            style = CamFlowTypography.labelLarge,
                            color = colors.textPrimary,
                        )
                    }

                    HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)

                    if (!uiState.canResetDatabase) {
                        Text(
                            text = "Reset DB terkunci otomatis: ${uiState.lockedEventCount} event terkunci, ${uiState.activeQueueCount} antrean upload aktif.",
                            style = CamFlowMonoStyles.ExifReadout,
                            color = colors.statusWarning,
                        )
                    }

                    OutlinedButton(
                        onClick = { showResetDialog = true },
                        enabled = uiState.canResetDatabase && !uiState.isBusy,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (uiState.canResetDatabase) colors.statusError else colors.borderDefault,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Storage,
                            contentDescription = "Reset dan Vacuum database",
                            tint = if (uiState.canResetDatabase) colors.statusError else colors.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Reset & Vacuum DB",
                            style = CamFlowTypography.labelLarge,
                            color = if (uiState.canResetDatabase) colors.statusError else colors.textSecondary,
                        )
                    }
                }
            }
        }
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            containerColor = colors.bgSurface,
            shape = RoundedCornerShape(6.dp),
            title = {
                Text(
                    text = "Konfirmasi Reset & Vacuum DB",
                    style = CamFlowTypography.titleMedium,
                    color = colors.textPrimary,
                )
            },
            text = {
                Text(
                    text = "Tindakan ini menghapus seluruh metadata sesi lokal dan menjalankan SQLite VACUUM. File yang sudah diunggah ke Google Drive tidak akan terhapus.",
                    style = CamFlowTypography.bodySmall,
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showResetDialog = false
                        onResetDatabaseConfirmed()
                    },
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFB91C1C),
                        contentColor = Color(0xFFFFFFFF),
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Ya, Reset DB",
                        style = CamFlowTypography.labelLarge,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showResetDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Batal",
                        style = CamFlowTypography.labelLarge,
                        color = colors.textSecondary,
                    )
                }
            },
        )
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = CamFlowTypography.titleSmall,
                color = colors.textPrimary,
            )
            content()
        }
    }
}

@Composable
private fun ThemeSwatchOption(
    label: String,
    mode: AppThemeMode,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeColors = CamFlowThemeTokens.colors
    val previewColors = camFlowColorsFor(mode)
    Surface(
        modifier = modifier
            .heightIn(min = 64.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(4.dp),
        color = previewColors.bgCanvas,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) activeColors.accentPrimary else activeColors.borderDefault,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(previewColors.bgSurface, RoundedCornerShape(2.dp)),
                )
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(previewColors.accentPrimary, RoundedCornerShape(2.dp)),
                )
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(previewColors.textPrimary, RoundedCornerShape(2.dp)),
                )
            }
            Text(
                text = label,
                style = CamFlowTypography.labelSmall,
                color = previewColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ProfileChoiceButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(4.dp),
        color = if (selected) colors.accentPrimary else colors.bgSurfaceSubtle,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) colors.accentPrimary else colors.borderDefault,
        ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
        ) {
            Text(
                text = label,
                style = CamFlowTypography.labelSmall,
                color = if (selected) Color(0xFFFFFFFF) else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PresetRow(
    preset: PresetEntity,
    onDelete: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(4.dp),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusBadge(
                label = if (preset.type == PresetType.CUBE_LUT) "3D LUT" else "XMP",
                variant = if (preset.type == PresetType.CUBE_LUT) {
                    BadgeVariant.UPLOADING
                } else {
                    BadgeVariant.UPLOADED
                },
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = preset.name,
                    style = CamFlowTypography.titleSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = File(preset.filePath).name,
                    style = CamFlowMonoStyles.ExifReadout,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "Hapus preset ${preset.name}",
                    tint = colors.statusError,
                )
            }
        }
    }
}

private fun stageUriToTempFile(
    context: Context,
    uri: Uri,
    subDir: String,
): Pair<String, File>? {
    val displayName = resolveDisplayName(context, uri) ?: "preset.xmp"
    val ext = displayName.substringAfterLast('.', "").ifBlank { "tmp" }
    val dir = File(context.cacheDir, subDir).apply { mkdirs() }
    val tempFile = File(dir, "import_${System.currentTimeMillis()}.$ext")
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output ->
                input.copyTo(output)
            }
        } ?: return null
        displayName to tempFile
    }.getOrElse {
        runCatching { tempFile.delete() }
        null
    }
}

private fun saveWatermarkLogo(context: Context, uri: Uri): File? {
    val dir = File(context.filesDir, "watermarks").apply { mkdirs() }
    val target = File(dir, "watermark_logo.png")
    val temp = File(dir, "watermark_logo.png.tmp")
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(temp).use { output ->
                input.copyTo(output)
            }
        } ?: return null
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) return null
        }
        target
    }.getOrElse {
        runCatching { temp.delete() }
        null
    }
}

private fun resolveDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
}

private fun sampleSettingsState(mode: AppThemeMode): SettingsUiState = SettingsUiState(
    settings = AppSettings(
        themeMode = mode,
        resizeProfile = ResizeProfile.FAST_2048,
        watermarkEnabled = true,
        watermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
        watermarkOpacity = 0.75f,
        watermarkText = "STUDIO FRAMERELAY",
        displayPort = 8080,
    ),
    presets = listOf(
        PresetEntity(
            id = 1L,
            name = "Wedding Warm Skin",
            type = PresetType.XMP_BASIC,
            filePath = "/data/files/presets/wedding_warm.xmp",
        ),
        PresetEntity(
            id = 2L,
            name = "Kodak 2383 Film",
            type = PresetType.CUBE_LUT,
            filePath = "/data/files/presets/kodak_2383.cube",
        ),
    ),
)

@Preview(name = "Settings - Indoor Studio", showBackground = true)
@Composable
private fun SettingsPreviewIndoor() {
    CamFlowTheme(themeMode = AppThemeMode.INDOOR_STUDIO) {
        SettingsScreenContent(
            uiState = sampleSettingsState(AppThemeMode.INDOOR_STUDIO),
            onThemeSelected = {},
            onResizeProfileSelected = {},
            onWatermarkConfigChanged = { _, _, _, _, _ -> },
            onPickWatermarkLogo = {},
            onImportPresetClick = {},
            onDeletePreset = {},
            onDisplayModeSelected = {},
            onSaveDisplayPort = {},
            onDisplayAutoStartChanged = {},
            onAutoPurgeTrashChanged = {},
            onCleanUploadedCache = {},
            onResetDatabaseConfirmed = {},
            onDismissMessages = {},
        )
    }
}

@Preview(name = "Settings - Outdoor Daylight", showBackground = true)
@Composable
private fun SettingsPreviewOutdoor() {
    CamFlowTheme(themeMode = AppThemeMode.OUTDOOR_DAYLIGHT) {
        SettingsScreenContent(
            uiState = sampleSettingsState(AppThemeMode.OUTDOOR_DAYLIGHT),
            onThemeSelected = {},
            onResizeProfileSelected = {},
            onWatermarkConfigChanged = { _, _, _, _, _ -> },
            onPickWatermarkLogo = {},
            onImportPresetClick = {},
            onDeletePreset = {},
            onDisplayModeSelected = {},
            onSaveDisplayPort = {},
            onDisplayAutoStartChanged = {},
            onAutoPurgeTrashChanged = {},
            onCleanUploadedCache = {},
            onResetDatabaseConfirmed = {},
            onDismissMessages = {},
        )
    }
}

@Preview(name = "Settings - Night OLED", showBackground = true)
@Composable
private fun SettingsPreviewNight() {
    CamFlowTheme(themeMode = AppThemeMode.NIGHT_DARKROOM) {
        SettingsScreenContent(
            uiState = sampleSettingsState(AppThemeMode.NIGHT_DARKROOM),
            onThemeSelected = {},
            onResizeProfileSelected = {},
            onWatermarkConfigChanged = { _, _, _, _, _ -> },
            onPickWatermarkLogo = {},
            onImportPresetClick = {},
            onDeletePreset = {},
            onDisplayModeSelected = {},
            onSaveDisplayPort = {},
            onDisplayAutoStartChanged = {},
            onAutoPurgeTrashChanged = {},
            onCleanUploadedCache = {},
            onResetDatabaseConfirmed = {},
            onDismissMessages = {},
        )
    }
}
