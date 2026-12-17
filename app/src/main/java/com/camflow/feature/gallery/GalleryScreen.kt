package com.camflow.feature.gallery

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import com.camflow.core.data.db.EventFolderEntity
import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.StorageBreakdown
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.hardware.DeviceTelemetry
import com.camflow.core.hardware.formatBytesCompact
import com.camflow.core.theme.AppThemeMode
import com.camflow.core.theme.CamFlowMonoStyles
import com.camflow.core.theme.CamFlowTheme
import com.camflow.core.theme.CamFlowThemeTokens
import com.camflow.core.theme.CamFlowTypography
import com.camflow.ui.components.BadgeVariant
import com.camflow.ui.components.StatusBadge
import com.camflow.ui.components.StorageBreakdownBar
import java.io.File

private enum class GalleryConfirmAction {
    DELETE_LOCAL_KEEP_THUMB,
    MOVE_TO_TRASH,
    EMPTY_TRASH,
}

@Composable
fun GalleryScreen(
    viewModel: GalleryViewModel,
    onOpenPhotoPreview: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    GalleryScreenContent(
        uiState = uiState,
        nowMillisProvider = viewModel::currentNowMillis,
        onSelectEvent = viewModel::selectEvent,
        onToggleLockActiveEvent = viewModel::toggleLockActiveEvent,
        onFilterSelected = viewModel::setFilter,
        onSortSelected = viewModel::setSort,
        onSearchQueryChanged = viewModel::setSearchQuery,
        onRetryAllFailed = viewModel::retryAllFailed,
        onPhotoClick = { photoId ->
            if (uiState.isSelectionMode) {
                viewModel.togglePhotoSelection(photoId)
            } else {
                onOpenPhotoPreview(photoId)
            }
        },
        onPhotoLongClick = viewModel::enterSelectionMode,
        onToggleSelectDate = viewModel::toggleSelectDate,
        onSmartSelectAllInDate = viewModel::selectSmartAllInAnchorDate,
        onSmartSelectUploadedOnly = viewModel::selectSmartUploadedOnly,
        onSmartSelectUnpinnedOnly = viewModel::selectSmartUnpinnedOnly,
        onClearSelection = viewModel::clearSelection,
        onTogglePinSelected = viewModel::togglePinSelected,
        onPasteEditToSelected = viewModel::pasteEditToSelected,
        onDeleteLocalSelected = viewModel::deleteLocalSelected,
        onMoveSelectedToTrash = viewModel::moveSelectedToTrash,
        onRetrySelectedFailed = viewModel::retrySelectedFailed,
        onOpenTrashSheet = viewModel::openTrashSheet,
        onCloseTrashSheet = viewModel::closeTrashSheet,
        onRestoreTrashItem = viewModel::restoreTrashItem,
        onRestoreAllTrash = viewModel::restoreAllTrash,
        onEmptyTrashNow = viewModel::emptyTrashNow,
        onClearSnackbar = viewModel::clearSnackbar,
        modifier = modifier,
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreenContent(
    uiState: GalleryUiState,
    nowMillisProvider: () -> Long,
    onSelectEvent: (Long) -> Unit,
    onToggleLockActiveEvent: () -> Unit,
    onFilterSelected: (GalleryFilter) -> Unit,
    onSortSelected: (GallerySort) -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onRetryAllFailed: () -> Unit,
    onPhotoClick: (Long) -> Unit,
    onPhotoLongClick: (Long) -> Unit,
    onToggleSelectDate: (String) -> Unit,
    onSmartSelectAllInDate: () -> Unit,
    onSmartSelectUploadedOnly: () -> Unit,
    onSmartSelectUnpinnedOnly: () -> Unit,
    onClearSelection: () -> Unit,
    onTogglePinSelected: () -> Unit,
    onPasteEditToSelected: () -> Unit,
    onDeleteLocalSelected: () -> Unit,
    onMoveSelectedToTrash: () -> Unit,
    onRetrySelectedFailed: () -> Unit,
    onOpenTrashSheet: () -> Unit,
    onCloseTrashSheet: () -> Unit,
    onRestoreTrashItem: (Long) -> Unit,
    onRestoreAllTrash: () -> Unit,
    onEmptyTrashNow: () -> Unit,
    onClearSnackbar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingConfirm by remember { mutableStateOf<GalleryConfirmAction?>(null) }

    LaunchedEffect(uiState.snackbarMessage) {
        val message = uiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onClearSnackbar()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = colors.bgCanvas,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            if (uiState.isSelectionMode) {
                MultiSelectDockBar(
                    selectedCount = uiState.selectedPhotoIds.size,
                    selectedTotalBytes = uiState.selectedTotalBytes,
                    anchorDateKey = uiState.anchorDateKey,
                    hasCopiedRecipe = uiState.hasCopiedRecipe,
                    isBusy = uiState.isBusy,
                    onSmartSelectAllInDate = onSmartSelectAllInDate,
                    onSmartSelectUploadedOnly = onSmartSelectUploadedOnly,
                    onSmartSelectUnpinnedOnly = onSmartSelectUnpinnedOnly,
                    onClearSelection = onClearSelection,
                    onTogglePin = onTogglePinSelected,
                    onPasteEdit = onPasteEditToSelected,
                    onRequestDeleteLocal = { pendingConfirm = GalleryConfirmAction.DELETE_LOCAL_KEEP_THUMB },
                    onRequestMoveToTrash = { pendingConfirm = GalleryConfirmAction.MOVE_TO_TRASH },
                    onRetryFailed = onRetrySelectedFailed,
                )
            }
        },
    ) { innerPadding ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // 1. Event Switcher & Lock Event Bar
            item(
                key = "event_switcher",
                span = { GridItemSpan(maxLineSpan) },
                contentType = "header",
            ) {
                EventSwitcherCard(
                    events = uiState.events,
                    activeEvent = uiState.activeEvent,
                    isLocked = uiState.isActiveEventLocked,
                    onSelectEvent = onSelectEvent,
                    onToggleLock = onToggleLockActiveEvent,
                )
            }

            // 2. 4-Segment Storage Breakdown Card + Trash Drawer Trigger
            item(
                key = "storage_monitor",
                span = { GridItemSpan(maxLineSpan) },
                contentType = "header",
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StorageBreakdownBar(
                        breakdown = uiState.storageBreakdown,
                        deviceUsedBytes = uiState.telemetry.storageUsedBytes,
                        deviceTotalBytes = uiState.telemetry.storageTotalBytes,
                    )
                    OutlinedButton(
                        onClick = onOpenTrashSheet,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(
                            1.dp,
                            if (uiState.trashItems.isNotEmpty()) colors.statusError.copy(alpha = 0.7f) else colors.borderDefault,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Buka Sampah Lokal",
                            tint = if (uiState.trashItems.isNotEmpty()) colors.statusError else colors.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Sampah (${uiState.trashItems.size} Foto · ${formatBytesCompact(uiState.trashTotalBytes)})",
                            style = CamFlowMonoStyles.StorageMetric,
                            color = colors.textPrimary,
                        )
                    }
                }
            }

            // 3. Search, Filter Chips, Sort Bar & Retry Failed Banner
            item(
                key = "filter_controls",
                span = { GridItemSpan(maxLineSpan) },
                contentType = "header",
            ) {
                GalleryFilterControlsCard(
                    searchQuery = uiState.searchQuery,
                    selectedFilter = uiState.filter,
                    selectedSort = uiState.sort,
                    failedCount = uiState.failedCount,
                    onSearchQueryChanged = onSearchQueryChanged,
                    onFilterSelected = onFilterSelected,
                    onSortSelected = onSortSelected,
                    onRetryAllFailed = onRetryAllFailed,
                )
            }

            // 4. Empty state OR Date-Grouped Photo Grid
            if (uiState.dateGroups.isEmpty()) {
                item(
                    key = "empty_gallery",
                    span = { GridItemSpan(maxLineSpan) },
                    contentType = "header",
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        shape = RoundedCornerShape(6.dp),
                        color = colors.bgSurface,
                        border = BorderStroke(1.dp, colors.borderDefault),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PhotoLibrary,
                                contentDescription = "Galeri Kosong",
                                tint = colors.textSecondary,
                                modifier = Modifier.size(32.dp),
                            )
                            Text(
                                text = "Tidak ada foto yang cocok",
                                style = CamFlowTypography.titleSmall,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = "Ubah filter pencarian atau hubungkan kamera USB-C OTG untuk mulai menangkap foto JPG.",
                                style = CamFlowTypography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            } else {
                uiState.dateGroups.forEach { group ->
                    item(
                        key = "hdr_${group.dateKey}",
                        span = { GridItemSpan(maxLineSpan) },
                        contentType = "date_header",
                    ) {
                        DateGroupHeaderRow(
                            group = group,
                            onToggleSelectDate = { onToggleSelectDate(group.dateKey) },
                        )
                    }

                    items(
                        items = group.photos,
                        key = { photo -> "photo_${photo.id}" },
                        contentType = { "photo_cell" },
                    ) { photo ->
                        GalleryPhotoGridCell(
                            photo = photo,
                            isSelected = photo.id in uiState.selectedPhotoIds,
                            isSelectionMode = uiState.isSelectionMode,
                            onClick = { onPhotoClick(photo.id) },
                            onLongClick = { onPhotoLongClick(photo.id) },
                        )
                    }
                }
            }
        }

        // Trash Drawer ModalBottomSheet
        if (uiState.isTrashSheetOpen) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val trashNowMillis = remember(uiState.isTrashSheetOpen) { nowMillisProvider() }
            ModalBottomSheet(
                onDismissRequest = onCloseTrashSheet,
                sheetState = sheetState,
                containerColor = colors.bgSurface,
                contentColor = colors.textPrimary,
                shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
            ) {
                TrashDrawerSheetContent(
                    trashItems = uiState.trashItems,
                    trashTotalBytes = uiState.trashTotalBytes,
                    nowMillis = trashNowMillis,
                    isBusy = uiState.isBusy,
                    onRestoreItem = onRestoreTrashItem,
                    onRestoreAll = onRestoreAllTrash,
                    onRequestEmptyTrash = { pendingConfirm = GalleryConfirmAction.EMPTY_TRASH },
                    onClose = onCloseTrashSheet,
                )
            }
        }

        // Drive-Safe Confirmation Dialogs
        val activeConfirm = pendingConfirm
        if (activeConfirm != null) {
            GalleryConfirmationDialog(
                action = activeConfirm,
                selectedCount = uiState.selectedPhotoIds.size,
                selectedBytes = uiState.selectedTotalBytes,
                trashCount = uiState.trashItems.size,
                trashBytes = uiState.trashTotalBytes,
                onDismiss = { pendingConfirm = null },
                onConfirm = {
                    pendingConfirm = null
                    when (activeConfirm) {
                        GalleryConfirmAction.DELETE_LOCAL_KEEP_THUMB -> onDeleteLocalSelected()
                        GalleryConfirmAction.MOVE_TO_TRASH -> onMoveSelectedToTrash()
                        GalleryConfirmAction.EMPTY_TRASH -> onEmptyTrashNow()
                    }
                },
            )
        }
    }
}

@Composable
private fun EventSwitcherCard(
    events: List<EventFolderEntity>,
    activeEvent: EventFolderEntity?,
    isLocked: Boolean,
    onSelectEvent: (Long) -> Unit,
    onToggleLock: () -> Unit,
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
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = "Folder Event",
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activeEvent?.name ?: "Belum ada event",
                            style = CamFlowTypography.titleSmall,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isLocked) {
                            Spacer(modifier = Modifier.height(2.dp))
                            StatusBadge(
                                label = "LOCKED",
                                variant = BadgeVariant.UPLOADING,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                OutlinedButton(
                    onClick = onToggleLock,
                    enabled = activeEvent != null,
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isLocked) colors.statusInfo else colors.borderDefault,
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = if (isLocked) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                        contentDescription = if (isLocked) "Buka Kunci Event" else "Kunci Event",
                        tint = if (isLocked) colors.statusInfo else colors.textPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isLocked) "Locked" else "Lock Event",
                        style = CamFlowTypography.labelLarge,
                        color = if (isLocked) colors.statusInfo else colors.textPrimary,
                        maxLines = 1,
                    )
                }
            }

            if (events.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(
                        items = events,
                        key = { event -> "ev_${event.id}" },
                        contentType = { "chip" },
                    ) { event ->
                        val selected = event.id == activeEvent?.id
                        GallerySelectableChip(
                            label = if (event.isLocked) "${event.name} [LOCK]" else event.name,
                            selected = selected,
                            onClick = { onSelectEvent(event.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GalleryFilterControlsCard(
    searchQuery: String,
    selectedFilter: GalleryFilter,
    selectedSort: GallerySort,
    failedCount: Int,
    onSearchQueryChanged: (String) -> Unit,
    onFilterSelected: (GalleryFilter) -> Unit,
    onSortSelected: (GallerySort) -> Unit,
    onRetryAllFailed: () -> Unit,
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
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChanged,
                singleLine = true,
                placeholder = {
                    Text(
                        text = "Cari nama file (DSC...) atau tanggal (2026-12-17)",
                        style = CamFlowTypography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = "Cari Foto",
                        tint = colors.textSecondary,
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { onSearchQueryChanged("") },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Bersihkan Pencarian",
                                tint = colors.textSecondary,
                            )
                        }
                    }
                },
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            // 5 Filter Chips
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(
                    items = GalleryFilter.entries,
                    key = { filter -> "flt_${filter.name}" },
                    contentType = { "chip" },
                ) { filter ->
                    GallerySelectableChip(
                        label = filter.toLabel(),
                        selected = filter == selectedFilter,
                        onClick = { onFilterSelected(filter) },
                    )
                }
            }

            // 5 Sort Options
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Urut:",
                    style = CamFlowTypography.labelSmall,
                    color = colors.textSecondary,
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(
                        items = GallerySort.entries,
                        key = { sort -> "srt_${sort.name}" },
                        contentType = { "chip" },
                    ) { sort ->
                        GallerySelectableChip(
                            label = sort.toLabel(),
                            selected = sort == selectedSort,
                            onClick = { onSortSelected(sort) },
                        )
                    }
                }
            }

            // Conditional Retry All Failed Banner
            if (failedCount > 0) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(4.dp),
                    color = colors.statusError.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, colors.statusError.copy(alpha = 0.65f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "$failedCount foto gagal diunggah",
                            style = CamFlowTypography.labelLarge,
                            color = colors.statusError,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = onRetryAllFailed,
                            shape = RoundedCornerShape(4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.statusError,
                                contentColor = errorButtonContentColor(),
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = "Retry All Failed",
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Retry All ($failedCount)",
                                style = CamFlowTypography.labelLarge,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DateGroupHeaderRow(
    group: GalleryDateGroup,
    onToggleSelectDate: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp),
        shape = RoundedCornerShape(4.dp),
        color = colors.bgSurfaceSubtle,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.formattedDate,
                    style = CamFlowTypography.titleSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${group.photoCount} Foto · ${formatBytesCompact(group.totalBytes)}",
                    style = CamFlowMonoStyles.ExifReadout,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
            }
            TextButton(
                onClick = onToggleSelectDate,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = if (group.isAllSelected) "Batal Tanggal" else "Pilih Tanggal",
                    style = CamFlowTypography.labelLarge,
                    color = colors.accentPrimary,
                    maxLines = 1,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryPhotoGridCell(
    photo: PhotoItemEntity,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    val platformContext = LocalPlatformContext.current
    val thumbSource = photo.thumbPath?.takeIf { it.isNotBlank() }
        ?: photo.localFullPath?.takeIf { it.isNotBlank() }
    val thumbRequest = remember(platformContext, thumbSource) {
        thumbSource?.let { path ->
            ImageRequest.Builder(platformContext)
                .data(File(path))
                .size(360, 360)
                .build()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(4.dp))
            .background(colors.bgSurfaceSubtle)
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) colors.accentPrimary else colors.borderDefault,
                shape = RoundedCornerShape(4.dp),
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        if (thumbRequest != null) {
            AsyncImage(
                model = thumbRequest,
                contentDescription = photo.fileName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = photo.fileName.takeLast(8),
                    style = CamFlowTypography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
            }
        }

        // Top-left: selection checkbox OR Pin / THUMB badge
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isSelectionMode) {
                Box(
                    modifier = Modifier
                        .background(colors.bgCanvas.copy(alpha = 0.82f), RoundedCornerShape(3.dp))
                        .padding(2.dp),
                ) {
                    Icon(
                        imageVector = if (isSelected) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                        contentDescription = if (isSelected) "Terpilih" else "Tidak Terpilih",
                        tint = if (isSelected) colors.accentPrimary else colors.textPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (photo.localState == LocalStorageState.KEPT_PINNED) {
                Box(
                    modifier = Modifier
                        .background(colors.bgCanvas.copy(alpha = 0.85f), RoundedCornerShape(3.dp))
                        .padding(2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PushPin,
                        contentDescription = "Kept Pinned",
                        tint = colors.statusInfo,
                        modifier = Modifier.size(14.dp),
                    )
                }
            } else if (photo.localState == LocalStorageState.THUMB_ONLY) {
                Box(
                    modifier = Modifier
                        .background(colors.bgCanvas.copy(alpha = 0.85f), RoundedCornerShape(3.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = "THUMB",
                        style = CamFlowTypography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.statusWarning,
                        maxLines = 1,
                    )
                }
            }
        }

        // Top-right: Star / Edited indicator
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (!photo.editRecipeJson.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .background(colors.bgCanvas.copy(alpha = 0.82f), RoundedCornerShape(3.dp))
                        .padding(2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoFixHigh,
                        contentDescription = "Edited",
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
            if (photo.isStarred) {
                Box(
                    modifier = Modifier
                        .background(colors.bgCanvas.copy(alpha = 0.82f), RoundedCornerShape(3.dp))
                        .padding(2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Star,
                        contentDescription = "Starred",
                        tint = colors.statusWarning,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }

        // Bottom strip: mono size + compact upload status
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(colors.bgCanvas.copy(alpha = 0.84f))
                .padding(horizontal = 4.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (photo.localState == LocalStorageState.THUMB_ONLY) {
                    "0 B"
                } else {
                    formatBytesCompact(photo.fullFileSizeBytes)
                },
                style = CamFlowTypography.labelSmall,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = photo.uploadStatus.toGridCode(),
                style = CamFlowTypography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = photo.uploadStatus.toStatusColor(),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MultiSelectDockBar(
    selectedCount: Int,
    selectedTotalBytes: Long,
    anchorDateKey: String?,
    hasCopiedRecipe: Boolean,
    isBusy: Boolean,
    onSmartSelectAllInDate: () -> Unit,
    onSmartSelectUploadedOnly: () -> Unit,
    onSmartSelectUnpinnedOnly: () -> Unit,
    onClearSelection: () -> Unit,
    onTogglePin: () -> Unit,
    onPasteEdit: () -> Unit,
    onRequestDeleteLocal: () -> Unit,
    onRequestMoveToTrash: () -> Unit,
    onRetryFailed: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    val anchorLabel = anchorDateKey?.let { formatCaptureDateHeader(it) } ?: "Tanggal Ini"

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Smart Selection Pills
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "smart_date", contentType = "chip") {
                    GallerySelectableChip(
                        label = "+ Semua di $anchorLabel",
                        selected = false,
                        onClick = onSmartSelectAllInDate,
                    )
                }
                item(key = "smart_uploaded", contentType = "chip") {
                    GallerySelectableChip(
                        label = "+ Hanya yang Sudah Upload",
                        selected = false,
                        onClick = onSmartSelectUploadedOnly,
                    )
                }
                item(key = "smart_unpinned", contentType = "chip") {
                    GallerySelectableChip(
                        label = "+ Belum di-Keep",
                        selected = false,
                        onClick = onSmartSelectUnpinnedOnly,
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)

            // Selected counter + Clear
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "$selectedCount terpilih · ${formatBytesCompact(selectedTotalBytes)}",
                    style = CamFlowMonoStyles.TelemetryCounter,
                    color = colors.textPrimary,
                )
                TextButton(
                    onClick = onClearSelection,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Batal",
                        style = CamFlowTypography.labelLarge,
                        color = colors.textSecondary,
                    )
                }
            }

            // Batch action buttons (48dp+ touch targets)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "act_pin", contentType = "action") {
                    BatchActionButton(
                        label = "Keep/Pin",
                        icon = Icons.Outlined.PushPin,
                        tint = colors.statusInfo,
                        enabled = !isBusy,
                        onClick = onTogglePin,
                    )
                }
                item(key = "act_paste", contentType = "action") {
                    BatchActionButton(
                        label = "Paste Edit",
                        icon = Icons.Outlined.ContentPaste,
                        tint = colors.accentPrimary,
                        enabled = !isBusy && hasCopiedRecipe,
                        onClick = onPasteEdit,
                    )
                }
                item(key = "act_del_local", contentType = "action") {
                    BatchActionButton(
                        label = "Hapus Lokal (${formatBytesCompact(selectedTotalBytes)})",
                        icon = Icons.Outlined.DeleteForever,
                        tint = colors.statusWarning,
                        enabled = !isBusy,
                        onClick = onRequestDeleteLocal,
                    )
                }
                item(key = "act_trash", contentType = "action") {
                    BatchActionButton(
                        label = "Ke Sampah",
                        icon = Icons.Outlined.DeleteOutline,
                        tint = colors.statusError,
                        enabled = !isBusy,
                        onClick = onRequestMoveToTrash,
                    )
                }
                item(key = "act_retry", contentType = "action") {
                    BatchActionButton(
                        label = "Retry",
                        icon = Icons.Outlined.Refresh,
                        tint = colors.statusSuccess,
                        enabled = !isBusy,
                        onClick = onRetryFailed,
                    )
                }
            }
        }
    }
}

@Composable
private fun BatchActionButton(
    label: String,
    icon: ImageVector,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, if (enabled) tint.copy(alpha = 0.7f) else colors.borderDefault),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) tint else colors.textSecondary,
            modifier = Modifier.size(16.dp),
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
private fun TrashDrawerSheetContent(
    trashItems: List<PhotoItemEntity>,
    trashTotalBytes: Long,
    nowMillis: Long,
    isBusy: Boolean,
    onRestoreItem: (Long) -> Unit,
    onRestoreAll: () -> Unit,
    onRequestEmptyTrash: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    val platformContext = LocalPlatformContext.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Sampah Lokal (${trashItems.size} Foto)",
                    style = CamFlowTypography.titleMedium,
                    color = colors.textPrimary,
                )
                Text(
                    text = "${formatBytesCompact(trashTotalBytes)} · Auto-hapus 24 jam · Google Drive tetap aman",
                    style = CamFlowMonoStyles.ExifReadout,
                    color = colors.textSecondary,
                )
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Tutup Sampah",
                    tint = colors.textPrimary,
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)

        if (trashItems.isEmpty()) {
            Text(
                text = "Sampah kosong. Foto yang dibuang akan tersimpan sementara selama 24 jam sebelum dibersihkan otomatis.",
                style = CamFlowTypography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.padding(vertical = 16.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    items = trashItems,
                    key = { item -> "trash_${item.id}" },
                    contentType = { "trash_item" },
                ) { item ->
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

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(4.dp),
                        color = colors.bgSurfaceSubtle,
                        border = BorderStroke(1.dp, colors.borderDefault),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(colors.bgCanvas)
                                    .border(1.dp, colors.borderDefault, RoundedCornerShape(4.dp)),
                            ) {
                                if (thumbRequest != null) {
                                    AsyncImage(
                                        model = thumbRequest,
                                        contentDescription = item.fileName,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.fileName,
                                    style = CamFlowMonoStyles.ExifReadout,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${formatBytesCompact(item.fullFileSizeBytes)} · ${formatRemainingTrashTime(item.trashedAtMillis, nowMillis)}",
                                    style = CamFlowTypography.labelSmall,
                                    color = colors.statusWarning,
                                    maxLines = 1,
                                )
                            }

                            OutlinedButton(
                                onClick = { onRestoreItem(item.id) },
                                enabled = !isBusy,
                                shape = RoundedCornerShape(4.dp),
                                border = BorderStroke(1.dp, colors.statusSuccess.copy(alpha = 0.7f)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.RestoreFromTrash,
                                    contentDescription = "Pulihkan",
                                    tint = colors.statusSuccess,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Pulihkan",
                                    style = CamFlowTypography.labelLarge,
                                    color = colors.textPrimary,
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onRestoreAll,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(1.dp, colors.borderDefault),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Pulihkan Semua",
                        style = CamFlowTypography.labelLarge,
                        color = colors.textPrimary,
                        maxLines = 1,
                    )
                }

                Button(
                    onClick = onRequestEmptyTrash,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.statusError,
                        contentColor = errorButtonContentColor(),
                    ),
                    modifier = Modifier
                        .weight(1.3f)
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Kosongkan (${formatBytesCompact(trashTotalBytes)})",
                        style = CamFlowTypography.labelLarge,
                        maxLines = 1,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
    }
}

@Composable
private fun GalleryConfirmationDialog(
    action: GalleryConfirmAction,
    selectedCount: Int,
    selectedBytes: Long,
    trashCount: Int,
    trashBytes: Long,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    val (title, body, confirmLabel) = when (action) {
        GalleryConfirmAction.DELETE_LOCAL_KEEP_THUMB -> Triple(
            "Hapus File Lokal (Thumb-Only)?",
            "Menghapus JPG resolusi penuh dari $selectedCount foto terpilih untuk membebaskan hingga ${formatBytesCompact(selectedBytes)}. Thumbnail dan link QR tetap tersimpan. Foto Pending, Uploading, Kept/Pin, dan Event terkunci otomatis dilindungi. File di Google Drive TIDAK PERNAH dihapus.",
            "Hapus Lokal",
        )

        GalleryConfirmAction.MOVE_TO_TRASH -> Triple(
            "Pindahkan ke Sampah Lokal?",
            "Memindahkan $selectedCount foto terpilih ke Sampah Lokal (auto-hapus setelah 24 jam). Foto Pending, Uploading, Kept/Pin, dan Event terkunci otomatis dilewati. File di Google Drive TIDAK PERNAH dihapus.",
            "Ke Sampah",
        )

        GalleryConfirmAction.EMPTY_TRASH -> Triple(
            "Kosongkan Sampah Lokal?",
            "Menghapus permanen $trashCount item lokal di Sampah untuk membebaskan ${formatBytesCompact(trashBytes)}. Foto yang sudah diunggah tetap menyisakan thumbnail & QR. File di Google Drive TIDAK PERNAH dihapus.",
            "Kosongkan Sampah",
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Text(
                text = title,
                style = CamFlowTypography.titleMedium,
            )
        },
        text = {
            Text(
                text = body,
                style = CamFlowTypography.bodySmall,
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = "Batal",
                    style = CamFlowTypography.labelLarge,
                    color = colors.textSecondary,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = RoundedCornerShape(4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.statusError,
                    contentColor = errorButtonContentColor(),
                ),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = confirmLabel,
                    style = CamFlowTypography.labelLarge,
                )
            }
        },
    )
}

@Composable
private fun GallerySelectableChip(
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
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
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

private fun GalleryFilter.toLabel(): String = when (this) {
    GalleryFilter.ALL -> "Semua"
    GalleryFilter.UPLOADED -> "Uploaded"
    GalleryFilter.PENDING -> "Pending"
    GalleryFilter.FAILED -> "Gagal"
    GalleryFilter.KEPT -> "Di-Keep"
}

private fun GallerySort.toLabel(): String = when (this) {
    GallerySort.NEWEST -> "Terbaru"
    GallerySort.OLDEST -> "Terlama"
    GallerySort.LARGEST -> "Terbesar"
    GallerySort.SMALLEST -> "Terkecil"
    GallerySort.UPLOAD_STATUS -> "Status"
}

private fun UploadStatus.toGridCode(): String = when (this) {
    UploadStatus.UPLOADED -> "OK"
    UploadStatus.UPLOADING -> "UP"
    UploadStatus.PENDING -> "Q"
    UploadStatus.UNREVIEWED -> "NEW"
    UploadStatus.FAILED -> "ERR"
    UploadStatus.REJECTED -> "REJ"
}

@Composable
private fun errorButtonContentColor(): Color {
    val colors = CamFlowThemeTokens.colors
    // Ensures >= 4.5:1 WCAG AA/AAA contrast on statusError across all 3 themes
    // (Indoor #18181B on #EF4444 = 4.68:1, Outdoor #FFFFFF on #B91C1C = 6.48:1, Night #000000 on #F87171 = 7.88:1)
    return if (colors.isDark) colors.bgCanvas else Color.White
}

@Composable
private fun UploadStatus.toStatusColor(): Color {
    val colors = CamFlowThemeTokens.colors
    return when (this) {
        UploadStatus.UPLOADED -> colors.statusSuccess
        UploadStatus.UPLOADING -> colors.statusInfo
        UploadStatus.PENDING, UploadStatus.UNREVIEWED -> colors.statusWarning
        UploadStatus.FAILED, UploadStatus.REJECTED -> colors.statusError
    }
}

private fun sampleGalleryUiState(
    selectionMode: Boolean = false,
    trashOpen: Boolean = false,
): GalleryUiState {
    val now = 1_766_000_000_000L
    val photos = listOf(
        PhotoItemEntity(
            id = 1L,
            eventId = 1L,
            fileName = "DSC00101.JPG",
            captureDateKey = "2026-12-17",
            fullFileSizeBytes = 4_613_734L,
            uploadStatus = UploadStatus.UPLOADED,
            localState = LocalStorageState.KEPT_PINNED,
            isStarred = true,
            createdAtMillis = now - 10_000L,
        ),
        PhotoItemEntity(
            id = 2L,
            eventId = 1L,
            fileName = "DSC00102.JPG",
            captureDateKey = "2026-12-17",
            fullFileSizeBytes = 0L,
            uploadStatus = UploadStatus.UPLOADED,
            localState = LocalStorageState.THUMB_ONLY,
            driveFileUrl = "https://drive.google.com/file/d/2/view",
            createdAtMillis = now - 20_000L,
        ),
        PhotoItemEntity(
            id = 3L,
            eventId = 1L,
            fileName = "DSC00103.JPG",
            captureDateKey = "2026-12-17",
            fullFileSizeBytes = 3_984_588L,
            uploadStatus = UploadStatus.FAILED,
            localState = LocalStorageState.LOCAL_FULL,
            createdAtMillis = now - 30_000L,
        ),
    )
    val trashItem = PhotoItemEntity(
        id = 99L,
        eventId = 1L,
        fileName = "DSC00099.JPG",
        captureDateKey = "2026-12-17",
        fullFileSizeBytes = 5_242_880L,
        uploadStatus = UploadStatus.REJECTED,
        localState = LocalStorageState.LOCAL_TRASH,
        trashedAtMillis = now - 6_300_000L,
        createdAtMillis = now - 40_000L,
    )
    val selectedIds = if (selectionMode) setOf(1L, 3L) else emptySet()
    return GalleryUiState(
        events = listOf(
            EventFolderEntity(id = 1L, name = "Gala_Dinner_2026", isLocked = false),
            EventFolderEntity(id = 2L, name = "Wedding_VIP", isLocked = true),
        ),
        activeEvent = EventFolderEntity(id = 1L, name = "Gala_Dinner_2026", isLocked = false),
        storageBreakdown = StorageBreakdown(
            uploadedBytes = 350_000_000L,
            keptBytes = 120_000_000L,
            pendingBytes = 48_000_000L,
            trashBytes = 5_242_880L,
            totalBytes = 523_242_880L,
        ),
        telemetry = DeviceTelemetry(
            storageUsedBytes = 64_000_000_000L,
            storageTotalBytes = 128_000_000_000L,
        ),
        trashItems = listOf(trashItem),
        trashTotalBytes = 5_242_880L,
        isTrashSheetOpen = trashOpen,
        failedCount = 1,
        dateGroups = listOf(
            GalleryDateGroup(
                dateKey = "2026-12-17",
                formattedDate = formatCaptureDateHeader("2026-12-17"),
                photoCount = photos.size,
                totalBytes = photos.sumOf { it.fullFileSizeBytes },
                photos = photos,
                isAllSelected = false,
            ),
        ),
        selectedPhotoIds = selectedIds,
        isSelectionMode = selectionMode,
        selectedTotalBytes = if (selectionMode) 8_598_322L else 0L,
        anchorDateKey = if (selectionMode) "2026-12-17" else null,
        hasCopiedRecipe = true,
    )
}

@Preview(name = "Gallery Indoor", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun GalleryIndoorPreview() {
    CamFlowTheme(themeMode = AppThemeMode.INDOOR_STUDIO) {
        GalleryScreenContent(
            uiState = sampleGalleryUiState(),
            nowMillisProvider = { 1_766_000_000_000L },
            onSelectEvent = {},
            onToggleLockActiveEvent = {},
            onFilterSelected = {},
            onSortSelected = {},
            onSearchQueryChanged = {},
            onRetryAllFailed = {},
            onPhotoClick = {},
            onPhotoLongClick = {},
            onToggleSelectDate = {},
            onSmartSelectAllInDate = {},
            onSmartSelectUploadedOnly = {},
            onSmartSelectUnpinnedOnly = {},
            onClearSelection = {},
            onTogglePinSelected = {},
            onPasteEditToSelected = {},
            onDeleteLocalSelected = {},
            onMoveSelectedToTrash = {},
            onRetrySelectedFailed = {},
            onOpenTrashSheet = {},
            onCloseTrashSheet = {},
            onRestoreTrashItem = {},
            onRestoreAllTrash = {},
            onEmptyTrashNow = {},
            onClearSnackbar = {},
        )
    }
}

@Preview(name = "Gallery Outdoor Multi-Select", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun GalleryOutdoorMultiSelectPreview() {
    CamFlowTheme(themeMode = AppThemeMode.OUTDOOR_DAYLIGHT) {
        GalleryScreenContent(
            uiState = sampleGalleryUiState(selectionMode = true),
            nowMillisProvider = { 1_766_000_000_000L },
            onSelectEvent = {},
            onToggleLockActiveEvent = {},
            onFilterSelected = {},
            onSortSelected = {},
            onSearchQueryChanged = {},
            onRetryAllFailed = {},
            onPhotoClick = {},
            onPhotoLongClick = {},
            onToggleSelectDate = {},
            onSmartSelectAllInDate = {},
            onSmartSelectUploadedOnly = {},
            onSmartSelectUnpinnedOnly = {},
            onClearSelection = {},
            onTogglePinSelected = {},
            onPasteEditToSelected = {},
            onDeleteLocalSelected = {},
            onMoveSelectedToTrash = {},
            onRetrySelectedFailed = {},
            onOpenTrashSheet = {},
            onCloseTrashSheet = {},
            onRestoreTrashItem = {},
            onRestoreAllTrash = {},
            onEmptyTrashNow = {},
            onClearSnackbar = {},
        )
    }
}

@Preview(name = "Gallery Night OLED Trash Sheet", showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun GalleryNightTrashPreview() {
    CamFlowTheme(themeMode = AppThemeMode.NIGHT_DARKROOM) {
        val state = sampleGalleryUiState(trashOpen = false)
        Surface(color = CamFlowThemeTokens.colors.bgSurface) {
            TrashDrawerSheetContent(
                trashItems = state.trashItems,
                trashTotalBytes = state.trashTotalBytes,
                nowMillis = 1_766_000_000_000L,
                isBusy = false,
                onRestoreItem = {},
                onRestoreAll = {},
                onRequestEmptyTrash = {},
                onClose = {},
            )
        }
    }
}
