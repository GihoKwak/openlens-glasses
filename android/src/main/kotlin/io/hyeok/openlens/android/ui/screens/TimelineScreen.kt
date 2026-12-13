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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.R
import io.hyeok.openlens.android.data.TimelineEntry
import io.hyeok.openlens.android.data.TimelineSessionSummary
import io.hyeok.openlens.android.ui.components.IosGroupedSection
import io.hyeok.openlens.android.ui.components.RowIconBadge
import io.hyeok.openlens.android.ui.components.tactileClickable
import io.hyeok.openlens.android.ui.icons.OpenLensIcons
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
    val isKo = remember { Locale.getDefault().language == "ko" }
    val timeFmt = remember(isKo) { SimpleDateFormat(if (isKo) "M월 d일 HH:mm" else "MMM d, HH:mm", Locale.getDefault()) }
    val turnTimeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    var openedSessionId by remember { mutableStateOf<String?>(null) }
    var pendingDeleteId by remember { mutableStateOf<String?>(null) }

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
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Clean search bar with search & clear icons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(c.cardSurface)
                .border(0.5.dp, c.separator, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = OpenLensIcons.Search,
                contentDescription = null,
                tint = c.labelTertiary,
                modifier = Modifier.size(18.dp),
            )
            Box(modifier = Modifier.weight(1f)) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = stringResource(R.string.timeline_search_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.labelTertiary,
                    )
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.labelPrimary),
                    cursorBrush = SolidColor(c.tintBlue),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (searchQuery.isNotEmpty()) {
                Icon(
                    imageVector = OpenLensIcons.Close,
                    contentDescription = "지우기",
                    tint = c.labelSecondary,
                    modifier = Modifier
                        .size(18.dp)
                        .clickable { onSearchChange("") },
                )
            }
        }

        if (sessions.isEmpty()) {
            IosGroupedSection {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 34.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    RowIconBadge(
                        icon = OpenLensIcons.Chat,
                        tint = c.tintBlue,
                        background = c.tintBlueSoft,
                    )
                    Text(
                        text = if (searchQuery.isBlank()) stringResource(R.string.timeline_empty_title) else stringResource(R.string.timeline_empty_search),
                        style = MaterialTheme.typography.titleMedium,
                        color = c.labelPrimary,
                    )
                    Text(
                        text = if (searchQuery.isBlank()) {
                            stringResource(R.string.timeline_empty_sub)
                        } else {
                            stringResource(R.string.timeline_empty_search_sub)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(sessions, key = { it.sessionId }) { room ->
                    SessionRoomCard(
                        session = room,
                        timeText = timeFmt.format(Date(room.updatedMs)),
                        onOpen = { openedSessionId = room.sessionId },
                        onRequestDelete = { pendingDeleteId = room.sessionId },
                    )
                }
                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }
    }

    pendingDeleteId?.let { idToDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeleteId = null },
            title = { Text(stringResource(R.string.timeline_delete_title)) },
            text = { Text(stringResource(R.string.timeline_delete_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteSession(idToDelete)
                        pendingDeleteId = null
                    },
                ) {
                    Text(stringResource(R.string.action_delete), color = c.tintRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteId = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun SessionRoomCard(
    session: TimelineSessionSummary,
    timeText: String,
    onOpen: () -> Unit,
    onRequestDelete: () -> Unit,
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
            .clip(RoundedCornerShape(18.dp))
            .background(c.cardSurface)
            .border(0.5.dp, c.separator, RoundedCornerShape(18.dp))
            .tactileClickable(pressedScale = 0.985f, onClick = onOpen)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = when (session.mode) {
                        "translate" -> stringResource(R.string.timeline_mode_translate)
                        "snapshot" -> stringResource(R.string.timeline_mode_snapshot)
                        "note" -> stringResource(R.string.timeline_mode_note)
                        else -> stringResource(R.string.timeline_mode_chat)
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = c.tintBlue,
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(c.tintBlueSoft)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
                Text(
                    text = stringResource(R.string.timeline_turns_count, timeText, session.turnCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = c.labelSecondary,
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onRequestDelete)
                    .padding(4.dp),
            ) {
                Icon(
                    imageVector = OpenLensIcons.Trash,
                    contentDescription = "삭제",
                    tint = c.labelTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            if (thumbBitmap != null) {
                Image(
                    bitmap = thumbBitmap,
                    contentDescription = "사진",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(11.dp)),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = session.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = c.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (session.lastPreview.isNotBlank()) {
                    Text(
                        text = session.lastPreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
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
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onBack)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = OpenLensIcons.ChevronLeft,
                    contentDescription = "목록",
                    tint = c.tintBlue,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(2.dp))
                Text(
                    text = stringResource(R.string.action_list),
                    style = MaterialTheme.typography.labelLarge,
                    color = c.tintBlue,
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.tintBlue)
                    .tactileClickable(onClick = onContinue)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Text(
                    text = stringResource(R.string.timeline_continue),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                )
            }
        }

        Text(
            text = stringResource(R.string.timeline_room_header, session.title, entries.size),
            style = MaterialTheme.typography.titleSmall,
            color = c.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(entries, key = { it.id }) { entry ->
                RoomTurnBubble(
                    entry = entry,
                    timeText = turnTimeFmt.format(Date(entry.timestampMs)),
                )
            }
            item { Spacer(modifier = Modifier.height(16.dp)) }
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
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (thumbBitmap != null || entry.userText.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 290.dp)
                        .clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                        .background(c.tintBlueSoft)
                        .padding(horizontal = 13.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (thumbBitmap != null) {
                        Image(
                            bitmap = thumbBitmap,
                            contentDescription = "사진",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(width = 180.dp, height = 124.dp)
                                .clip(RoundedCornerShape(10.dp)),
                        )
                    }
                    if (entry.userText.isNotBlank()) {
                        Text(
                            text = entry.userText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.labelPrimary,
                        )
                    }
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = c.labelTertiary,
                    )
                }
            }
        }

        if (entry.assistantText.isNotBlank() || entry.toolBadges.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 310.dp)
                        .clip(RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp))
                        .background(c.cardSurface)
                        .border(0.5.dp, c.separator, RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp))
                        .padding(horizontal = 13.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (entry.toolBadges.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            entry.toolBadges.forEach { badge ->
                                Text(
                                    text = badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.tintBlue,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(c.tintBlueSoft)
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    if (entry.assistantText.isNotBlank()) {
                        Text(
                            text = entry.assistantText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.labelPrimary,
                        )
                    }
                }
            }
        }
    }
}
