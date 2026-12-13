package io.hyeok.openlens.android.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.R
import io.hyeok.openlens.android.ble.ScannedGlass
import io.hyeok.openlens.android.ble.orderDevicesForPicker
import io.hyeok.openlens.android.ui.components.IosDivider
import io.hyeok.openlens.android.ui.components.IosGroupedSection
import io.hyeok.openlens.android.ui.components.PrimaryButton
import io.hyeok.openlens.android.ui.components.RowIconBadge
import io.hyeok.openlens.android.ui.components.SecondaryButton
import io.hyeok.openlens.android.ui.components.tactileClickable
import io.hyeok.openlens.android.ui.icons.OpenLensIcons
import io.hyeok.openlens.android.ui.theme.LocalOpenLensColors

const val AI_STUDIO_KEY_URL = "https://aistudio.google.com/apikey"

data class OnboardingUiState(
    val hasPermissions: Boolean,
    val connected: Boolean,
    val connecting: Boolean,
    val savedMac: String,
    val savedName: String,
    val bondedDevices: List<ScannedGlass>,
    val scannedDevices: List<ScannedGlass>,
    val isScanning: Boolean,
    val hasApiKey: Boolean,
    val hasAutoTicketProvider: Boolean,
)

@Composable
fun OnboardingScreen(
    ui: OnboardingUiState,
    onRequestPermissions: () -> Unit,
    onSelectDevice: (ScannedGlass) -> Unit,
    onToggleScan: () -> Unit,
    onSaveApiKey: (String) -> Unit,
    onFinish: () -> Unit,
    onSkip: () -> Unit,
) {
    val c = LocalOpenLensColors.current
    var step by remember {
        mutableIntStateOf(
            when {
                ui.savedMac.isBlank() -> 0
                !ui.hasApiKey -> 1
                else -> 2
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.groupedBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (step > 0) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { step-- }
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = OpenLensIcons.ChevronLeft,
                        contentDescription = stringResource(R.string.action_back),
                        tint = c.labelSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.action_back),
                        style = MaterialTheme.typography.labelLarge,
                        color = c.labelSecondary,
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(48.dp))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(3) { idx ->
                    Box(
                        modifier = Modifier
                            .height(5.dp)
                            .width(if (idx == step) 28.dp else 10.dp)
                            .clip(CircleShape)
                            .background(if (idx <= step) c.tintBlue else c.separator),
                    )
                }
            }

            Text(
                text = stringResource(R.string.action_skip),
                style = MaterialTheme.typography.labelLarge,
                color = c.labelSecondary,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onSkip)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        AnimatedContent(
            targetState = step,
            modifier = Modifier.weight(1f),
            transitionSpec = {
                val forward = targetState > initialState
                (fadeIn() + slideInHorizontally(
                    animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
                ) { if (forward) it / 5 else -it / 5 }) togetherWith
                    (fadeOut() + slideOutHorizontally { if (forward) -it / 6 else it / 6 })
            },
            label = "onboarding_step",
        ) { current ->
            when (current) {
                0 -> StepConnectGlasses(
                    ui = ui,
                    onRequestPermissions = onRequestPermissions,
                    onSelectDevice = onSelectDevice,
                    onToggleScan = onToggleScan,
                    onNext = { step = 1 },
                )
                1 -> StepApiKey(
                    hasApiKey = ui.hasApiKey,
                    onSaveApiKey = onSaveApiKey,
                    onNext = { step = 2 },
                )
                else -> StepQuickGuide(
                    hasAutoTicketProvider = ui.hasAutoTicketProvider,
                    onFinish = onFinish,
                )
            }
        }
    }
}

@Composable
private fun StepHeader(
    badge: String,
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    title: String,
    subtitle: String,
) {
    val c = LocalOpenLensColors.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(iconBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(24.dp),
                )
            }
            Text(
                text = badge,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = iconTint,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(iconBg)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.headlineLarge,
            color = c.labelPrimary,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = c.labelSecondary,
        )
    }
}

@Composable
private fun StepConnectGlasses(
    ui: OnboardingUiState,
    onRequestPermissions: () -> Unit,
    onSelectDevice: (ScannedGlass) -> Unit,
    onToggleScan: () -> Unit,
    onNext: () -> Unit,
) {
    val c = LocalOpenLensColors.current
    val context = LocalContext.current

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            StepHeader(
                badge = stringResource(R.string.ob_step1_badge),
                icon = OpenLensIcons.Glasses,
                iconTint = c.tintBlue,
                iconBg = c.tintBlueSoft,
                title = stringResource(R.string.ob_step1_title),
                subtitle = stringResource(R.string.ob_step1_sub),
            )

            if (!ui.hasPermissions) {
                IosGroupedSection {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.ob_perm_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = c.labelPrimary,
                        )
                        Text(
                            text = stringResource(R.string.ob_perm_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.labelSecondary,
                        )
                        PrimaryButton(
                            text = stringResource(R.string.ob_perm_cta),
                            onClick = onRequestPermissions,
                        )
                    }
                }
            }

            IosGroupedSection(
                header = if (ui.bondedDevices.isNotEmpty()) {
                    stringResource(R.string.ob_paired_header)
                } else {
                    stringResource(R.string.ob_find_header)
                },
            ) {
                if (ui.bondedDevices.isEmpty() && ui.scannedDevices.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.ob_no_devices_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = c.labelPrimary,
                        )
                        Text(
                            text = stringResource(R.string.ob_no_devices_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.labelSecondary,
                        )
                    }
                } else {
                    val combined = orderDevicesForPicker(ui.bondedDevices, ui.scannedDevices, ui.savedMac)
                    val defaultName = stringResource(R.string.ob_device_default_name)
                    combined.forEachIndexed { idx, device ->
                        val isSelected = device.mac.equals(ui.savedMac, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectDevice(device) }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RowIconBadge(
                                icon = OpenLensIcons.Glasses,
                                tint = if (isSelected) c.tintGreen else c.tintBlue,
                                background = if (isSelected) c.tintGreenSoft else c.tintBlueSoft,
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = device.name.ifBlank { defaultName },
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = c.labelPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = when {
                                        isSelected && ui.connected -> stringResource(R.string.ob_device_connected)
                                        isSelected && ui.connecting -> stringResource(R.string.ob_device_connecting)
                                        isSelected -> stringResource(R.string.ob_device_selected)
                                        else -> stringResource(R.string.ob_device_tap_select)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isSelected) c.tintGreen else c.labelSecondary,
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = OpenLensIcons.Check,
                                    contentDescription = stringResource(R.string.ob_device_selected),
                                    tint = c.tintGreen,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        if (idx < combined.lastIndex) IosDivider(indentStart = true)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SecondaryButton(
                    text = if (ui.isScanning) stringResource(R.string.ob_scan_stop) else stringResource(R.string.ob_scan_start),
                    leadingIcon = OpenLensIcons.Search,
                    onClick = onToggleScan,
                    modifier = Modifier.weight(1f),
                )
                SecondaryButton(
                    text = stringResource(R.string.ob_bt_settings),
                    leadingIcon = OpenLensIcons.Bluetooth,
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        PrimaryButton(
            text = if (ui.savedMac.isNotBlank()) stringResource(R.string.ob_next) else stringResource(R.string.ob_pick_later),
            onClick = onNext,
        )
    }
}

@Composable
private fun StepApiKey(
    hasApiKey: Boolean,
    onSaveApiKey: (String) -> Unit,
    onNext: () -> Unit,
) {
    val c = LocalOpenLensColors.current
    val context = LocalContext.current
    var inputKey by remember { mutableStateOf("") }
    var pasteNotice by remember { mutableStateOf<String?>(null) }

    val trimmed = inputKey.trim()
    val looksValid = trimmed.startsWith("AIza") && trimmed.length >= 25
    val pasteOkMsg = stringResource(R.string.ob_paste_ok)
    val pasteCheckMsg = stringResource(R.string.ob_paste_check)
    val pasteEmptyMsg = stringResource(R.string.ob_paste_empty)

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            StepHeader(
                badge = stringResource(R.string.ob_step2_badge),
                icon = OpenLensIcons.Key,
                iconTint = c.tintBlue,
                iconBg = c.tintBlueSoft,
                title = stringResource(R.string.ob_step2_title),
                subtitle = stringResource(R.string.ob_step2_sub),
            )

            IosGroupedSection {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    NumberedHint(1, stringResource(R.string.ob_key_step1))
                    NumberedHint(2, stringResource(R.string.ob_key_step2))
                    NumberedHint(3, stringResource(R.string.ob_key_step3))

                    Spacer(modifier = Modifier.height(2.dp))

                    SecondaryButton(
                        text = stringResource(R.string.ob_get_key_cta),
                        leadingIcon = OpenLensIcons.ExternalLink,
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AI_STUDIO_KEY_URL)))
                            }
                        },
                    )
                }
            }

            IosGroupedSection {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (hasApiKey) stringResource(R.string.ob_key_label_saved) else stringResource(R.string.ob_key_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (hasApiKey) c.tintGreen else c.labelPrimary,
                        )
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(c.tintBlueSoft)
                                .tactileClickable {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                    if (clip.isNotBlank()) {
                                        inputKey = clip
                                        pasteNotice = if (clip.startsWith("AIza")) pasteOkMsg else pasteCheckMsg
                                    } else {
                                        pasteNotice = pasteEmptyMsg
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = OpenLensIcons.Paste,
                                contentDescription = null,
                                tint = c.tintBlue,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = stringResource(R.string.action_paste),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = c.tintBlue,
                            )
                        }
                    }

                    OutlinedTextField(
                        value = inputKey,
                        onValueChange = {
                            inputKey = it
                            pasteNotice = null
                        },
                        placeholder = {
                            Text(
                                if (hasApiKey) stringResource(R.string.ob_key_placeholder_saved) else stringResource(R.string.ob_key_placeholder),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = c.tintBlue,
                            unfocusedBorderColor = c.separator,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    val hint = when {
                        pasteNotice != null -> pasteNotice
                        trimmed.isNotEmpty() && !looksValid -> stringResource(R.string.ob_key_hint_format)
                        looksValid -> stringResource(R.string.ob_key_hint_valid)
                        hasApiKey -> stringResource(R.string.ob_key_hint_saved)
                        else -> null
                    }
                    if (hint != null) {
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                looksValid || hasApiKey -> c.tintGreen
                                trimmed.isNotEmpty() -> c.tintOrange
                                else -> c.labelSecondary
                            },
                        )
                    }
                }
            }

            IosGroupedSection {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    RowIconBadge(
                        icon = OpenLensIcons.Shield,
                        tint = c.labelSecondary,
                        background = c.pillBackground,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.privacy_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = c.labelPrimary,
                        )
                        Text(
                            text = stringResource(R.string.privacy_intro) + "\n" + stringResource(R.string.privacy_bullets),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.labelSecondary,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        PrimaryButton(
            text = when {
                trimmed.isNotEmpty() -> stringResource(R.string.ob_save_next)
                hasApiKey -> stringResource(R.string.ob_next)
                else -> stringResource(R.string.ob_key_later)
            },
            onClick = {
                if (trimmed.isNotEmpty()) onSaveApiKey(trimmed)
                onNext()
            },
        )
    }
}

@Composable
private fun StepQuickGuide(
    hasAutoTicketProvider: Boolean,
    onFinish: () -> Unit,
) {
    val c = LocalOpenLensColors.current
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            StepHeader(
                badge = stringResource(R.string.ob_step3_badge),
                icon = OpenLensIcons.Mic,
                iconTint = c.tintGreen,
                iconBg = c.tintGreenSoft,
                title = stringResource(R.string.ob_step3_title),
                subtitle = stringResource(R.string.ob_step3_sub),
            )

            IosGroupedSection {
                GuideFeatureRow(
                    icon = OpenLensIcons.TouchButton,
                    tint = c.tintBlue,
                    bg = c.tintBlueSoft,
                    title = stringResource(R.string.ob_guide_btn1_title),
                    desc = stringResource(R.string.ob_guide_btn1_desc),
                )
                IosDivider(indentStart = true)
                GuideFeatureRow(
                    icon = OpenLensIcons.Camera,
                    tint = c.tintGreen,
                    bg = c.tintGreenSoft,
                    title = stringResource(R.string.ob_guide_btn2_title),
                    desc = stringResource(R.string.ob_guide_btn2_desc),
                )
                IosDivider(indentStart = true)
                GuideFeatureRow(
                    icon = OpenLensIcons.Globe,
                    tint = c.tintOrange,
                    bg = c.tintOrangeSoft,
                    title = stringResource(R.string.ob_guide_voice_title),
                    desc = stringResource(R.string.ob_guide_voice_desc),
                )
            }

            if (!hasAutoTicketProvider) {
                IosGroupedSection {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        RowIconBadge(
                            icon = OpenLensIcons.Shield,
                            tint = c.tintOrange,
                            background = c.tintOrangeSoft,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.ob_unlock_note_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = c.labelPrimary,
                            )
                            Text(
                                text = stringResource(R.string.ob_unlock_note_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.labelSecondary,
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        PrimaryButton(
            text = stringResource(R.string.ob_finish_cta),
            onClick = onFinish,
        )
    }
}

@Composable
private fun NumberedHint(number: Int, text: String) {
    val c = LocalOpenLensColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(c.tintBlueSoft),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = number.toString(),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = c.tintBlue,
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = c.labelPrimary,
        )
    }
}

@Composable
private fun GuideFeatureRow(
    icon: ImageVector,
    tint: Color,
    bg: Color,
    title: String,
    desc: String,
) {
    val c = LocalOpenLensColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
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
                text = desc,
                style = MaterialTheme.typography.bodySmall,
                color = c.labelSecondary,
            )
        }
    }
}
