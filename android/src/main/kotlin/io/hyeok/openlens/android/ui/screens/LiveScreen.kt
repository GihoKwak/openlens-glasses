package io.hyeok.openlens.android.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.android.service.LiveChatTurn
import io.hyeok.openlens.android.ui.components.IosGroupedSection
import io.hyeok.openlens.android.ui.components.IosSegmentedControl
import io.hyeok.openlens.android.ui.theme.LocalOpenLensColors
import java.io.File

data class LiveUiState(
    val connected: Boolean = false,
    val deviceName: String = "",
    val batteryPercent: Int? = null,
    val isActive: Boolean = false,
    val isTranslateMode: Boolean = false,
    val isLiveVisionOn: Boolean = false,
    val isQuietMode: Boolean = false,
    val statusLine: String = "AI 버튼 1회 또는 음성 호출어로 시작",
    val sessionTurns: List<LiveChatTurn> = emptyList(),
    val lastUserTranscript: String = "",
    val lastAssistantTranscript: String = "",
    val lastSnapshotInfo: String? = null,
    val hasApiKey: Boolean = false,
)

@Composable
fun LiveScreen(
    ui: LiveUiState,
    onSelectMode: (translate: Boolean) -> Unit,
    onToggleSession: () -> Unit,
    onCaptureSnapshot: () -> Unit,
    onToggleLiveVision: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val c = LocalOpenLensColors.current
    val pulse = rememberInfiniteTransition(label = "orb_pulse")
    val ringScale by pulse.animateFloat(
        initialValue = 1.0f,
        targetValue = if (ui.isActive) 1.16f else 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ring_scale"
    )
    val orbColor by animateColorAsState(
        targetValue = when {
            !ui.connected -> c.labelTertiary
            ui.isTranslateMode && ui.isActive -> c.tintGreen
            ui.isActive -> c.tintBlue
            else -> c.tintBlue.copy(alpha = 0.85f)
        },
        label = "orb_color"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Mode switcher (Assistant vs Real-time Translate)
        IosSegmentedControl(
            options = listOf("비서 · Live", "동시통역 · Translate"),
            selectedIndex = if (ui.isTranslateMode) 1 else 0,
            onSelect = { onSelectMode(it == 1) }
        )

        if (!ui.hasApiKey) {
            IosGroupedSection {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenSettings)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "API 키가 아직 설정되지 않았습니다",
                        style = MaterialTheme.typography.titleMedium,
                        color = c.tintOrange
                    )
                    Text(
                        text = "제어 탭에서 본인 Gemini API 키를 입력하면 바로 음성·시각 대화를 시작할 수 있습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary
                    )
                }
            }
        }

        // Calm central Live Orb card
        IosGroupedSection {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 28.dp, horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier.size(132.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (ui.isActive) {
                        Box(
                            modifier = Modifier
                                .size(116.dp)
                                .scale(ringScale)
                                .clip(CircleShape)
                                .background(orbColor.copy(alpha = 0.16f))
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .clip(CircleShape)
                            .background(orbColor)
                            .clickable(onClick = onToggleSession),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when {
                                !ui.connected -> "연결 필요"
                                ui.isActive && ui.isTranslateMode -> "통역 중"
                                ui.isActive -> "듣는 중"
                                else -> "시작"
                            },
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = ui.statusLine,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = c.labelPrimary,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = buildString {
                            append(if (ui.isLiveVisionOn) "연속 시야 RTSP 1fps ON" else "저전력 오디오 · BLE 스냅샷 대기")
                            if (ui.isQuietMode) append(" · 조용한 모드")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // Live conversation room card (keeps same-session chat thread cleanly)
        IosGroupedSection(header = "실시간 대화") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (ui.isLiveVisionOn && ui.lastSnapshotInfo != null) {
                    Text(
                        text = "시야 스트림 · ${ui.lastSnapshotInfo}",
                        style = MaterialTheme.typography.labelSmall,
                        color = c.tintBlue
                    )
                }

                val hasContent = ui.sessionTurns.isNotEmpty() ||
                    ui.lastUserTranscript.isNotBlank() ||
                    ui.lastAssistantTranscript.isNotBlank()

                if (!hasContent) {
                    Text(
                        text = "말하거나 AI 버튼을 눌러 대화를 시작하세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary
                    )
                } else {
                    ui.sessionTurns.takeLast(8).forEach { turn ->
                        LiveTurnBubbles(turn = turn)
                    }
                    if (ui.lastUserTranscript.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            Box(
                                modifier = Modifier
                                    .widthIn(max = 280.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(c.tintBlue.copy(alpha = 0.14f))
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = ui.lastUserTranscript,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.labelPrimary
                                )
                            }
                        }
                    }
                    if (ui.lastAssistantTranscript.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Start
                        ) {
                            Box(
                                modifier = Modifier
                                    .widthIn(max = 300.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(c.pillBackground)
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = ui.lastAssistantTranscript,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = c.labelPrimary
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2-tier vision controls (Snapshot vs On-demand RTSP)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.cardSurface)
                    .border(0.5.dp, c.separator, RoundedCornerShape(16.dp))
                    .clickable(onClick = onCaptureSnapshot)
                    .padding(vertical = 15.dp, horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "단발 스냅샷 묻기",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = c.labelPrimary
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (ui.isLiveVisionOn) c.tintBlue else c.cardSurface)
                    .border(
                        0.5.dp,
                        if (ui.isLiveVisionOn) c.tintBlue else c.separator,
                        RoundedCornerShape(16.dp)
                    )
                    .clickable(onClick = onToggleLiveVision)
                    .padding(vertical = 15.dp, horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (ui.isLiveVisionOn) "연속 시야 끄기" else "연속 시야 (RTSP)",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (ui.isLiveVisionOn) Color.White else c.labelPrimary
                )
            }
        }

        Spacer(modifier = Modifier.height(92.dp))
    }
}

@Composable
private fun LiveTurnBubbles(turn: LiveChatTurn) {
    val c = LocalOpenLensColors.current
    val thumbBitmap = remember(turn.snapshotPath) {
        turn.snapshotPath?.let { p ->
            val f = File(p)
            if (f.exists()) runCatching { BitmapFactory.decodeFile(p)?.asImageBitmap() }.getOrNull() else null
        }
    }

    if (thumbBitmap != null || turn.userText.isNotBlank()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 280.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.tintBlue.copy(alpha = 0.14f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (thumbBitmap != null) {
                    Image(
                        bitmap = thumbBitmap,
                        contentDescription = "첨부 스냅샷",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(width = 160.dp, height = 110.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                }
                if (turn.userText.isNotBlank()) {
                    Text(
                        text = turn.userText,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelPrimary
                    )
                }
            }
        }
    }

    if (turn.assistantText.isNotBlank() || turn.toolBadges.isNotEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.pillBackground)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (turn.toolBadges.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        turn.toolBadges.forEach { badge ->
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = c.tintBlue
                            )
                        }
                    }
                }
                if (turn.assistantText.isNotBlank()) {
                    Text(
                        text = turn.assistantText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.labelPrimary
                    )
                }
            }
        }
    }
}
