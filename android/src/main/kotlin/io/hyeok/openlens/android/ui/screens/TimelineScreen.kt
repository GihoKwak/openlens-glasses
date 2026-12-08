package io.hyeok.openlens.android.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.android.data.TimelineEntry
import io.hyeok.openlens.android.ui.components.IosGroupedSection
import io.hyeok.openlens.android.ui.theme.LocalOpenLensColors
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TimelineScreen(
    entries: List<TimelineEntry>,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onDeleteEntry: (Long) -> Unit,
) {
    val c = LocalOpenLensColors.current
    val timeFmt = remember { SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // iOS-style rounded search bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.pillBackground)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            if (searchQuery.isEmpty()) {
                Text(
                    text = "대화·메모·도구 기록 검색",
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.labelSecondary
                )
            }
            BasicTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.labelPrimary),
                cursorBrush = SolidColor(c.tintBlue),
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (entries.isEmpty()) {
            IosGroupedSection {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "아직 대화 기록이 없습니다",
                        style = MaterialTheme.typography.titleMedium,
                        color = c.labelPrimary
                    )
                    Text(
                        text = "안경으로 대화하거나 스냅샷을 찍으면 이 기기의 로컬 SQLite에 자동 저장됩니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(entries, key = { it.id }) { entry ->
                    TimelineCard(
                        entry = entry,
                        timeText = timeFmt.format(Date(entry.timestampMs)),
                        onDelete = { onDeleteEntry(entry.id) }
                    )
                }
                item { Spacer(modifier = Modifier.height(92.dp)) }
            }
        }
    }
}

@Composable
private fun TimelineCard(
    entry: TimelineEntry,
    timeText: String,
    onDelete: () -> Unit,
) {
    val c = LocalOpenLensColors.current
    val thumbBitmap = remember(entry.snapshotPath) {
        entry.snapshotPath?.let { p ->
            val f = File(p)
            if (f.exists()) runCatching { BitmapFactory.decodeFile(p)?.asImageBitmap() }.getOrNull() else null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.cardSurface)
            .border(0.5.dp, c.separator, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(text = timeText, style = MaterialTheme.typography.labelSmall, color = c.labelSecondary)
                Text(
                    text = when (entry.mode) {
                        "translate" -> "통역"
                        "snapshot" -> "스냅샷"
                        "note" -> "메모"
                        else -> "Live"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = c.tintBlue
                )
            }
            Text(
                text = "삭제",
                style = MaterialTheme.typography.labelSmall,
                color = c.labelTertiary,
                modifier = Modifier.clickable(onClick = onDelete)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            if (thumbBitmap != null) {
                Image(
                    bitmap = thumbBitmap,
                    contentDescription = "스냅샷",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (entry.userText.isNotBlank()) {
                    Text(
                        text = entry.userText,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = c.labelSecondary
                    )
                }
                if (entry.assistantText.isNotBlank()) {
                    Text(
                        text = entry.assistantText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.labelPrimary
                    )
                }
            }
        }

        if (entry.toolBadges.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                entry.toolBadges.forEach { badge ->
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = c.labelSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(c.pillBackground)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}
