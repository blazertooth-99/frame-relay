package com.camflow.feature.preview

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import com.camflow.core.data.db.EventFolderEntity
import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.PresetEntity
import com.camflow.core.data.db.PresetType
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.edit.CropAspectRatio
import com.camflow.core.edit.EditRecipe
import com.camflow.core.edit.XmpToneParams
import com.camflow.core.hardware.formatBytesCompact
import com.camflow.core.theme.AppThemeMode
import com.camflow.core.theme.CamFlowMonoStyles
import com.camflow.core.theme.CamFlowTheme
import com.camflow.core.theme.CamFlowThemeTokens
import com.camflow.core.theme.CamFlowTypography
import com.camflow.ui.components.BadgeVariant
import com.camflow.ui.components.QrCodeSurface
import com.camflow.ui.components.StatusBadge
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun LivePreviewScreen(
    viewModel: LivePreviewViewModel,
    initialPhotoId: Long? = null,
    onInitialPhotoConsumed: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(initialPhotoId) {
        if (initialPhotoId != null) {
            viewModel.selectPhoto(initialPhotoId)
            onInitialPhotoConsumed()
        }
    }

    LivePreviewScreenContent(
        uiState = uiState,
        onSelectPhoto = viewModel::selectPhoto,
        onToggleAutoAdvance = viewModel::setAutoAdvance,
        onToggleStar = viewModel::toggleStar,
        onRejectPhoto = viewModel::rejectAndCancelQueue,
        onPushToTv = viewModel::pushToTv,
        onUploadNow = viewModel::uploadNow,
        onOpenEditor = viewModel::openEditor,
        onCloseEditor = viewModel::closeEditor,
        onApplyXmpPreset = viewModel::applyXmpPreset,
        onSelectCubeLut = viewModel::selectCubeLut,
        onUpdateLutIntensity = viewModel::updateLutIntensity,
        onUpdateTone = viewModel::updateTone,
        onSelectCropRatio = viewModel::selectCropRatio,
        onSaveDraftEdit = viewModel::saveDraftEdit,
        onCopyEdit = viewModel::copyEdit,
        onPasteEdit = viewModel::pasteEdit,
        onResetEdit = viewModel::resetEdit,
        onClearSnackbar = viewModel::clearSnackbar,
        renderEditedPreview = { path, recipe ->
            viewModel.renderEditedPreviewBitmap(sourcePath = path, recipe = recipe)
        },
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LivePreviewScreenContent(
    uiState: LivePreviewUiState,
    onSelectPhoto: (Long) -> Unit,
    onToggleAutoAdvance: (Boolean) -> Unit,
    onToggleStar: (Long) -> Unit,
    onRejectPhoto: (Long) -> Unit,
    onPushToTv: (Long) -> Unit,
    onUploadNow: (Long) -> Unit,
    onOpenEditor: () -> Unit,
    onCloseEditor: () -> Unit,
    onApplyXmpPreset: (PresetEntity) -> Unit,
    onSelectCubeLut: (Long?) -> Unit,
    onUpdateLutIntensity: (Float) -> Unit,
    onUpdateTone: ((XmpToneParams) -> XmpToneParams) -> Unit,
    onSelectCropRatio: (CropAspectRatio) -> Unit,
    onSaveDraftEdit: () -> Unit,
    onCopyEdit: () -> Unit,
    onPasteEdit: () -> Unit,
    onResetEdit: () -> Unit,
    onClearSnackbar: () -> Unit,
    renderEditedPreview: suspend (sourcePath: String, recipe: EditRecipe) -> Bitmap? = { _, _ -> null },
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(uiState.snackbarMessage) {
        val message = uiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onClearSnackbar()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = colors.bgCanvas,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 1. Monospace EXIF & Event Telemetry Strip
            ExifTelemetryStrip(
                activeEvent = uiState.activeEvent,
                photo = uiState.selectedPhoto,
                exifSummary = uiState.exifSummary,
            )

            // 2. Main Interactive Zoom Preview Canvas
            PreviewCanvasCard(
                photo = uiState.selectedPhoto,
                draftRecipe = uiState.draftRecipe,
                hasUnsavedEdit = uiState.hasUnsavedEdit,
                renderEditedPreview = renderEditedPreview,
            )

            // 3. Non-Blocking Unreviewed Filmstrip + Auto-Advance toggle
            UnreviewedFilmstripSection(
                photos = uiState.filmstripPhotos,
                selectedPhotoId = uiState.selectedPhoto?.id,
                unreviewedCount = uiState.unreviewedCount,
                autoAdvance = uiState.autoAdvance,
                onSelectPhoto = onSelectPhoto,
                onToggleAutoAdvance = onToggleAutoAdvance,
            )

            // 4. Quick Culling & Edit Action Bar (48dp+ touch targets)
            QuickCullingActionBar(
                photo = uiState.selectedPhoto,
                isOfflineMode = uiState.isOfflineMode,
                onToggleStar = onToggleStar,
                onRejectPhoto = onRejectPhoto,
                onPushToTv = onPushToTv,
                onUploadNow = onUploadNow,
                onOpenEditor = onOpenEditor,
            )

            // 5. QR Code / Offline / Preparing Panel
            PreviewQrSection(
                qrState = uiState.qrDisplayState,
                onOpenDriveUrl = { url ->
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        context.startActivity(intent)
                    }
                },
            )
        }

        if (uiState.isEditorOpen && uiState.selectedPhoto != null) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = onCloseEditor,
                sheetState = sheetState,
                containerColor = colors.bgSurface,
                contentColor = colors.textPrimary,
                shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
            ) {
                QuickEditorSheetContent(
                    photo = uiState.selectedPhoto,
                    presets = uiState.presets,
                    draftRecipe = uiState.draftRecipe,
                    hasUnsavedEdit = uiState.hasUnsavedEdit,
                    hasCopiedRecipe = uiState.hasCopiedRecipe,
                    onApplyXmpPreset = onApplyXmpPreset,
                    onSelectCubeLut = onSelectCubeLut,
                    onUpdateLutIntensity = onUpdateLutIntensity,
                    onUpdateTone = onUpdateTone,
                    onSelectCropRatio = onSelectCropRatio,
                    onCopyEdit = onCopyEdit,
                    onPasteEdit = onPasteEdit,
                    onResetEdit = onResetEdit,
                    onSaveDraftEdit = onSaveDraftEdit,
                    onCloseEditor = onCloseEditor,
                )
            }
        }
    }
}

@Composable
private fun ExifTelemetryStrip(
    activeEvent: EventFolderEntity?,
    photo: PhotoItemEntity?,
    exifSummary: String,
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
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = photo?.fileName ?: "Menunggu Foto Kamera",
                    style = CamFlowMonoStyles.TelemetryCounter,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (photo != null) {
                    StatusBadge(
                        label = photo.uploadStatus.toShortLabel(),
                        variant = photo.uploadStatus.toBadgeVariant(),
                    )
                } else {
                    StatusBadge(label = "STANDBY", variant = BadgeVariant.OFFLINE)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = exifSummary,
                    style = CamFlowMonoStyles.ExifReadout,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (photo != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (photo.localState == LocalStorageState.THUMB_ONLY) {
                            "THUMB"
                        } else {
                            formatBytesCompact(photo.fullFileSizeBytes)
                        },
                        style = CamFlowMonoStyles.ExifReadout,
                        color = colors.textPrimary,
                        maxLines = 1,
                    )
                }
            }

            Text(
                text = "Folder Event: ${activeEvent?.name ?: "Belum ada event aktif"}",
                style = CamFlowTypography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PreviewCanvasCard(
    photo: PhotoItemEntity?,
    draftRecipe: EditRecipe,
    hasUnsavedEdit: Boolean,
    renderEditedPreview: suspend (sourcePath: String, recipe: EditRecipe) -> Bitmap?,
) {
    val colors = CamFlowThemeTokens.colors
    val platformContext = LocalPlatformContext.current

    var scale by remember(photo?.id) { mutableFloatStateOf(1f) }
    var offset by remember(photo?.id) { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    val sourcePath = photo?.localFullPath?.takeIf { it.isNotBlank() }
        ?: photo?.thumbPath?.takeIf { it.isNotBlank() }
    val previewImageRequest = remember(platformContext, sourcePath) {
        sourcePath?.let { path ->
            ImageRequest.Builder(platformContext)
                .data(File(path))
                .size(
                    LivePreviewViewModel.PREVIEW_MAX_EDGE_PX,
                    LivePreviewViewModel.PREVIEW_MAX_EDGE_PX,
                )
                .build()
        }
    }

    var editedBitmap by remember(photo?.id) { mutableStateOf<ImageBitmap?>(null) }
    var isRenderingEdit by remember(photo?.id) { mutableStateOf(false) }

    LaunchedEffect(photo?.id, sourcePath, draftRecipe) {
        if (sourcePath == null || draftRecipe.isIdentity) {
            editedBitmap = null
            isRenderingEdit = false
            return@LaunchedEffect
        }
        isRenderingEdit = true
        try {
            val rendered = withContext(Dispatchers.Default) {
                renderEditedPreview(sourcePath, draftRecipe)?.asImageBitmap()
            }
            editedBitmap = rendered
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            editedBitmap = null
        } finally {
            isRenderingEdit = false
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(300.dp),
        shape = RoundedCornerShape(6.dp),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bgSurfaceSubtle)
                .clipToBounds()
                .onSizeChanged { containerSize = it }
                .pointerInput(photo?.id) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1.05f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                            }
                        },
                    )
                }
                .pointerInput(photo?.id) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount > 1) {
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
                                scale = nextScale
                                if (nextScale <= 1.01f) {
                                    offset = Offset.Zero
                                } else {
                                    val maxX = ((containerSize.width * (nextScale - 1f)) / 2f).coerceAtLeast(0f)
                                    val maxY = ((containerSize.height * (nextScale - 1f)) / 2f).coerceAtLeast(0f)
                                    offset = Offset(
                                        x = (offset.x + panChange.x).coerceIn(-maxX, maxX),
                                        y = (offset.y + panChange.y).coerceIn(-maxY, maxY),
                                    )
                                }
                                event.changes.forEach { change ->
                                    if (change.positionChanged()) {
                                        change.consume()
                                    }
                                }
                            } else if (pressedCount == 1 && scale > 1.01f) {
                                val panChange = event.calculatePan()
                                val maxX = ((containerSize.width * (scale - 1f)) / 2f).coerceAtLeast(0f)
                                val maxY = ((containerSize.height * (scale - 1f)) / 2f).coerceAtLeast(0f)
                                offset = Offset(
                                    x = (offset.x + panChange.x).coerceIn(-maxX, maxX),
                                    y = (offset.y + panChange.y).coerceIn(-maxY, maxY),
                                )
                                event.changes.forEach { change ->
                                    if (change.positionChanged()) {
                                        change.consume()
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val activeEdited = editedBitmap
            when {
                photo == null -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(16.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PhotoCamera,
                            contentDescription = "Kamera Standby",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = "Belum ada foto pada event aktif",
                            style = CamFlowTypography.titleSmall,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = "Hubungkan kamera via USB-C OTG dan ambil jepretan JPG untuk Live Preview.",
                            style = CamFlowTypography.bodySmall,
                            color = colors.textSecondary,
                        )
                    }
                }

                activeEdited != null && !draftRecipe.isIdentity -> {
                    Image(
                        bitmap = activeEdited,
                        contentDescription = photo.fileName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            },
                    )
                }

                previewImageRequest != null -> {
                    AsyncImage(
                        model = previewImageRequest,
                        contentDescription = photo.fileName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            },
                    )
                }

                else -> {
                    Text(
                        text = "Pratinjau lokal tidak tersedia",
                        style = CamFlowTypography.bodySmall,
                        color = colors.textSecondary,
                    )
                }
            }

            // Top-left edit / pin badges
            if (photo != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!draftRecipe.isIdentity || hasUnsavedEdit) {
                        OverlayMonoChip(
                            label = if (hasUnsavedEdit) "DRAFT EDIT" else "EDITED",
                            accent = colors.accentPrimary,
                        )
                    }
                    if (photo.localState == LocalStorageState.KEPT_PINNED) {
                        OverlayMonoChip(
                            label = "KEPT PIN",
                            accent = colors.statusInfo,
                        )
                    }
                    if (photo.localState == LocalStorageState.THUMB_ONLY) {
                        OverlayMonoChip(
                            label = "THUMB ONLY",
                            accent = colors.statusWarning,
                        )
                    }
                }
            }

            // Top-right zoom / rendering indicator
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isRenderingEdit) {
                    OverlayMonoChip(
                        label = "RENDER...",
                        accent = colors.statusInfo,
                    )
                }
                if (scale > 1.05f) {
                    OverlayMonoChip(
                        label = String.format(Locale.US, "%.1fx", scale),
                        accent = colors.textPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun OverlayMonoChip(
    label: String,
    accent: Color,
) {
    val colors = CamFlowThemeTokens.colors
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = colors.bgCanvas.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.75f)),
    ) {
        Text(
            text = label,
            style = CamFlowTypography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = accent,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun UnreviewedFilmstripSection(
    photos: List<PhotoItemEntity>,
    selectedPhotoId: Long?,
    unreviewedCount: Int,
    autoAdvance: Boolean,
    onSelectPhoto: (Long) -> Unit,
    onToggleAutoAdvance: (Boolean) -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    val platformContext = LocalPlatformContext.current

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Unreviewed Filmstrip",
                        style = CamFlowTypography.titleSmall,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "$unreviewedCount belum ditinjau · ${photos.size} total foto",
                        style = CamFlowMonoStyles.ExifReadout,
                        color = colors.textSecondary,
                    )
                }

                // 48dp Auto-Advance toggle pill
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (autoAdvance) colors.accentPrimary.copy(alpha = 0.16f) else colors.bgSurfaceSubtle,
                    border = BorderStroke(
                        1.dp,
                        if (autoAdvance) colors.accentPrimary else colors.borderDefault,
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clickable { onToggleAutoAdvance(!autoAdvance) },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (autoAdvance) colors.accentPrimary else colors.textSecondary),
                        )
                        Text(
                            text = if (autoAdvance) "Auto-Advance ON" else "Auto-Advance OFF",
                            style = CamFlowTypography.labelMedium,
                            color = if (autoAdvance) colors.accentPrimary else colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (photos.isEmpty()) {
                Text(
                    text = "Filmstrip kosong. Jepretan baru akan muncul secara non-blocking di sini.",
                    style = CamFlowTypography.bodySmall,
                    color = colors.textSecondary,
                )
            } else {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                ) {
                    items(
                        items = photos,
                        key = { photo -> photo.id },
                        contentType = { "filmstrip_item" },
                    ) { item ->
                        val isSelected = item.id == selectedPhotoId
                        val thumbSource = item.thumbPath?.takeIf { it.isNotBlank() }
                            ?: item.localFullPath?.takeIf { it.isNotBlank() }
                        val thumbRequest = remember(platformContext, thumbSource) {
                            thumbSource?.let { path ->
                                ImageRequest.Builder(platformContext)
                                    .data(File(path))
                                    .size(180, 180)
                                    .build()
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.bgSurfaceSubtle)
                                .border(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) colors.accentPrimary else colors.borderDefault,
                                    shape = RoundedCornerShape(4.dp),
                                )
                                .clickable { onSelectPhoto(item.id) },
                        ) {
                            if (thumbRequest != null) {
                                AsyncImage(
                                    model = thumbRequest,
                                    contentDescription = item.fileName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }

                            if (item.uploadStatus == UploadStatus.UNREVIEWED) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(4.dp)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(colors.accentPrimary),
                                )
                            }

                            if (item.isStarred) {
                                Icon(
                                    imageVector = Icons.Outlined.Star,
                                    contentDescription = "Starred",
                                    tint = colors.statusWarning,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(3.dp)
                                        .size(14.dp),
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .background(colors.bgCanvas.copy(alpha = 0.78f))
                                    .padding(horizontal = 3.dp, vertical = 1.dp),
                            ) {
                                Text(
                                    text = item.uploadStatus.toShortLabel(),
                                    style = CamFlowTypography.labelSmall,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickCullingActionBar(
    photo: PhotoItemEntity?,
    isOfflineMode: Boolean,
    onToggleStar: (Long) -> Unit,
    onRejectPhoto: (Long) -> Unit,
    onPushToTv: (Long) -> Unit,
    onUploadNow: (Long) -> Unit,
    onOpenEditor: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    val hasPhoto = photo != null

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CullingActionButton(
                    label = if (photo?.isStarred == true) "Starred" else "Star",
                    icon = if (photo?.isStarred == true) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                    tint = if (photo?.isStarred == true) colors.statusWarning else colors.textPrimary,
                    enabled = hasPhoto,
                    onClick = { photo?.let { onToggleStar(it.id) } },
                    modifier = Modifier.weight(1f),
                )
                CullingActionButton(
                    label = "Reject",
                    icon = Icons.Outlined.DeleteOutline,
                    tint = colors.statusError,
                    enabled = hasPhoto,
                    onClick = { photo?.let { onRejectPhoto(it.id) } },
                    modifier = Modifier.weight(1f),
                )
                CullingActionButton(
                    label = "Push TV",
                    icon = Icons.Outlined.Tv,
                    tint = colors.statusInfo,
                    enabled = hasPhoto,
                    onClick = { photo?.let { onPushToTv(it.id) } },
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val uploadEnabled = hasPhoto &&
                    !isOfflineMode &&
                    photo?.uploadStatus != UploadStatus.UPLOADED &&
                    photo?.localState != LocalStorageState.THUMB_ONLY
                Button(
                    onClick = { photo?.let { onUploadNow(it.id) } },
                    enabled = uploadEnabled,
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentPrimary,
                        contentColor = Color.White,
                        disabledContainerColor = colors.bgSurfaceSubtle,
                        disabledContentColor = colors.textSecondary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CloudUpload,
                        contentDescription = "Upload Now",
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (photo?.uploadStatus == UploadStatus.UPLOADED) "Uploaded" else "Upload Now",
                        style = CamFlowTypography.labelLarge,
                        maxLines = 1,
                    )
                }

                OutlinedButton(
                    onClick = onOpenEditor,
                    enabled = hasPhoto,
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(
                        1.dp,
                        if (hasPhoto) colors.accentPrimary else colors.borderDefault,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoFixHigh,
                        contentDescription = "Quick Edit",
                        tint = if (hasPhoto) colors.accentPrimary else colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Quick Edit",
                        style = CamFlowTypography.labelLarge,
                        color = if (hasPhoto) colors.accentPrimary else colors.textSecondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun CullingActionButton(
    label: String,
    icon: ImageVector,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, colors.borderDefault),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) tint else colors.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = CamFlowTypography.labelLarge,
            color = if (enabled) colors.textPrimary else colors.textSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun PreviewQrSection(
    qrState: PreviewQrState,
    onOpenDriveUrl: (String) -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    when (qrState) {
        PreviewQrState.HiddenOffline -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(6.dp),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderDefault),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WifiOff,
                        contentDescription = "Mode Offline",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Mode Offline Tether Aktif",
                            style = CamFlowTypography.titleSmall,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = "QR Google Drive disembunyikan otomatis. Capture USB & tampilan lokal tetap berjalan.",
                            style = CamFlowTypography.bodySmall,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        }

        PreviewQrState.Preparing -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(6.dp),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.statusInfo.copy(alpha = 0.6f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = colors.statusInfo,
                        strokeWidth = 2.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Menyiapkan QR / Mengunggah...",
                            style = CamFlowTypography.titleSmall,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = "QR Code Google Drive muncul otomatis segera setelah upload selesai.",
                            style = CamFlowTypography.bodySmall,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        }

        is PreviewQrState.Ready -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QrCodeSurface(
                    content = qrState.url,
                    caption = "Unduh ${qrState.fileName}",
                    qrDisplaySize = 200.dp,
                )
                OutlinedButton(
                    onClick = { onOpenDriveUrl(qrState.url) },
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(1.dp, colors.borderDefault),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.OpenInNew,
                        contentDescription = "Buka di Google Drive",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Buka di Google Drive",
                        style = CamFlowTypography.labelLarge,
                        color = colors.textPrimary,
                    )
                }
            }
        }

        PreviewQrState.None -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(6.dp),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderDefault),
            ) {
                Text(
                    text = "QR Google Drive tersedia setelah foto diunggah via Upload Now atau mode Auto.",
                    style = CamFlowTypography.bodySmall,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

@Composable
private fun QuickEditorSheetContent(
    photo: PhotoItemEntity,
    presets: List<PresetEntity>,
    draftRecipe: EditRecipe,
    hasUnsavedEdit: Boolean,
    hasCopiedRecipe: Boolean,
    onApplyXmpPreset: (PresetEntity) -> Unit,
    onSelectCubeLut: (Long?) -> Unit,
    onUpdateLutIntensity: (Float) -> Unit,
    onUpdateTone: ((XmpToneParams) -> XmpToneParams) -> Unit,
    onSelectCropRatio: (CropAspectRatio) -> Unit,
    onCopyEdit: () -> Unit,
    onPasteEdit: () -> Unit,
    onResetEdit: () -> Unit,
    onSaveDraftEdit: () -> Unit,
    onCloseEditor: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    val xmpPresets = remember(presets) { presets.filter { it.type == PresetType.XMP_BASIC } }
    val lutPresets = remember(presets) { presets.filter { it.type == PresetType.CUBE_LUT } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Sheet Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Quick Edit (Non-Destructive)",
                    style = CamFlowTypography.titleMedium,
                    color = colors.textPrimary,
                )
                Text(
                    text = "${photo.fileName} · File JPG asli tidak diubah",
                    style = CamFlowMonoStyles.ExifReadout,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onCloseEditor,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Tutup Quick Edit",
                    tint = colors.textPrimary,
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)

        // XMP Presets
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Preset .XMP (Tone Dasar)",
                style = CamFlowTypography.titleSmall,
                color = colors.textPrimary,
            )
            if (xmpPresets.isEmpty()) {
                Text(
                    text = "Belum ada preset .xmp. Impor melalui tab Settings.",
                    style = CamFlowTypography.bodySmall,
                    color = colors.textSecondary,
                )
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(
                        items = xmpPresets,
                        key = { preset -> "xmp_${preset.id}" },
                        contentType = { "editor_chip" },
                    ) { preset ->
                        val selected = draftRecipe.xmpPresetId == preset.id
                        SelectableEditorChip(
                            label = preset.name,
                            selected = selected,
                            onClick = { onApplyXmpPreset(preset) },
                        )
                    }
                }
            }
        }

        // 3D LUT (.cube) Presets + Intensity Slider
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "3D LUT (.cube)",
                style = CamFlowTypography.titleSmall,
                color = colors.textPrimary,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "lut_none", contentType = "editor_chip") {
                    SelectableEditorChip(
                        label = "Tanpa LUT",
                        selected = draftRecipe.lutPresetId == null,
                        onClick = { onSelectCubeLut(null) },
                    )
                }
                items(
                    items = lutPresets,
                    key = { preset -> "lut_${preset.id}" },
                    contentType = { "editor_chip" },
                ) { preset ->
                    SelectableEditorChip(
                        label = preset.name,
                        selected = draftRecipe.lutPresetId == preset.id,
                        onClick = { onSelectCubeLut(preset.id) },
                    )
                }
            }

            if (draftRecipe.lutPresetId != null) {
                ToneAdjustmentSlider(
                    label = "Intensitas LUT",
                    value = draftRecipe.lutIntensity,
                    valueRange = 0f..1f,
                    valueFormatter = { v -> "${(v * 100f).roundToInt()}%" },
                    onValueCommitted = onUpdateLutIntensity,
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)

        // Tone Sliders (local drag state, commit onValueChangeFinished)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Penyesuaian Tone",
                style = CamFlowTypography.titleSmall,
                color = colors.textPrimary,
            )
            val tone = draftRecipe.tone
            ToneAdjustmentSlider(
                label = "Exposure",
                value = tone.exposure,
                valueRange = XmpToneParams.MIN_EXPOSURE..XmpToneParams.MAX_EXPOSURE,
                valueFormatter = { v -> String.format(Locale.US, "%+.2f EV", v) },
                onValueCommitted = { v -> onUpdateTone { it.copy(exposure = v) } },
            )
            ToneAdjustmentSlider(
                label = "Contrast",
                value = tone.contrast,
                valueRange = XmpToneParams.MIN_SLIDER..XmpToneParams.MAX_SLIDER,
                valueFormatter = ::formatSignedInt,
                onValueCommitted = { v -> onUpdateTone { it.copy(contrast = v) } },
            )
            ToneAdjustmentSlider(
                label = "Highlights",
                value = tone.highlights,
                valueRange = XmpToneParams.MIN_SLIDER..XmpToneParams.MAX_SLIDER,
                valueFormatter = ::formatSignedInt,
                onValueCommitted = { v -> onUpdateTone { it.copy(highlights = v) } },
            )
            ToneAdjustmentSlider(
                label = "Shadows",
                value = tone.shadows,
                valueRange = XmpToneParams.MIN_SLIDER..XmpToneParams.MAX_SLIDER,
                valueFormatter = ::formatSignedInt,
                onValueCommitted = { v -> onUpdateTone { it.copy(shadows = v) } },
            )
            ToneAdjustmentSlider(
                label = "Whites",
                value = tone.whites,
                valueRange = XmpToneParams.MIN_SLIDER..XmpToneParams.MAX_SLIDER,
                valueFormatter = ::formatSignedInt,
                onValueCommitted = { v -> onUpdateTone { it.copy(whites = v) } },
            )
            ToneAdjustmentSlider(
                label = "Blacks",
                value = tone.blacks,
                valueRange = XmpToneParams.MIN_SLIDER..XmpToneParams.MAX_SLIDER,
                valueFormatter = ::formatSignedInt,
                onValueCommitted = { v -> onUpdateTone { it.copy(blacks = v) } },
            )
            ToneAdjustmentSlider(
                label = "Temperature",
                value = tone.temperature,
                valueRange = XmpToneParams.MIN_SLIDER..XmpToneParams.MAX_SLIDER,
                valueFormatter = ::formatSignedInt,
                onValueCommitted = { v -> onUpdateTone { it.copy(temperature = v) } },
            )
            ToneAdjustmentSlider(
                label = "Tint",
                value = tone.tint,
                valueRange = XmpToneParams.MIN_SLIDER..XmpToneParams.MAX_SLIDER,
                valueFormatter = ::formatSignedInt,
                onValueCommitted = { v -> onUpdateTone { it.copy(tint = v) } },
            )
            ToneAdjustmentSlider(
                label = "Vibrance",
                value = tone.vibrance,
                valueRange = XmpToneParams.MIN_SLIDER..XmpToneParams.MAX_SLIDER,
                valueFormatter = ::formatSignedInt,
                onValueCommitted = { v -> onUpdateTone { it.copy(vibrance = v) } },
            )
            ToneAdjustmentSlider(
                label = "Saturation",
                value = tone.saturation,
                valueRange = XmpToneParams.MIN_SLIDER..XmpToneParams.MAX_SLIDER,
                valueFormatter = ::formatSignedInt,
                onValueCommitted = { v -> onUpdateTone { it.copy(saturation = v) } },
            )
        }

        HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)

        // Crop / Aspect Ratio Selector
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Rasio Crop",
                style = CamFlowTypography.titleSmall,
                color = colors.textPrimary,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(
                    items = CropAspectRatio.entries,
                    key = { ratio -> "crop_${ratio.name}" },
                    contentType = { "editor_chip" },
                ) { ratio ->
                    SelectableEditorChip(
                        label = ratio.toDisplayLabel(),
                        selected = draftRecipe.cropRatio == ratio,
                        onClick = { onSelectCropRatio(ratio) },
                    )
                }
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)

        // Copy / Paste / Reset Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onCopyEdit,
                shape = RoundedCornerShape(4.dp),
                border = BorderStroke(1.dp, colors.borderDefault),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = "Copy Edit",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Copy Edit",
                    style = CamFlowTypography.labelLarge,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
            }

            OutlinedButton(
                onClick = onPasteEdit,
                enabled = hasCopiedRecipe,
                shape = RoundedCornerShape(4.dp),
                border = BorderStroke(
                    1.dp,
                    if (hasCopiedRecipe) colors.accentPrimary else colors.borderDefault,
                ),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentPaste,
                    contentDescription = "Paste Edit",
                    tint = if (hasCopiedRecipe) colors.accentPrimary else colors.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Paste Edit",
                    style = CamFlowTypography.labelLarge,
                    color = if (hasCopiedRecipe) colors.accentPrimary else colors.textSecondary,
                    maxLines = 1,
                )
            }

            OutlinedButton(
                onClick = onResetEdit,
                shape = RoundedCornerShape(4.dp),
                border = BorderStroke(1.dp, colors.statusError.copy(alpha = 0.65f)),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.RestartAlt,
                    contentDescription = "Reset Edit",
                    tint = colors.statusError,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Reset",
                    style = CamFlowTypography.labelLarge,
                    color = colors.statusError,
                    maxLines = 1,
                )
            }
        }

        // Primary Save CTA
        Button(
            onClick = onSaveDraftEdit,
            shape = RoundedCornerShape(4.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPrimary,
                contentColor = Color.White,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Save,
                contentDescription = "Simpan Edit",
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (hasUnsavedEdit) "Simpan Edit (Perubahan Belum Disimpan)" else "Simpan Edit",
                style = CamFlowTypography.labelLarge,
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun SelectableEditorChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = if (selected) colors.accentPrimary.copy(alpha = 0.16f) else colors.bgSurfaceSubtle,
        border = BorderStroke(1.dp, if (selected) colors.accentPrimary else colors.borderDefault),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                text = label,
                style = CamFlowTypography.labelLarge,
                color = if (selected) colors.accentPrimary else colors.textPrimary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ToneAdjustmentSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueFormatter: (Float) -> String,
    onValueCommitted: (Float) -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    var localValue by remember(value) { mutableFloatStateOf(value) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = CamFlowTypography.bodySmall,
                color = colors.textPrimary,
            )
            Text(
                text = valueFormatter(localValue),
                style = CamFlowMonoStyles.ExifReadout,
                color = colors.accentPrimary,
            )
        }
        Slider(
            value = localValue,
            onValueChange = { localValue = it },
            valueRange = valueRange,
            onValueChangeFinished = { onValueCommitted(localValue) },
            colors = SliderDefaults.colors(
                thumbColor = colors.accentPrimary,
                activeTrackColor = colors.accentPrimary,
                inactiveTrackColor = colors.bgSurfaceSubtle,
            ),
        )
    }
}

private fun formatSignedInt(value: Float): String {
    val rounded = value.roundToInt()
    return if (rounded > 0) "+$rounded" else rounded.toString()
}

private fun CropAspectRatio.toDisplayLabel(): String = when (this) {
    CropAspectRatio.ORIGINAL -> "Original"
    CropAspectRatio.RATIO_4_5 -> "4:5"
    CropAspectRatio.RATIO_9_16 -> "9:16"
    CropAspectRatio.RATIO_1_1 -> "1:1"
    CropAspectRatio.RATIO_16_9 -> "16:9"
}

private fun UploadStatus.toShortLabel(): String = when (this) {
    UploadStatus.UNREVIEWED -> "UNREVIEWED"
    UploadStatus.PENDING -> "PENDING"
    UploadStatus.UPLOADING -> "UPLOADING"
    UploadStatus.UPLOADED -> "UPLOADED"
    UploadStatus.FAILED -> "FAILED"
    UploadStatus.REJECTED -> "REJECTED"
}

private fun UploadStatus.toBadgeVariant(): BadgeVariant = when (this) {
    UploadStatus.UPLOADED -> BadgeVariant.UPLOADED
    UploadStatus.UPLOADING -> BadgeVariant.UPLOADING
    UploadStatus.PENDING, UploadStatus.UNREVIEWED -> BadgeVariant.PENDING
    UploadStatus.FAILED, UploadStatus.REJECTED -> BadgeVariant.FAILED
}

private fun sampleLivePreviewUiState(): LivePreviewUiState {
    val photo1 = PhotoItemEntity(
        id = 101L,
        eventId = 1L,
        fileName = "DSC04821.JPG",
        captureDateKey = "2026-12-17",
        fullFileSizeBytes = 4_613_734L,
        exifJson = """{"shutterSpeed":"1/500s","aperture":"f/2.8","iso":"400","focalLength":"85mm"}""",
        uploadStatus = UploadStatus.UPLOADED,
        localState = LocalStorageState.LOCAL_FULL,
        isStarred = true,
        driveFileUrl = "https://drive.google.com/file/d/demo101/view",
        createdAtMillis = 1_766_000_200_000L,
    )
    val photo2 = PhotoItemEntity(
        id = 100L,
        eventId = 1L,
        fileName = "DSC04820.JPG",
        captureDateKey = "2026-12-17",
        fullFileSizeBytes = 4_194_304L,
        uploadStatus = UploadStatus.UNREVIEWED,
        localState = LocalStorageState.LOCAL_FULL,
        createdAtMillis = 1_766_000_100_000L,
    )
    return LivePreviewUiState(
        activeEvent = EventFolderEntity(id = 1L, name = "Gala_Dinner_2026"),
        selectedPhoto = photo1,
        filmstripPhotos = listOf(photo1, photo2),
        unreviewedCount = 1,
        autoAdvance = true,
        isOfflineMode = false,
        presets = listOf(
            PresetEntity(id = 1L, name = "Warm Skin", type = PresetType.XMP_BASIC, filePath = "/tmp/warm.xmp"),
            PresetEntity(id = 2L, name = "Kodak 2383", type = PresetType.CUBE_LUT, filePath = "/tmp/k2383.cube"),
        ),
        exifSummary = parseExifSummary(photo1.exifJson),
        qrDisplayState = PreviewQrState.Ready(
            url = "https://drive.google.com/file/d/demo101/view",
            fileName = photo1.fileName,
        ),
    )
}

@Preview(name = "LivePreview Indoor", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun LivePreviewIndoorPreview() {
    CamFlowTheme(themeMode = AppThemeMode.INDOOR_STUDIO) {
        LivePreviewScreenContent(
            uiState = sampleLivePreviewUiState(),
            onSelectPhoto = {},
            onToggleAutoAdvance = {},
            onToggleStar = {},
            onRejectPhoto = {},
            onPushToTv = {},
            onUploadNow = {},
            onOpenEditor = {},
            onCloseEditor = {},
            onApplyXmpPreset = {},
            onSelectCubeLut = {},
            onUpdateLutIntensity = {},
            onUpdateTone = {},
            onSelectCropRatio = {},
            onSaveDraftEdit = {},
            onCopyEdit = {},
            onPasteEdit = {},
            onResetEdit = {},
            onClearSnackbar = {},
        )
    }
}

@Preview(name = "LivePreview Outdoor", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun LivePreviewOutdoorPreview() {
    CamFlowTheme(themeMode = AppThemeMode.OUTDOOR_DAYLIGHT) {
        LivePreviewScreenContent(
            uiState = sampleLivePreviewUiState(),
            onSelectPhoto = {},
            onToggleAutoAdvance = {},
            onToggleStar = {},
            onRejectPhoto = {},
            onPushToTv = {},
            onUploadNow = {},
            onOpenEditor = {},
            onCloseEditor = {},
            onApplyXmpPreset = {},
            onSelectCubeLut = {},
            onUpdateLutIntensity = {},
            onUpdateTone = {},
            onSelectCropRatio = {},
            onSaveDraftEdit = {},
            onCopyEdit = {},
            onPasteEdit = {},
            onResetEdit = {},
            onClearSnackbar = {},
        )
    }
}

@Preview(name = "LivePreview Night OLED", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun LivePreviewNightPreview() {
    CamFlowTheme(themeMode = AppThemeMode.NIGHT_DARKROOM) {
        LivePreviewScreenContent(
            uiState = sampleLivePreviewUiState().copy(
                qrDisplayState = PreviewQrState.Preparing,
            ),
            onSelectPhoto = {},
            onToggleAutoAdvance = {},
            onToggleStar = {},
            onRejectPhoto = {},
            onPushToTv = {},
            onUploadNow = {},
            onOpenEditor = {},
            onCloseEditor = {},
            onApplyXmpPreset = {},
            onSelectCubeLut = {},
            onUpdateLutIntensity = {},
            onUpdateTone = {},
            onSelectCropRatio = {},
            onSaveDraftEdit = {},
            onCopyEdit = {},
            onPasteEdit = {},
            onResetEdit = {},
            onClearSnackbar = {},
        )
    }
}
