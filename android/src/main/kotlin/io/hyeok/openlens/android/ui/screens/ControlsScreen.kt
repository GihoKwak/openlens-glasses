package io.hyeok.openlens.android.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.BuildConfig
import io.hyeok.openlens.R
import io.hyeok.openlens.android.ble.ScannedGlass
import io.hyeok.openlens.android.ble.orderDevicesForPicker
import io.hyeok.openlens.android.data.SecurePreferences
import io.hyeok.openlens.android.ui.components.IosActionRow
import io.hyeok.openlens.android.ui.components.IosDivider
import io.hyeok.openlens.android.ui.components.IosGroupedSection
import io.hyeok.openlens.android.ui.components.IosToggleRow
import io.hyeok.openlens.android.ui.components.OPENLENS_GITHUB_URL
import io.hyeok.openlens.android.ui.components.PrimaryButton
import io.hyeok.openlens.android.ui.components.RowIconBadge
import io.hyeok.openlens.android.ui.components.SecondaryButton
import io.hyeok.openlens.android.ui.components.tactileClickable
import io.hyeok.openlens.android.ui.icons.OpenLensIcons
import io.hyeok.openlens.android.ui.theme.LocalOpenLensColors

data class ControlsUiState(
    val connected: Boolean = false,
    val savedMac: String = "",
    val savedName: String = "",
    val bondedDevices: List<ScannedGlass> = emptyList(),
    val scannedDevices: List<ScannedGlass> = emptyList(),
    val isScanning: Boolean = false,
    val wakeWordEnabled: Boolean = true,
    val quietMode: Boolean = false,
    val autoWakeOnConnect: Boolean = true,
    val hasApiKey: Boolean = false,
    val hasManualTicket: Boolean = false,
    val hasAutoTicketProvider: Boolean = false,
    val liveModelId: String = SecurePreferences.DEFAULT_LIVE_MODEL,
    val translateModelId: String = SecurePreferences.DEFAULT_TRANSLATE_MODEL,
    val voiceName: String = "Puck",
    val translateLang: String = "ko",
    val remapSingleIdle: String = "START_VOICE_LIVE",
    val remapSingleActive: String = "STOP_SESSION",
    val remapDouble: String = "CAPTURE_SNAPSHOT_AND_ASK",
    val remapWakeWord: String = "START_VOICE_LIVE",
    val authStatusText: String = "",
    val liveGoogleSearch: Boolean = true,
    val liveThinkingLevel: String = SecurePreferences.DEFAULT_THINKING_LEVEL,
    val liveProactiveVideo: Boolean = true,
    val echoSuppressionEnabled: Boolean = true,
    val liveVisionGlassesMic: Boolean = false,
    val answerDetail: String = "normal",
    val speechPace: String = "fast",
    val snapshotRetentionDays: Int = 7,
    val persistentNotifHidden: Boolean = false,
    val autoCheckUpdates: Boolean = true,
    val updateChecking: Boolean = false,
    val apiTestRunning: Boolean = false,
    val apiTestReport: String? = null,
)

private enum class SettingsSubPage { MAIN, BUTTONS, ADVANCED }

private val VOICE_RES = listOf(
    Triple("Puck", R.string.voice_puck_title, R.string.voice_puck_desc),
    Triple("Kore", R.string.voice_kore_title, R.string.voice_kore_desc),
    Triple("Aoede", R.string.voice_aoede_title, R.string.voice_aoede_desc),
    Triple("Charon", R.string.voice_charon_title, R.string.voice_charon_desc),
    Triple("Fenrir", R.string.voice_fenrir_title, R.string.voice_fenrir_desc),
)

private val LANG_RES = listOf(
    "ko" to R.string.lang_ko,
    "en" to R.string.lang_en,
    "ja" to R.string.lang_ja,
    "zh" to R.string.lang_zh,
    "es" to R.string.lang_es,
    "fr" to R.string.lang_fr,
)

private val REMAP_RES = listOf(
    "START_VOICE_LIVE" to R.string.remap_start_voice,
    "STOP_SESSION" to R.string.remap_stop_session,
    "STOP_OR_INTERRUPT" to R.string.remap_stop_or_interrupt,
    "CAPTURE_SNAPSHOT_AND_ASK" to R.string.remap_snap_ask,
    "CAPTURE_SNAPSHOT_DESCRIBE" to R.string.remap_snap_describe,
    "TOGGLE_TRANSLATE" to R.string.remap_toggle_translate,
    "TOGGLE_LIVE_VISION" to R.string.remap_toggle_vision,
    "SAVE_SNAPSHOT_NOTE" to R.string.remap_save_note,
)

@Composable
private fun voiceLabel(id: String): String {
    val res = VOICE_RES.firstOrNull { it.first.equals(id, ignoreCase = true) }?.second
    return if (res != null) stringResource(res) else id
}

@Composable
private fun langLabel(code: String): String {
    val res = LANG_RES.firstOrNull { it.first.equals(code, ignoreCase = true) }?.second
    return if (res != null) stringResource(res) else code
}

@Composable
private fun remapLabel(key: String): String {
    val res = REMAP_RES.firstOrNull { it.first == key }?.second
    return if (res != null) stringResource(res) else key
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ControlsScreen(
    ui: ControlsUiState,
    onSelectDevice: (ScannedGlass) -> Unit,
    onToggleScan: () -> Unit,
    onDisconnect: () -> Unit,
    onRegisterCompanion: () -> Unit,
    onAuthenticateNow: () -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onToggleQuietMode: (Boolean) -> Unit,
    onToggleAutoWake: (Boolean) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onSaveTicket: (String) -> Unit,
    onSaveModels: (live: String, translate: String, voice: String, lang: String) -> Unit,
    onChangeRemap: (slot: String, actionKey: String) -> Unit,
    onOpenSetupGuide: () -> Unit = {},
    onRunApiTest: () -> Unit = {},
    onDismissApiTest: () -> Unit = {},
    onToggleGoogleSearch: (Boolean) -> Unit = {},
    onToggleThinkingLevel: () -> Unit = {},
    onToggleProactiveVideo: (Boolean) -> Unit = {},
    onToggleEchoSuppression: (Boolean) -> Unit = {},
    onToggleLiveVisionGlassesMic: (Boolean) -> Unit = {},
    onCycleAnswerDetail: () -> Unit = {},
    onCycleSpeechPace: () -> Unit = {},
    onCycleSnapshotRetention: () -> Unit = {},
    onOpenNotificationSettings: () -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onToggleAutoCheckUpdates: (Boolean) -> Unit = {},
) {
    val c = LocalOpenLensColors.current
    val context = LocalContext.current

    var subPage by remember { mutableStateOf(SettingsSubPage.MAIN) }
    var showDeviceSheet by remember { mutableStateOf(false) }
    var showApiKeySheet by remember { mutableStateOf(false) }
    var showVoiceSheet by remember { mutableStateOf(false) }
    var showLangSheet by remember { mutableStateOf(false) }
    var showTicketSheet by remember { mutableStateOf(false) }
    var showModelDialog by remember { mutableStateOf(false) }
    var remapPickerSlot by remember { mutableStateOf<Pair<String, String>?>(null) }

    when (subPage) {
        SettingsSubPage.BUTTONS -> {
            val sIdleTitle = stringResource(R.string.slot_single_idle)
            val sActiveTitle = stringResource(R.string.slot_single_active)
            val sDoubleTitle = stringResource(R.string.slot_double)
            val sWakeTitle = stringResource(R.string.slot_wake)
            SubPageContainer(
                title = stringResource(R.string.settings_buttons),
                onBack = { subPage = SettingsSubPage.MAIN },
            ) {
                IosGroupedSection(
                    header = stringResource(R.string.sub_buttons_header),
                    footer = stringResource(R.string.sub_buttons_footer),
                ) {
                    IosActionRow(
                        title = sIdleTitle,
                        subtitle = stringResource(R.string.slot_single_idle_sub),
                        trailingValue = remapLabel(ui.remapSingleIdle),
                        trailingColor = c.tintBlue,
                        showChevron = true,
                        onClick = { remapPickerSlot = "single_idle" to sIdleTitle },
                    )
                    IosDivider()
                    IosActionRow(
                        title = sActiveTitle,
                        subtitle = stringResource(R.string.slot_single_active_sub),
                        trailingValue = remapLabel(ui.remapSingleActive),
                        trailingColor = c.tintBlue,
                        showChevron = true,
                        onClick = { remapPickerSlot = "single_active" to sActiveTitle },
                    )
                    IosDivider()
                    IosActionRow(
                        title = sDoubleTitle,
                        subtitle = stringResource(R.string.slot_double_sub),
                        trailingValue = remapLabel(ui.remapDouble),
                        trailingColor = c.tintBlue,
                        showChevron = true,
                        onClick = { remapPickerSlot = "double" to sDoubleTitle },
                    )
                    IosDivider()
                    IosActionRow(
                        title = sWakeTitle,
                        subtitle = stringResource(R.string.slot_wake_sub),
                        trailingValue = remapLabel(ui.remapWakeWord),
                        trailingColor = c.tintBlue,
                        showChevron = true,
                        onClick = { remapPickerSlot = "wake" to sWakeTitle },
                    )
                }
            }
        }

        SettingsSubPage.ADVANCED -> {
            SubPageContainer(
                title = stringResource(R.string.settings_advanced),
                onBack = { subPage = SettingsSubPage.MAIN },
            ) {
                IosGroupedSection(header = stringResource(R.string.adv_sec_ai)) {
                    IosActionRow(
                        title = stringResource(R.string.adv_selftest),
                        subtitle = if (ui.apiTestRunning) stringResource(R.string.adv_selftest_running)
                        else stringResource(R.string.adv_selftest_sub),
                        trailingValue = if (ui.apiTestRunning) stringResource(R.string.adv_selftest_btn_running) else stringResource(R.string.adv_selftest_btn_run),
                        trailingColor = c.tintBlue,
                        onClick = { if (!ui.apiTestRunning) onRunApiTest() },
                    )
                    IosDivider()
                    IosToggleRow(
                        title = stringResource(R.string.adv_search),
                        subtitle = stringResource(R.string.adv_search_sub),
                        checked = ui.liveGoogleSearch,
                        onCheckedChange = onToggleGoogleSearch,
                    )
                    IosDivider()
                    IosActionRow(
                        title = stringResource(R.string.adv_thinking),
                        subtitle = stringResource(R.string.adv_thinking_sub),
                        trailingValue = if (ui.liveThinkingLevel.equals("LOW", ignoreCase = true)) {
                            stringResource(R.string.adv_thinking_low)
                        } else {
                            stringResource(R.string.adv_thinking_off)
                        },
                        trailingColor = c.tintBlue,
                        onClick = onToggleThinkingLevel,
                    )
                    IosDivider()
                    IosToggleRow(
                        title = stringResource(R.string.adv_auto_update),
                        subtitle = stringResource(R.string.adv_auto_update_sub),
                        checked = ui.autoCheckUpdates,
                        onCheckedChange = onToggleAutoCheckUpdates,
                    )
                    IosDivider()
                    IosToggleRow(
                        title = stringResource(R.string.adv_proactive),
                        subtitle = stringResource(R.string.adv_proactive_sub),
                        checked = ui.liveProactiveVideo,
                        onCheckedChange = onToggleProactiveVideo,
                    )
                    IosDivider()
                    IosToggleRow(
                        title = stringResource(R.string.adv_echo),
                        subtitle = stringResource(R.string.adv_echo_sub),
                        checked = ui.echoSuppressionEnabled,
                        onCheckedChange = onToggleEchoSuppression,
                    )
                    IosDivider()
                    IosToggleRow(
                        title = stringResource(R.string.adv_vision_mic),
                        subtitle = stringResource(R.string.adv_vision_mic_sub),
                        checked = ui.liveVisionGlassesMic,
                        onCheckedChange = onToggleLiveVisionGlassesMic,
                    )
                    IosDivider()
                    IosActionRow(
                        title = stringResource(R.string.adv_retention),
                        subtitle = stringResource(R.string.adv_retention_sub),
                        trailingValue = if (ui.snapshotRetentionDays <= 0) {
                            stringResource(R.string.adv_retention_never)
                        } else {
                            stringResource(R.string.adv_retention_days, ui.snapshotRetentionDays)
                        },
                        trailingColor = c.tintBlue,
                        onClick = onCycleSnapshotRetention,
                    )
                    IosDivider()
                    IosActionRow(
                        title = stringResource(R.string.adv_models),
                        subtitle = "${ui.liveModelId} · ${ui.translateModelId}",
                        trailingValue = stringResource(R.string.action_change),
                        trailingColor = c.tintBlue,
                        showChevron = true,
                        onClick = { showModelDialog = true },
                    )
                }

                IosGroupedSection(
                    header = stringResource(R.string.adv_sec_auth),
                    footer = stringResource(R.string.adv_auth_footer),
                ) {
                    IosActionRow(
                        title = stringResource(R.string.adv_partner_key),
                        subtitle = ui.authStatusText.ifBlank { stringResource(R.string.svc_auth_waiting) },
                        trailingValue = when {
                            ui.hasAutoTicketProvider -> stringResource(R.string.adv_partner_auto)
                            ui.hasManualTicket -> stringResource(R.string.settings_saved_badge)
                            else -> stringResource(R.string.action_input)
                        },
                        trailingColor = if (ui.hasAutoTicketProvider || ui.hasManualTicket) c.tintGreen else c.labelSecondary,
                        showChevron = true,
                        onClick = { showTicketSheet = true },
                    )
                    if (ui.connected) {
                        IosDivider()
                        IosActionRow(
                            title = stringResource(R.string.adv_recheck),
                            subtitle = stringResource(R.string.adv_recheck_sub),
                            trailingValue = stringResource(R.string.action_confirm),
                            trailingColor = c.tintBlue,
                            onClick = onAuthenticateNow,
                        )
                    }
                }
            }
        }

        SettingsSubPage.MAIN -> {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                IosGroupedSection(header = stringResource(R.string.settings_sec_glasses)) {
                    IosActionRow(
                        leadingIcon = OpenLensIcons.Glasses,
                        leadingTint = if (ui.connected) c.tintGreen else c.tintBlue,
                        leadingBackground = if (ui.connected) c.tintGreenSoft else c.tintBlueSoft,
                        title = if (ui.savedMac.isBlank()) stringResource(R.string.settings_pick_glasses) else ui.savedName.ifBlank { stringResource(R.string.ob_device_default_name) },
                        subtitle = when {
                            ui.savedMac.isBlank() -> stringResource(R.string.settings_pick_glasses_sub)
                            ui.connected -> stringResource(R.string.settings_connected_sub)
                            else -> stringResource(R.string.settings_standby_sub)
                        },
                        trailingValue = if (ui.connected) stringResource(R.string.settings_connected_badge) else stringResource(R.string.action_select),
                        trailingColor = if (ui.connected) c.tintGreen else c.tintBlue,
                        showChevron = true,
                        onClick = { showDeviceSheet = true },
                    )
                    IosDivider(indentStart = true)
                    IosToggleRow(
                        leadingIcon = OpenLensIcons.Bluetooth,
                        leadingTint = c.tintBlue,
                        leadingBackground = c.tintBlueSoft,
                        title = stringResource(R.string.settings_auto_connect),
                        subtitle = stringResource(R.string.settings_auto_connect_sub),
                        checked = ui.autoWakeOnConnect,
                        onCheckedChange = onToggleAutoWake,
                    )
                    IosDivider(indentStart = true)
                    IosActionRow(
                        leadingIcon = OpenLensIcons.Shield,
                        leadingTint = c.tintBlue,
                        leadingBackground = c.tintBlueSoft,
                        title = stringResource(R.string.settings_companion_title),
                        subtitle = stringResource(R.string.settings_companion_sub),
                        trailingValue = stringResource(R.string.action_setup),
                        trailingColor = c.tintBlue,
                        showChevron = true,
                        onClick = onRegisterCompanion,
                    )
                }

                IosGroupedSection(header = stringResource(R.string.settings_sec_ai)) {
                    IosActionRow(
                        leadingIcon = OpenLensIcons.Key,
                        leadingTint = if (ui.hasApiKey) c.tintGreen else c.tintOrange,
                        leadingBackground = if (ui.hasApiKey) c.tintGreenSoft else c.tintOrangeSoft,
                        title = stringResource(R.string.settings_api_key),
                        subtitle = if (ui.hasApiKey) stringResource(R.string.settings_api_key_saved) else stringResource(R.string.settings_api_key_missing),
                        trailingValue = if (ui.hasApiKey) stringResource(R.string.settings_saved_badge) else stringResource(R.string.action_input),
                        trailingColor = if (ui.hasApiKey) c.tintGreen else c.tintOrange,
                        showChevron = true,
                        onClick = { showApiKeySheet = true },
                    )
                    IosDivider(indentStart = true)
                    IosActionRow(
                        leadingIcon = OpenLensIcons.Volume,
                        leadingTint = c.tintBlue,
                        leadingBackground = c.tintBlueSoft,
                        title = stringResource(R.string.settings_voice),
                        subtitle = stringResource(R.string.settings_voice_sub),
                        trailingValue = voiceLabel(ui.voiceName),
                        trailingColor = c.labelSecondary,
                        showChevron = true,
                        onClick = { showVoiceSheet = true },
                    )
                    IosDivider(indentStart = true)
                    IosActionRow(
                        leadingIcon = OpenLensIcons.Globe,
                        leadingTint = c.tintGreen,
                        leadingBackground = c.tintGreenSoft,
                        title = stringResource(R.string.settings_translate_lang),
                        subtitle = stringResource(R.string.settings_translate_lang_sub),
                        trailingValue = langLabel(ui.translateLang),
                        trailingColor = c.labelSecondary,
                        showChevron = true,
                        onClick = { showLangSheet = true },
                    )
                    IosDivider(indentStart = true)
                    IosActionRow(
                        title = stringResource(R.string.settings_answer_len),
                        subtitle = stringResource(R.string.settings_next_session_sub),
                        trailingValue = when (ui.answerDetail) {
                            "brief" -> stringResource(R.string.settings_len_brief)
                            "detailed" -> stringResource(R.string.settings_len_detailed)
                            else -> stringResource(R.string.settings_len_normal)
                        },
                        trailingColor = c.tintBlue,
                        onClick = onCycleAnswerDetail,
                    )
                    IosDivider()
                    IosActionRow(
                        title = stringResource(R.string.settings_speech_pace),
                        subtitle = stringResource(R.string.settings_next_session_sub),
                        trailingValue = when (ui.speechPace) {
                            "normal" -> stringResource(R.string.settings_pace_normal)
                            "very_fast" -> stringResource(R.string.settings_pace_very_fast)
                            else -> stringResource(R.string.settings_pace_fast)
                        },
                        trailingColor = c.tintBlue,
                        onClick = onCycleSpeechPace,
                    )
                }

                IosGroupedSection(header = stringResource(R.string.settings_sec_comfort)) {
                    IosToggleRow(
                        leadingIcon = OpenLensIcons.Moon,
                        leadingTint = c.labelSecondary,
                        leadingBackground = c.pillBackground,
                        title = stringResource(R.string.settings_quiet),
                        subtitle = stringResource(R.string.settings_quiet_sub),
                        checked = ui.quietMode,
                        onCheckedChange = onToggleQuietMode,
                    )
                    IosDivider(indentStart = true)
                    IosToggleRow(
                        leadingIcon = OpenLensIcons.Mic,
                        leadingTint = c.tintBlue,
                        leadingBackground = c.tintBlueSoft,
                        title = stringResource(R.string.settings_wakeword),
                        subtitle = stringResource(R.string.settings_wakeword_sub),
                        checked = ui.wakeWordEnabled,
                        onCheckedChange = onToggleWakeWord,
                    )
                    IosDivider(indentStart = true)
                    IosActionRow(
                        leadingIcon = OpenLensIcons.TouchButton,
                        leadingTint = c.tintBlue,
                        leadingBackground = c.tintBlueSoft,
                        title = stringResource(R.string.settings_buttons),
                        subtitle = stringResource(R.string.settings_buttons_sub),
                        showChevron = true,
                        onClick = { subPage = SettingsSubPage.BUTTONS },
                    )
                    IosDivider(indentStart = true)
                    IosActionRow(
                        leadingIcon = OpenLensIcons.Shield,
                        leadingTint = if (ui.persistentNotifHidden) c.tintGreen else c.tintOrange,
                        leadingBackground = if (ui.persistentNotifHidden) c.tintGreenSoft else c.tintOrangeSoft,
                        title = stringResource(R.string.settings_hide_notif),
                        subtitle = stringResource(R.string.settings_hide_notif_sub),
                        trailingValue = stringResource(
                            if (ui.persistentNotifHidden) R.string.settings_hide_notif_hidden else R.string.settings_hide_notif_visible
                        ),
                        trailingColor = if (ui.persistentNotifHidden) c.tintGreen else c.tintBlue,
                        showChevron = true,
                        onClick = onOpenNotificationSettings,
                    )
                }

                IosGroupedSection(header = stringResource(R.string.settings_sec_more)) {
                    IosActionRow(
                        leadingIcon = OpenLensIcons.Download,
                        leadingTint = c.tintBlue,
                        leadingBackground = c.tintBlueSoft,
                        title = stringResource(R.string.settings_check_update),
                        subtitle = if (ui.updateChecking) {
                            stringResource(R.string.settings_check_update_checking)
                        } else {
                            stringResource(R.string.settings_check_update_sub, BuildConfig.VERSION_NAME)
                        },
                        trailingValue = stringResource(
                            if (ui.updateChecking) R.string.settings_check_update_checking else R.string.settings_check_update_btn
                        ),
                        trailingColor = c.tintBlue,
                        onClick = { if (!ui.updateChecking) onCheckForUpdates() },
                    )
                    IosDivider(indentStart = true)
                    IosActionRow(
                        leadingIcon = OpenLensIcons.Help,
                        leadingTint = c.tintBlue,
                        leadingBackground = c.tintBlueSoft,
                        title = stringResource(R.string.settings_replay_guide),
                        subtitle = stringResource(R.string.settings_replay_guide_sub),
                        showChevron = true,
                        onClick = onOpenSetupGuide,
                    )
                    IosDivider(indentStart = true)
                    IosActionRow(
                        leadingIcon = OpenLensIcons.Star,
                        leadingTint = c.tintOrange,
                        leadingBackground = c.tintOrangeSoft,
                        title = stringResource(R.string.settings_github),
                        subtitle = stringResource(R.string.settings_github_sub),
                        showChevron = true,
                        onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(OPENLENS_GITHUB_URL))) }
                        },
                    )
                    IosDivider(indentStart = true)
                    IosActionRow(
                        leadingIcon = OpenLensIcons.Sliders,
                        leadingTint = c.labelSecondary,
                        leadingBackground = c.pillBackground,
                        title = stringResource(R.string.settings_advanced),
                        subtitle = stringResource(R.string.settings_advanced_sub),
                        showChevron = true,
                        onClick = { subPage = SettingsSubPage.ADVANCED },
                    )
                }

                IosGroupedSection(header = stringResource(R.string.privacy_title)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.privacy_intro),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.labelPrimary,
                        )
                        Text(
                            text = stringResource(R.string.privacy_bullets),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.labelSecondary,
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "OpenLens v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = c.labelSecondary,
                    )
                    Text(
                        text = stringResource(R.string.footer_developed_by),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.labelSecondary,
                    )
                    Text(
                        text = stringResource(R.string.footer_apache_license),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.labelTertiary,
                    )
                    Text(
                        text = stringResource(R.string.footer_independent),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.labelTertiary.copy(alpha = 0.85f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }

    // --- Bottom Sheets & Dialogs ---

    if (showDeviceSheet) {
        val defaultDeviceName = stringResource(R.string.ob_device_default_name)
        ModalBottomSheet(
            onDismissRequest = { showDeviceSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.cardSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(stringResource(R.string.sheet_pick_glasses_title), style = MaterialTheme.typography.titleLarge, color = c.labelPrimary)
                Text(
                    stringResource(R.string.sheet_pick_glasses_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.labelSecondary,
                )

                val allDevices = orderDevicesForPicker(ui.bondedDevices, ui.scannedDevices, ui.savedMac)
                if (allDevices.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(c.groupedBackground)
                            .padding(18.dp),
                    ) {
                        Text(
                            stringResource(R.string.sheet_pick_glasses_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.labelSecondary,
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(c.groupedBackground)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        allDevices.forEachIndexed { idx, d ->
                            val selected = d.mac.equals(ui.savedMac, ignoreCase = true)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSelectDevice(d)
                                        showDeviceSheet = false
                                    }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RowIconBadge(
                                    icon = OpenLensIcons.Glasses,
                                    tint = if (selected) c.tintGreen else c.tintBlue,
                                    background = if (selected) c.tintGreenSoft else c.tintBlueSoft,
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        d.name.ifBlank { defaultDeviceName },
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = c.labelPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        if (selected && ui.connected) stringResource(R.string.settings_connected_sub) else stringResource(R.string.ob_device_tap_select),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (selected && ui.connected) c.tintGreen else c.labelSecondary,
                                    )
                                }
                                if (selected) {
                                    Icon(OpenLensIcons.Check, null, tint = c.tintGreen, modifier = Modifier.size(18.dp))
                                }
                            }
                            if (idx < allDevices.lastIndex) IosDivider(indentStart = true)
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
                            runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }

                if (ui.connected) {
                    SecondaryButton(
                        text = stringResource(R.string.sheet_disconnect),
                        onClick = {
                            onDisconnect()
                            showDeviceSheet = false
                        },
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    if (showApiKeySheet) {
        var keyText by remember { mutableStateOf("") }
        var helperMsg by remember { mutableStateOf<String?>(null) }
        val pastedMsg = stringResource(R.string.ob_paste_ok)
        val emptyMsg = stringResource(R.string.ob_paste_empty)
        ModalBottomSheet(
            onDismissRequest = { showApiKeySheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.cardSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(stringResource(R.string.settings_api_key), style = MaterialTheme.typography.titleLarge, color = c.labelPrimary)
                Text(
                    stringResource(R.string.privacy_short_sheet),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.labelSecondary,
                )

                SecondaryButton(
                    text = stringResource(R.string.ob_get_key_cta),
                    leadingIcon = OpenLensIcons.ExternalLink,
                    onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AI_STUDIO_KEY_URL))) }
                    },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.ob_key_label), style = MaterialTheme.typography.titleSmall, color = c.labelPrimary)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(c.tintBlueSoft)
                            .tactileClickable {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                if (clip.isNotBlank()) {
                                    keyText = clip
                                    helperMsg = pastedMsg
                                } else {
                                    helperMsg = emptyMsg
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(OpenLensIcons.Paste, null, tint = c.tintBlue, modifier = Modifier.size(14.dp))
                        Text(stringResource(R.string.action_paste), style = MaterialTheme.typography.labelMedium, color = c.tintBlue)
                    }
                }

                OutlinedTextField(
                    value = keyText,
                    onValueChange = { keyText = it; helperMsg = null },
                    placeholder = { Text(stringResource(R.string.ob_key_placeholder), style = MaterialTheme.typography.bodySmall) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = c.tintBlue,
                        unfocusedBorderColor = c.separator,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (helperMsg != null) {
                    Text(helperMsg!!, style = MaterialTheme.typography.bodySmall, color = c.tintBlue)
                }

                PrimaryButton(
                    text = stringResource(R.string.action_save),
                    enabled = keyText.trim().isNotEmpty(),
                    onClick = {
                        onSaveApiKey(keyText.trim())
                        showApiKeySheet = false
                    },
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    if (showVoiceSheet) {
        ModalBottomSheet(
            onDismissRequest = { showVoiceSheet = false },
            containerColor = c.cardSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.sheet_voice_title), style = MaterialTheme.typography.titleLarge, color = c.labelPrimary)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.groupedBackground),
                ) {
                    VOICE_RES.forEachIndexed { idx, (id, titleRes, descRes) ->
                        val selected = ui.voiceName.equals(id, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSaveModels(ui.liveModelId, ui.translateModelId, id, ui.translateLang)
                                    showVoiceSheet = false
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(titleRes), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = c.labelPrimary)
                                Text("${stringResource(descRes)} · $id", style = MaterialTheme.typography.bodySmall, color = c.labelSecondary)
                            }
                            if (selected) {
                                Icon(OpenLensIcons.Check, null, tint = c.tintBlue, modifier = Modifier.size(20.dp))
                            }
                        }
                        if (idx < VOICE_RES.lastIndex) IosDivider()
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
    }

    if (showLangSheet) {
        ModalBottomSheet(
            onDismissRequest = { showLangSheet = false },
            containerColor = c.cardSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.sheet_lang_title), style = MaterialTheme.typography.titleLarge, color = c.labelPrimary)
                Text(stringResource(R.string.sheet_lang_sub), style = MaterialTheme.typography.bodySmall, color = c.labelSecondary)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.groupedBackground),
                ) {
                    LANG_RES.forEachIndexed { idx, (code, labelRes) ->
                        val selected = ui.translateLang.equals(code, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSaveModels(ui.liveModelId, ui.translateModelId, ui.voiceName, code)
                                    showLangSheet = false
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(stringResource(labelRes), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = c.labelPrimary)
                            if (selected) {
                                Icon(OpenLensIcons.Check, null, tint = c.tintBlue, modifier = Modifier.size(20.dp))
                            }
                        }
                        if (idx < LANG_RES.lastIndex) IosDivider()
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
    }

    remapPickerSlot?.let { (slotKey, slotTitle) ->
        val currentVal = when (slotKey) {
            "single_idle" -> ui.remapSingleIdle
            "single_active" -> ui.remapSingleActive
            "double" -> ui.remapDouble
            else -> ui.remapWakeWord
        }
        ModalBottomSheet(
            onDismissRequest = { remapPickerSlot = null },
            containerColor = c.cardSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(slotTitle, style = MaterialTheme.typography.titleLarge, color = c.labelPrimary)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.groupedBackground),
                ) {
                    REMAP_RES.forEachIndexed { idx, (actionKey, labelRes) ->
                        val selected = actionKey == currentVal
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onChangeRemap(slotKey, actionKey)
                                    remapPickerSlot = null
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(stringResource(labelRes), style = MaterialTheme.typography.bodyMedium, color = c.labelPrimary)
                            if (selected) {
                                Icon(OpenLensIcons.Check, null, tint = c.tintBlue, modifier = Modifier.size(20.dp))
                            }
                        }
                        if (idx < REMAP_RES.lastIndex) IosDivider()
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
    }

    if (showTicketSheet) {
        var text by remember { mutableStateOf("") }
        ModalBottomSheet(
            onDismissRequest = { showTicketSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.cardSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.sheet_ticket_title), style = MaterialTheme.typography.titleLarge, color = c.labelPrimary)
                Text(
                    stringResource(R.string.sheet_ticket_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.labelSecondary,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text(stringResource(R.string.sheet_ticket_placeholder)) },
                    minLines = 3,
                    maxLines = 5,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                PrimaryButton(
                    text = stringResource(R.string.action_save),
                    enabled = text.trim().isNotEmpty(),
                    onClick = {
                        onSaveTicket(text.trim())
                        showTicketSheet = false
                    },
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    ui.apiTestReport?.let { report ->
        AlertDialog(
            onDismissRequest = onDismissApiTest,
            title = { Text(stringResource(R.string.dialog_selftest_title)) },
            text = {
                Text(
                    report,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = onDismissApiTest) { Text(stringResource(R.string.action_close)) }
            },
            dismissButton = {
                TextButton(onClick = { onDismissApiTest(); onRunApiTest() }) { Text(stringResource(R.string.dialog_selftest_retry)) }
            },
        )
    }

    if (showModelDialog) {
        var live by remember { mutableStateOf(ui.liveModelId) }
        var trans by remember { mutableStateOf(ui.translateModelId) }
        AlertDialog(
            onDismissRequest = { showModelDialog = false },
            title = { Text(stringResource(R.string.dialog_models_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = live,
                        onValueChange = { live = it },
                        label = { Text(stringResource(R.string.dialog_models_live)) },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = trans,
                        onValueChange = { trans = it },
                        label = { Text(stringResource(R.string.dialog_models_trans)) },
                        singleLine = true,
                    )
                    TextButton(
                        onClick = {
                            live = SecurePreferences.DEFAULT_LIVE_MODEL
                            trans = SecurePreferences.DEFAULT_TRANSLATE_MODEL
                        },
                    ) {
                        Text(stringResource(R.string.dialog_models_reset))
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSaveModels(live.trim(), trans.trim(), ui.voiceName, ui.translateLang)
                        showModelDialog = false
                    },
                ) { Text(stringResource(R.string.action_apply)) }
            },
            dismissButton = {
                TextButton(onClick = { showModelDialog = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun SubPageContainer(
    title: String,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    val c = LocalOpenLensColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onBack)
                .padding(vertical = 4.dp, horizontal = 2.dp),
        ) {
            Icon(
                imageVector = OpenLensIcons.ChevronLeft,
                contentDescription = stringResource(R.string.action_back),
                tint = c.tintBlue,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(R.string.tab_settings),
                style = MaterialTheme.typography.labelLarge,
                color = c.tintBlue,
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = c.labelPrimary,
        )
        content()
        Spacer(modifier = Modifier.height(16.dp))
    }
}
