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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.R
import io.hyeok.openlens.android.service.LiveChatTurn
import io.hyeok.openlens.android.ui.components.IosGroupedSection
import io.hyeok.openlens.android.ui.components.IosSegmentedControl
import io.hyeok.openlens.android.ui.components.PrimaryButton
import io.hyeok.openlens.android.ui.components.RowIconBadge
import io.hyeok.openlens.android.ui.components.tactileClickable
import io.hyeok.openlens.android.ui.icons.OpenLensIcons
import io.hyeok.openlens.android.ui.theme.LocalOpenLensColors
import java.io.File

data class LiveUiState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val hasSavedDevice: Boolean = false,
    val deviceName: String = "",
    val batteryPercent: Int? = null,
    val isActive: Boolean = false,
    val isTranslateMode: Boolean = false,
    val isLiveVisionOn: Boolean = false,
    val isQuietMode: Boolean = false,
    val needsUnlockGuide: Boolean = false,
    val statusLine: String = "",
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
    onOpenSetupGuide: () -> Unit,
    onRecheckUnlock: () -> Unit,
) {
    val c = LocalOpenLensColors.current
    val pulse = rememberInfiniteTransition(label = "live_pulse")
    val ringScale by pulse.animateFloat(
        initialValue = 1.0f,
        targetValue = if (ui.isActive) 1.18f else 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1350, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "ring_scale",
    )

    val actionColor by animateColorAsState(
        targetValue = when {
            !ui.connected -> c.labelTertiary
            ui.isActive && ui.isTranslateMode -> c.tintGreen
            ui.isActive -> c.tintRed
            ui.isTranslateMode -> c.tintGreen
            else -> c.tintBlue
        },
        label = "action_color",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        IosSegmentedControl(
            options = listOf(
                stringResource(R.string.mode_ai_chat),
                stringResource(R.string.mode_translate),
            ),
            icons = listOf(OpenLensIcons.Mic, OpenLensIcons.Globe),
            activeColors = listOf(c.tintBlue, c.tintGreen),
            selectedIndex = if (ui.isTranslateMode) 1 else 0,
            onSelect = { onSelectMode(it == 1) },
        )

        if (!ui.hasApiKey || !ui.hasSavedDevice) {
            IosGroupedSection {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RowIconBadge(
                            icon = if (!ui.hasSavedDevice) OpenLensIcons.Glasses else OpenLensIcons.Key,
                            tint = c.tintOrange,
                            background = c.tintOrangeSoft,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = when {
                                    !ui.hasSavedDevice && !ui.hasApiKey -> stringResource(R.string.setup_banner_both)
                                    !ui.hasSavedDevice -> stringResource(R.string.setup_banner_glasses)
                                    else -> stringResource(R.string.setup_banner_key)
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = c.labelPrimary,
                            )
                            Text(
                                text = stringResource(R.string.setup_banner_sub),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.labelSecondary,
                            )
                        }
                    }
                    PrimaryButton(
                        text = stringResource(R.string.setup_banner_cta),
                        onClick = onOpenSetupGuide,
                    )
                }
            }
        } else if (ui.connected && ui.needsUnlockGuide) {
            IosGroupedSection {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RowIconBadge(
                            icon = OpenLensIcons.Shield,
                            tint = c.tintOrange,
                            background = c.tintOrangeSoft,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.unlock_card_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = c.labelPrimary,
                            )
                            Text(
                                text = stringResource(R.string.unlock_card_steps),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.labelSecondary,
                            )
                        }
                    }
                    PrimaryButton(
                        text = stringResource(R.string.unlock_card_cta),
                        leadingIcon = OpenLensIcons.Refresh,
                        containerColor = c.tintOrange,
                        onClick = onRecheckUnlock,
                    )
                }
            }
        }

        // Main Hero Control Card
        IosGroupedSection {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (ui.isTranslateMode) c.tintGreenSoft else c.tintBlueSoft)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (ui.isTranslateMode) OpenLensIcons.Globe else OpenLensIcons.Mic,
                        contentDescription = null,
                        tint = if (ui.isTranslateMode) c.tintGreen else c.tintBlue,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = if (ui.isTranslateMode) stringResource(R.string.badge_translate_mode) else stringResource(R.string.badge_ai_mode),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (ui.isTranslateMode) c.tintGreen else c.tintBlue,
                    )
                }

                Box(
                    modifier = Modifier.size(116.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (ui.isActive) {
                        Box(
                            modifier = Modifier
                                .size(104.dp)
                                .scale(ringScale)
                                .clip(CircleShape)
                                .background(actionColor.copy(alpha = 0.14f)),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .clip(CircleShape)
                            .background(actionColor)
                            .tactileClickable(pressedScale = 0.94f, onClick = onToggleSession),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = when {
                                !ui.connected -> OpenLensIcons.Glasses
                                ui.isActive -> OpenLensIcons.Stop
                                ui.isTranslateMode -> OpenLensIcons.Globe
                                else -> OpenLensIcons.Mic
                            },
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }

                if (ui.isActive) {
                    LiveVoiceBars(color = actionColor)
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = when {
                            ui.connecting -> stringResource(R.string.hero_connecting)
                            !ui.connected -> stringResource(R.string.hero_disconnected)
                            ui.isActive && ui.isTranslateMode -> stringResource(R.string.hero_translating)
                            ui.isActive && ui.isLiveVisionOn -> stringResource(R.string.hero_live_vision)
                            ui.isActive -> stringResource(R.string.hero_listening)
                            ui.isTranslateMode -> stringResource(R.string.hero_ready_translate)
                            else -> stringResource(R.string.hero_ready_chat)
                        },
                        style = MaterialTheme.typography.titleLarge,
                        color = c.labelPrimary,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = ui.statusLine.ifBlank { stringResource(R.string.svc_idle_wait) },
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary,
                        textAlign = TextAlign.Center,
                    )
                    if (ui.isQuietMode) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(c.pillBackground)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = OpenLensIcons.Moon,
                                contentDescription = null,
                                tint = c.labelSecondary,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = stringResource(R.string.quiet_mode_pill),
                                style = MaterialTheme.typography.labelSmall,
                                color = c.labelSecondary,
                            )
                        }
                    }
                }
            }
        }

        // 2 Clear Visual Action Tiles
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            QuickActionTile(
                icon = OpenLensIcons.Camera,
                title = stringResource(R.string.tile_snapshot_title),
                subtitle = stringResource(R.string.tile_snapshot_sub),
                active = false,
                onClick = onCaptureSnapshot,
                modifier = Modifier.weight(1f),
            )
            QuickActionTile(
                icon = OpenLensIcons.Eye,
                title = if (ui.isLiveVisionOn) stringResource(R.string.tile_vision_on) else stringResource(R.string.tile_vision_off),
                subtitle = if (ui.isLiveVisionOn) stringResource(R.string.tile_vision_sub_on) else stringResource(R.string.tile_vision_sub_off),
                active = ui.isLiveVisionOn,
                onClick = onToggleLiveVision,
                modifier = Modifier.weight(1f),
            )
        }

        val hasContent = ui.sessionTurns.isNotEmpty() ||
            ui.lastUserTranscript.isNotBlank() ||
            ui.lastAssistantTranscript.isNotBlank()

        if (hasContent) {
            IosGroupedSection(header = stringResource(R.string.live_chat_header)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (ui.isLiveVisionOn && ui.lastSnapshotInfo != null) {
                        Text(
                            text = ui.lastSnapshotInfo,
                            style = MaterialTheme.typography.labelSmall,
                            color = c.tintBlue,
                        )
                    }
                    ui.sessionTurns.takeLast(8).forEach { turn ->
                        LiveTurnBubbles(turn = turn)
                    }
                    if (ui.lastUserTranscript.isNotBlank()) {
                        UserSpeechBubble(text = ui.lastUserTranscript, thumbBitmap = null)
                    }
                    if (ui.lastAssistantTranscript.isNotBlank()) {
                        AssistantSpeechBubble(text = ui.lastAssistantTranscript, badges = emptyList())
                    }
                }
            }
        } else {
            IosGroupedSection(header = stringResource(R.string.examples_header)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                ) {
                    CapabilityExampleRow(
                        icon = OpenLensIcons.Camera,
                        tint = c.tintBlue,
                        bg = c.tintBlueSoft,
                        title = stringResource(R.string.ex_look_title),
                        example = stringResource(R.string.ex_look_sub),
                    )
                    CapabilityExampleRow(
                        icon = OpenLensIcons.Eye,
                        tint = c.tintBlue,
                        bg = c.tintBlueSoft,
                        title = stringResource(R.string.ex_vision_title),
                        example = stringResource(R.string.ex_vision_sub),
                    )
                    CapabilityExampleRow(
                        icon = OpenLensIcons.Photo,
                        tint = c.tintGreen,
                        bg = c.tintGreenSoft,
                        title = stringResource(R.string.ex_capture_title),
                        example = stringResource(R.string.ex_capture_sub),
                    )
                    CapabilityExampleRow(
                        icon = OpenLensIcons.Globe,
                        tint = c.tintGreen,
                        bg = c.tintGreenSoft,
                        title = stringResource(R.string.ex_translate_title),
                        example = stringResource(R.string.ex_translate_sub),
                    )
                    CapabilityExampleRow(
                        icon = OpenLensIcons.Mic,
                        tint = c.tintOrange,
                        bg = c.tintOrangeSoft,
                        title = stringResource(R.string.ex_phone_title),
                        example = stringResource(R.string.ex_phone_sub),
                    )
                    CapabilityExampleRow(
                        icon = OpenLensIcons.Search,
                        tint = c.labelSecondary,
                        bg = c.pillBackground,
                        title = stringResource(R.string.ex_search_title),
                        example = stringResource(R.string.ex_search_sub),
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.footer_copyright),
                style = MaterialTheme.typography.labelSmall,
                color = c.labelTertiary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.footer_independent),
                style = MaterialTheme.typography.labelSmall,
                color = c.labelTertiary.copy(alpha = 0.8f),
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun LiveVoiceBars(color: Color) {
    val transition = rememberInfiniteTransition(label = "voice_bars")
    val barMultipliers = listOf(
        transition.animateFloat(0.35f, 1f, infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "b0"),
        transition.animateFloat(0.85f, 0.3f, infiniteRepeatable(tween(340), RepeatMode.Reverse), label = "b1"),
        transition.animateFloat(0.45f, 1f, infiniteRepeatable(tween(290), RepeatMode.Reverse), label = "b2"),
        transition.animateFloat(0.9f, 0.35f, infiniteRepeatable(tween(390), RepeatMode.Reverse), label = "b3"),
        transition.animateFloat(0.3f, 0.85f, infiniteRepeatable(tween(460), RepeatMode.Reverse), label = "b4"),
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.height(18.dp),
    ) {
        barMultipliers.forEach { state ->
            Box(
                modifier = Modifier
                    .width(3.5.dp)
                    .height((16f * state.value).dp)
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

@Composable
private fun QuickActionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalOpenLensColors.current
    val bg by animateColorAsState(if (active) c.tintBlue else c.cardSurface, label = "tile_bg")
    val borderColor by animateColorAsState(if (active) c.tintBlue else c.separator, label = "tile_border")

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .border(0.5.dp, borderColor, RoundedCornerShape(18.dp))
            .tactileClickable(pressedScale = 0.97f, onClick = onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(if (active) Color.White.copy(alpha = 0.2f) else c.tintBlueSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) Color.White else c.tintBlue,
                modifier = Modifier.size(19.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (active) Color.White else c.labelPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (active) Color.White.copy(alpha = 0.85f) else c.labelSecondary,
            )
        }
    }
}

@Composable
private fun CapabilityExampleRow(
    icon: ImageVector,
    tint: Color,
    bg: Color,
    title: String,
    example: String,
) {
    val c = LocalOpenLensColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RowIconBadge(icon = icon, tint = tint, background = bg)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = c.labelPrimary,
            )
            Text(
                text = example,
                style = MaterialTheme.typography.bodySmall,
                color = c.labelSecondary,
            )
        }
    }
}

@Composable
private fun LiveTurnBubbles(turn: LiveChatTurn) {
    val thumbBitmap = remember(turn.snapshotPath) {
        turn.snapshotPath?.let { p ->
            val f = File(p)
            if (f.exists()) runCatching { BitmapFactory.decodeFile(p)?.asImageBitmap() }.getOrNull() else null
        }
    }
    if (thumbBitmap != null || turn.userText.isNotBlank()) {
        UserSpeechBubble(text = turn.userText, thumbBitmap = thumbBitmap)
    }
    if (turn.assistantText.isNotBlank() || turn.toolBadges.isNotEmpty()) {
        AssistantSpeechBubble(text = turn.assistantText, badges = turn.toolBadges)
    }
}

@Composable
private fun UserSpeechBubble(
    text: String,
    thumbBitmap: androidx.compose.ui.graphics.ImageBitmap?,
) {
    val c = LocalOpenLensColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 280.dp)
                .clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                .background(c.tintBlueSoft)
                .padding(horizontal = 13.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (thumbBitmap != null) {
                Image(
                    bitmap = thumbBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 168.dp, height = 114.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
            }
            if (text.isNotBlank()) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.labelPrimary,
                )
            }
        }
    }
}

@Composable
private fun AssistantSpeechBubble(
    text: String,
    badges: List<String>,
) {
    val c = LocalOpenLensColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp))
                .background(c.pillBackground)
                .padding(horizontal = 13.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (badges.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    badges.forEach { badge ->
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = c.tintBlue,
                        )
                    }
                }
            }
            if (text.isNotBlank()) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.labelPrimary,
                )
            }
        }
    }
}
