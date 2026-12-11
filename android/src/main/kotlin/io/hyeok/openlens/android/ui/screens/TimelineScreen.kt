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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.android.data.TimelineEntry
import io.hyeok.openlens.android.data.TimelineSessionSummary
import io.hyeok.openlens.android.ui.components.IosGroupedSection
import io.hyeok.openlens.android.ui.theme.LocalOpenLensColors
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TimelineScreen(
    sessions: List<TimelineSessionSummary>,
    loadSessionEntries: (String) -> List<TimelineEntry>,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onContinueSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit,
) {
    val c = LocalOpenLensColors.current
    val timeFmt = remember { SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()) }
    val turnTimeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    var openedSessionId by remember { mutableStateOf<String?>(null) }

    val activeSession = remember(sessions, openedSessionId) {
        openedSessionId?.let { id -> sessions.firstOrNull { it.sessionId == id } }
    }

    if (activeSession != null) {
        val roomEntries = remember(activeSession.sessionId, activeSession.turnCount, activeSession.updatedMs) {
            loadSessionEntries(activeSession.sessionId)
        }
        SessionRoomDetailView(
            session = activeSession,
            entries = roomEntries,
            turnTimeFmt = turnTimeFmt,
            onBack = { openedSessionId = null },
            onContinue = { onContinueSession(activeSession.sessionId) },
        )
        return
    }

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
                    text = "대화방·메모·도구 기록 검색",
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

        if (sessions.isEmpty()) {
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
                        text = "안경으로 대화하면 같은 세션이 하나의 대화방으로 묶여 로컬 SQLite에 저장됩니다.",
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
                items(sessions, key = { it.sessionId }) { room ->
                    SessionRoomCard(
                        session = room,
                        timeText = timeFmt.format(Date(room.updatedMs)),
                        onOpen = { openedSessionId = room.sessionId },
                        onDelete = { onDeleteSession(room.sessionId) }
                    )
                }
                item { Spacer(modifier = Modifier.height(92.dp)) }
            }
        }
    }
}

@Composable
private fun SessionRoomCard(
    session: TimelineSessionSummary,
    timeText: String,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalOpenLensColors.current
    val thumbBitmap = remember(session.lastSnapshotPath) {
        session.lastSnapshotPath?.let { p ->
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
            .clickable(onClick = onOpen)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(text = timeText, style = MaterialTheme.typography.labelSmall, color = c.labelSecondary)
                Text(
                    text = when (session.mode) {
                        "translate" -> "통역"
                        "snapshot" -> "스냅샷"
                        "note" -> "메모"
                        else -> "Live"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = c.tintBlue
                )
                Text(
                    text = "${session.turnCount}개 대화",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.labelSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(c.pillBackground)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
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
                        .size(56.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = session.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = c.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (session.lastPreview.isNotBlank()) {
                    Text(
                        text = session.lastPreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun SessionRoomDetailView(
    session: TimelineSessionSummary,
    entries: List<TimelineEntry>,
    turnTimeFmt: SimpleDateFormat,
    onBack: () -> Unit,
    onContinue: () -> Unit,
) {
    val c = LocalOpenLensColors.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Chat room top bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "← 목록",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = c.tintBlue,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onBack)
                    .padding(horizontal = 6.dp, vertical = 6.dp)
            )

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.tintBlue)
                    .clickable(onClick = onContinue)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "이 대화 이어하기",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White
                )
            }
        }

        Text(
            text = "${session.title} · ${entries.size}개 대화",
            style = MaterialTheme.typography.titleSmall,
            color = c.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(entries, key = { it.id }) { entry ->
                RoomTurnBubble(
                    entry = entry,
                    timeText = turnTimeFmt.format(Date(entry.timestampMs))
                )
            }
            item { Spacer(modifier = Modifier.height(92.dp)) }
        }
    }
}

@Composable
private fun RoomTurnBubble(
    entry: TimelineEntry,
    timeText: String,
) {
    val c = LocalOpenLensColors.current
    val thumbBitmap = remember(entry.snapshotPath) {
        entry.snapshotPath?.let { p ->
            val f = File(p)
            if (f.exists()) runCatching { BitmapFactory.decodeFile(p)?.asImageBitmap() }.getOrNull() else null
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (thumbBitmap != null || entry.userText.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 290.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.tintBlue.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (thumbBitmap != null) {
                        Image(
                            bitmap = thumbBitmap,
                            contentDescription = "스냅샷",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(width = 180.dp, height = 124.dp)
                                .clip(RoundedCornerShape(10.dp))
                        )
                    }
                    if (entry.userText.isNotBlank()) {
                        Text(
                            text = entry.userText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.labelPrimary
                        )
                    }
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = c.labelTertiary
                    )
                }
            }
        }

        if (entry.assistantText.isNotBlank() || entry.toolBadges.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 310.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.cardSurface)
                        .border(0.5.dp, c.separator, RoundedCornerShape(16.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (entry.toolBadges.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            entry.toolBadges.forEach { badge ->
                                Text(
                                    text = badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.tintBlue,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(c.pillBackground)
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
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
        }
    }
}
