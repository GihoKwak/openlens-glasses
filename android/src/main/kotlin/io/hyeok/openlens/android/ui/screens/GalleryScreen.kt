package io.hyeok.openlens.android.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Size
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.R
import io.hyeok.openlens.android.data.MediaItemType
import io.hyeok.openlens.android.data.OpenLensMediaItem
import io.hyeok.openlens.android.network.MediaSyncProgress
import io.hyeok.openlens.android.ui.components.IosGroupedSection
import io.hyeok.openlens.android.ui.components.PrimaryButton
import io.hyeok.openlens.android.ui.components.RowIconBadge
import io.hyeok.openlens.android.ui.icons.OpenLensIcons
import io.hyeok.openlens.android.ui.theme.LocalOpenLensColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun GalleryScreen(
    snapshotFiles: List<File>,
    galleryMedia: List<OpenLensMediaItem>,
    glassesMediaCountLabel: String,
    mediaSyncProgress: MediaSyncProgress,
    onAskAboutSnapshot: (File) -> Unit,
    onRefreshMediaCount: () -> Unit,
    onSyncMedia: () -> Unit,
    onDeleteMedia: (galleryIds: List<String>, snapshotPaths: List<String>) -> Unit,
    onSaveSnapshotsToGallery: (snapshotPaths: List<String>) -> Unit,
) {
    val c = LocalOpenLensColors.current
    val context = LocalContext.current

    var selectionMode by remember { mutableStateOf(false) }
    var selectedGalleryIds by remember { mutableStateOf(setOf<String>()) }
    var selectedSnapshotPaths by remember { mutableStateOf(setOf<String>()) }

    val totalSelected = selectedGalleryIds.size + selectedSnapshotPaths.size

    fun exitSelection() {
        selectionMode = false
        selectedGalleryIds = emptySet()
        selectedSnapshotPaths = emptySet()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1. Clean one-tap import from glasses
        IosGroupedSection(
            footer = stringResource(R.string.gallery_footer),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        RowIconBadge(
                            icon = OpenLensIcons.Glasses,
                            tint = c.tintBlue,
                            background = c.tintBlueSoft,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.gallery_glasses_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = c.labelPrimary,
                            )
                            Text(
                                text = if (mediaSyncProgress.running && mediaSyncProgress.phase.isNotBlank()) {
                                    mediaSyncProgress.phase
                                } else {
                                    glassesMediaCountLabel.ifBlank { stringResource(R.string.svc_media_count_default) }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = c.labelSecondary,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(c.pillBackground)
                            .clickable(onClick = onRefreshMediaCount),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = OpenLensIcons.Refresh,
                            contentDescription = stringResource(R.string.action_refresh),
                            tint = c.labelSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                if (mediaSyncProgress.running && mediaSyncProgress.total > 0) {
                    LinearProgressIndicator(
                        progress = { (mediaSyncProgress.current.toFloat() / mediaSyncProgress.total.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                        color = c.tintBlue,
                        trackColor = c.pillBackground,
                    )
                }

                PrimaryButton(
                    text = when {
                        mediaSyncProgress.running && mediaSyncProgress.total > 0 ->
                            stringResource(R.string.gallery_import_progress, mediaSyncProgress.current, mediaSyncProgress.total)
                        mediaSyncProgress.running -> stringResource(R.string.gallery_import_connecting)
                        else -> stringResource(R.string.gallery_import_cta)
                    },
                    leadingIcon = OpenLensIcons.Download,
                    enabled = !mediaSyncProgress.running,
                    onClick = onSyncMedia,
                )
            }
        }

        // Selection bar
        if (galleryMedia.isNotEmpty() || snapshotFiles.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (selectionMode) {
                        stringResource(R.string.gallery_selected_count, totalSelected)
                    } else {
                        stringResource(R.string.gallery_long_press_hint)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.labelSecondary,
                    modifier = Modifier.weight(1f),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (selectionMode && selectedSnapshotPaths.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.gallery_save_to_album),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = c.tintBlue,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    onSaveSnapshotsToGallery(selectedSnapshotPaths.toList())
                                    exitSelection()
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    if (selectionMode && totalSelected > 0) {
                        Text(
                            text = stringResource(R.string.gallery_delete_count, totalSelected),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = c.tintRed,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    onDeleteMedia(
                                        selectedGalleryIds.toList(),
                                        selectedSnapshotPaths.toList(),
                                    )
                                    exitSelection()
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    Text(
                        text = if (selectionMode) stringResource(R.string.action_done) else stringResource(R.string.action_select),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = c.tintBlue,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                if (selectionMode) exitSelection() else selectionMode = true
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // 2. Saved gallery media
        IosGroupedSection(header = stringResource(R.string.gallery_album_header, galleryMedia.size)) {
            if (galleryMedia.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RowIconBadge(
                        icon = OpenLensIcons.Photo,
                        tint = c.tintBlue,
                        background = c.tintBlueSoft,
                    )
                    Text(stringResource(R.string.gallery_album_empty_title), style = MaterialTheme.typography.titleSmall, color = c.labelPrimary)
                    Text(
                        stringResource(R.string.gallery_album_empty_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary,
                    )
                }
            } else {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    galleryMedia.chunked(3).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowItems.forEach { item ->
                                val isSelected = item.id in selectedGalleryIds
                                GalleryMediaTile(
                                    item = item,
                                    selectionMode = selectionMode,
                                    selected = isSelected,
                                    onClick = {
                                        if (selectionMode) {
                                            selectedGalleryIds = if (isSelected) {
                                                selectedGalleryIds - item.id
                                            } else {
                                                selectedGalleryIds + item.id
                                            }
                                        } else {
                                            item.mediaStoreUri?.let { uri ->
                                                val mime = if (item.type == MediaItemType.VIDEO) "video/*" else "image/*"
                                                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                                    setDataAndType(uri, mime)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                runCatching { context.startActivity(viewIntent) }
                                            }
                                        }
                                    },
                                    onLongClick = {
                                        selectionMode = true
                                        selectedGalleryIds = selectedGalleryIds + item.id
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(3 - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        // 3. Snapshots used for AI questions
        IosGroupedSection(
            header = stringResource(R.string.gallery_snap_header, snapshotFiles.size),
            footer = stringResource(R.string.gallery_snap_footer),
        ) {
            if (snapshotFiles.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(stringResource(R.string.gallery_snap_empty_title), style = MaterialTheme.typography.titleSmall, color = c.labelPrimary)
                    Text(
                        stringResource(R.string.gallery_snap_empty_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary,
                    )
                }
            } else {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    snapshotFiles.chunked(3).forEach { rowFiles ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowFiles.forEach { file ->
                                val isSelected = file.absolutePath in selectedSnapshotPaths
                                SnapshotGridTile(
                                    file = file,
                                    selectionMode = selectionMode,
                                    selected = isSelected,
                                    onClick = {
                                        if (selectionMode) {
                                            selectedSnapshotPaths = if (isSelected) {
                                                selectedSnapshotPaths - file.absolutePath
                                            } else {
                                                selectedSnapshotPaths + file.absolutePath
                                            }
                                        } else {
                                            onAskAboutSnapshot(file)
                                        }
                                    },
                                    onLongClick = {
                                        selectionMode = true
                                        selectedSnapshotPaths = selectedSnapshotPaths + file.absolutePath
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(3 - rowFiles.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryMediaTile(
    item: OpenLensMediaItem,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalOpenLensColors.current
    val context = LocalContext.current
    var thumb by remember(item.id) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(item.id) {
        thumb = withContext(Dispatchers.IO) {
            val uri = item.mediaStoreUri ?: return@withContext null
            runCatching {
                val bmp: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(uri, Size(320, 240), null)
                } else {
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                }
                bmp?.asImageBitmap()
            }.getOrNull()
        }
    }

    Box(
        modifier = modifier
            .aspectRatio(4f / 3f)
            .clip(RoundedCornerShape(12.dp))
            .background(c.pillBackground)
            .border(
                width = if (selected) 2.dp else 0.5.dp,
                color = if (selected) c.tintBlue else c.separator,
                shape = RoundedCornerShape(12.dp),
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = thumb
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = if (item.type == MediaItemType.VIDEO) stringResource(R.string.gallery_tag_video) else stringResource(R.string.gallery_tag_photo),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = c.labelSecondary,
            )
        }

        if (item.type == MediaItemType.VIDEO) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = stringResource(R.string.gallery_tag_video),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                )
            }
        }

        if (selectionMode) {
            SelectionBadge(selected = selected, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SnapshotGridTile(
    file: File,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalOpenLensColors.current
    val bmp = remember(file.absolutePath) {
        runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
    }
    Box(
        modifier = modifier
            .aspectRatio(4f / 3f)
            .clip(RoundedCornerShape(12.dp))
            .background(c.pillBackground)
            .border(
                width = if (selected) 2.dp else 0.5.dp,
                color = if (selected) c.tintBlue else c.separator,
                shape = RoundedCornerShape(12.dp),
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = file.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = stringResource(R.string.gallery_tag_photo),
                style = MaterialTheme.typography.labelSmall,
                color = c.labelSecondary,
            )
        }

        if (selectionMode) {
            SelectionBadge(selected = selected, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
    }
}

@Composable
private fun SelectionBadge(selected: Boolean, modifier: Modifier = Modifier) {
    val c = LocalOpenLensColors.current
    Box(
        modifier = modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(if (selected) c.tintBlue else Color.Black.copy(alpha = 0.4f))
            .border(1.5.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                imageVector = OpenLensIcons.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(13.dp),
            )
        }
    }
}
