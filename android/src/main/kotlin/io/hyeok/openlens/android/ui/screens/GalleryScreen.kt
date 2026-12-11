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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.android.data.MediaItemType
import io.hyeok.openlens.android.data.OpenLensMediaItem
import io.hyeok.openlens.android.network.MediaSyncProgress
import io.hyeok.openlens.android.ui.components.IosActionRow
import io.hyeok.openlens.android.ui.components.IosGroupedSection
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
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Glasses Wi-Fi Direct media import section
        IosGroupedSection(
            header = "안경 내장 미디어 (Wi-Fi Direct)",
            footer = "가져온 사진은 Pictures/OpenLens, 영상은 Movies/OpenLens, 녹음은 Download/OpenLens에 저장되어 갤러리와 내 파일에서 바로 볼 수 있습니다."
        ) {
            IosActionRow(
                title = "안경 저장 파일 상태",
                subtitle = glassesMediaCountLabel,
                trailingValue = "새로고침",
                trailingColor = c.tintBlue,
                onClick = onRefreshMediaCount
            )
            IosActionRow(
                title = if (mediaSyncProgress.running) "미디어 가져오는 중..." else "안경에서 미디어 가져오기",
                subtitle = mediaSyncProgress.phase.ifBlank {
                    "Wi-Fi Direct로 안경의 사진·영상·녹음을 갤러리로 저장합니다"
                },
                trailingValue = if (mediaSyncProgress.running) {
                    if (mediaSyncProgress.total > 0) "${mediaSyncProgress.current}/${mediaSyncProgress.total}" else "연결 중"
                } else {
                    "가져오기"
                },
                trailingColor = if (mediaSyncProgress.running) c.labelSecondary else c.tintBlue,
                onClick = { if (!mediaSyncProgress.running) onSyncMedia() }
            )
            if (mediaSyncProgress.running && mediaSyncProgress.total > 0) {
                LinearProgressIndicator(
                    progress = { (mediaSyncProgress.current.toFloat() / mediaSyncProgress.total.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    color = c.tintBlue,
                )
            }
        }

        // Selection action bar (when items exist)
        if (galleryMedia.isNotEmpty() || snapshotFiles.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (selectionMode) "${totalSelected}개 선택됨" else "길게 누르거나 '선택'으로 항목을 삭제할 수 있습니다",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.labelSecondary,
                    modifier = Modifier.weight(1f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (selectionMode && selectedSnapshotPaths.isNotEmpty()) {
                        Text(
                            text = "갤러리 저장",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = c.tintBlue,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    onSaveSnapshotsToGallery(selectedSnapshotPaths.toList())
                                    exitSelection()
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    if (selectionMode && totalSelected > 0) {
                        Text(
                            text = "삭제 ($totalSelected)",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color(0xFFFF3B30),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    onDeleteMedia(
                                        selectedGalleryIds.toList(),
                                        selectedSnapshotPaths.toList()
                                    )
                                    exitSelection()
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Text(
                        text = if (selectionMode) "완료" else "선택",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = c.tintBlue,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                if (selectionMode) exitSelection() else selectionMode = true
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // 2. Shared Gallery media (Pictures/OpenLens & Movies/OpenLens)
        IosGroupedSection(header = "갤러리 저장 미디어 (${galleryMedia.size}개 · OpenLens 앨범)") {
            if (galleryMedia.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("갤러리에 저장된 미디어가 없습니다", style = MaterialTheme.typography.titleMedium, color = c.labelPrimary)
                    Text(
                        "위 '안경에서 미디어 가져오기'를 누르거나 스냅샷을 선택해 갤러리에 저장하세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary
                    )
                }
            } else {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    galleryMedia.chunked(3).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                                    modifier = Modifier.weight(1f)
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

        // 3. BLE captured snapshots (app-local)
        IosGroupedSection(header = "BLE 캡처 스냅샷 (${snapshotFiles.size}장)") {
            if (snapshotFiles.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("캡처된 스냅샷이 없습니다", style = MaterialTheme.typography.titleMedium, color = c.labelPrimary)
                    Text(
                        "AI 버튼 2회 또는 라이브 탭의 단발 스냅샷으로 찍힌 사진이 여기 모입니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary
                    )
                }
            } else {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    snapshotFiles.chunked(3).forEach { rowFiles ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                                    modifier = Modifier.weight(1f)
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

        Spacer(modifier = Modifier.height(92.dp))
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
            .clip(RoundedCornerShape(10.dp))
            .background(c.pillBackground)
            .border(
                width = if (selected) 2.dp else 0.5.dp,
                color = if (selected) c.tintBlue else c.separator,
                shape = RoundedCornerShape(10.dp)
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center
    ) {
        val bmp = thumb
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = if (item.type == MediaItemType.VIDEO) "MP4" else "${item.sizeBytes / 1024}KB",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = c.labelSecondary
            )
        }

        if (item.type == MediaItemType.VIDEO) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "▶ 영상",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White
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
            .clip(RoundedCornerShape(10.dp))
            .background(c.pillBackground)
            .border(
                width = if (selected) 2.dp else 0.5.dp,
                color = if (selected) c.tintBlue else c.separator,
                shape = RoundedCornerShape(10.dp)
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = file.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = "${file.length() / 1024}KB",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = c.labelSecondary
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
            .background(if (selected) c.tintBlue else Color.Black.copy(alpha = 0.45f))
            .border(1.5.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Text(
                text = "✓",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = Color.White
            )
        }
    }
}
