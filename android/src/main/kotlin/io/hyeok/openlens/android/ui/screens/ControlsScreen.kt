package io.hyeok.openlens.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.android.ble.ScannedGlass
import io.hyeok.openlens.android.ui.components.IosActionRow
import io.hyeok.openlens.android.ui.components.IosDivider
import io.hyeok.openlens.android.ui.components.IosGroupedSection
import io.hyeok.openlens.android.ui.components.IosToggleRow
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
    val liveModelId: String = "gemini-4-live",
    val translateModelId: String = "gemini-4-live-translate",
    val voiceName: String = "Puck",
    val translateLang: String = "ko",
    val haWebhookUrl: String = "",
    val remapSingleIdle: String = "START_VOICE_LIVE",
    val remapSingleActive: String = "STOP_SESSION",
    val remapDouble: String = "CAPTURE_SNAPSHOT_AND_ASK",
    val remapWakeWord: String = "START_VOICE_LIVE",
    val authStatusText: String = "미확인",
    val liveGoogleSearch: Boolean = true,
    val liveProactiveVideo: Boolean = true,
    val echoSuppressionEnabled: Boolean = true,
    val liveVisionGlassesMic: Boolean = false,
    val answerDetail: String = "normal",
    val speechPace: String = "fast",
    val snapshotRetentionDays: Int = 7,
    val apiTestRunning: Boolean = false,
    val apiTestReport: String? = null,
)

private val REMAP_CHOICES = listOf(
    "START_VOICE_LIVE" to "음성 Live 시작",
    "STOP_SESSION" to "세션 즉시 종료 (권장)",
    "STOP_OR_INTERRUPT" to "말 끊기 / 종료",
    "CAPTURE_SNAPSHOT_AND_ASK" to "스냅샷 찍고 질문 듣기",
    "CAPTURE_SNAPSHOT_DESCRIBE" to "스냅샷 즉시 자동 설명",
    "TOGGLE_TRANSLATE" to "동시통역 모드 전환",
    "TOGGLE_LIVE_VISION" to "연속 비전(RTSP) 토글",
    "SAVE_SNAPSHOT_NOTE" to "찍어서 메모 자동 저장",
    "TRIGGER_HA_WEBHOOK" to "Home Assistant 실행",
)

private fun remapLabel(key: String): String =
    REMAP_CHOICES.firstOrNull { it.first == key }?.second ?: key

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
    onSaveHaWebhook: (url: String, token: String) -> Unit,
    onChangeRemap: (slot: String, actionKey: String) -> Unit,
    onRunApiTest: () -> Unit = {},
    onDismissApiTest: () -> Unit = {},
    onToggleGoogleSearch: (Boolean) -> Unit = {},
    onToggleProactiveVideo: (Boolean) -> Unit = {},
    onToggleEchoSuppression: (Boolean) -> Unit = {},
    onToggleLiveVisionGlassesMic: (Boolean) -> Unit = {},
    onCycleAnswerDetail: () -> Unit = {},
    onCycleSpeechPace: () -> Unit = {},
    onCycleSnapshotRetention: () -> Unit = {},
) {
    val c = LocalOpenLensColors.current
    var showApiKeyDialog by remember { mutableStateOf(false) }
    var showTicketDialog by remember { mutableStateOf(false) }
    var showModelDialog by remember { mutableStateOf(false) }
    var showHaDialog by remember { mutableStateOf(false) }
    var showDevicePicker by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // 1. Glasses connection & zero-idle wake
        IosGroupedSection(
            header = "안경 연결 & 제로-대기전력",
            footer = "자동 기동을 켜면 평소에는 앱 서비스가 완전히 꺼져 배터리를 쓰지 않고, 안경 전원을 켤 때만 OS가 앱을 자동으로 연결합니다."
        ) {
            IosActionRow(
                title = if (ui.savedMac.isBlank()) "연결할 안경 선택" else ui.savedName.ifBlank { ui.savedMac },
                subtitle = if (ui.savedMac.isBlank()) "페어링된 기기 목록 또는 BLE 스캔" else "${ui.savedMac} · ${if (ui.connected) "연결됨" else "대기"}",
                trailingValue = if (ui.connected) "해제" else "선택",
                trailingColor = if (ui.connected) c.tintRed else c.tintBlue,
                onClick = { if (ui.connected) onDisconnect() else showDevicePicker = true }
            )
            IosDivider()
            IosToggleRow(
                title = "안경 켜지면 앱 자동 연결",
                subtitle = "평소 백그라운드 서비스 OFF (배터리 절약)",
                checked = ui.autoWakeOnConnect,
                onCheckedChange = onToggleAutoWake
            )
            IosDivider()
            IosActionRow(
                title = "Android 컴패니언 기기 등록",
                subtitle = "OS 하드웨어 출현 감지(CDM) 권한 연결",
                trailingValue = "등록",
                trailingColor = c.tintBlue,
                onClick = onRegisterCompanion
            )
        }

        // 2. Button remapping & hotword
        IosGroupedSection(
            header = "AI 버튼 상태별 리맵 & 호출어",
            footer = "앞 버튼(촬영·전원·통화)과 뒤 버튼 2초 길게(자체 WAV 녹음)는 안경 펌웨어 고정이며, BLE 0x73으로 올라오는 입력만 자유 리맵됩니다."
        ) {
            IosToggleRow(
                title = "안경 기본 음성 호출어 (BLE 0x44)",
                subtitle = "안경 핫워드 감지 시 이 앱의 Live 세션 실행",
                checked = ui.wakeWordEnabled,
                onCheckedChange = onToggleWakeWord
            )
            IosDivider()
            RemapPickerRow("뒤(AI) 버튼 1회 · 대기 중", ui.remapSingleIdle) { onChangeRemap("single_idle", it) }
            IosDivider()
            RemapPickerRow("뒤(AI) 버튼 1회 · 대화 중", ui.remapSingleActive) { onChangeRemap("single_active", it) }
            IosDivider()
            RemapPickerRow("뒤(AI) 버튼 2회 · AI 촬영", ui.remapDouble) { onChangeRemap("double", it) }
            IosDivider()
            RemapPickerRow("음성 호출어 감지 동작", ui.remapWakeWord) { onChangeRemap("wake", it) }
        }

        // 3. BYOK AI & TicketProvider
        IosGroupedSection(
            header = "AI 모델 (BYOK) & BLE 인증",
            footer = "API 키와 티켓은 Android Keystore AES-256-GCM으로 암호화 저장되며 벤더 서버로 전송되지 않습니다."
        ) {
            IosActionRow(
                title = "Gemini API 키",
                subtitle = if (ui.hasApiKey) "Keystore에 안전하게 저장됨" else "미설정 (필수)",
                trailingValue = if (ui.hasApiKey) "변경" else "입력",
                trailingColor = if (ui.hasApiKey) c.tintGreen else c.tintOrange,
                onClick = { showApiKeyDialog = true }
            )
            IosDivider()
            IosActionRow(
                title = "Gemini 연결 테스트",
                subtitle = if (ui.apiTestRunning) "키 확인 → Live 대화 → 통역 모델 확인 중..."
                else "안경 없이 API 키·모델·Live 응답을 확인",
                trailingValue = if (ui.apiTestRunning) "진행 중" else "실행",
                trailingColor = c.tintBlue,
                onClick = { if (!ui.apiTestRunning) onRunApiTest() }
            )
            IosDivider()
            IosActionRow(
                title = "모델 · 음성 · 통역 언어",
                subtitle = "${ui.liveModelId} / ${ui.translateModelId} (${ui.voiceName}, →${ui.translateLang})",
                trailingValue = "편집",
                trailingColor = c.tintBlue,
                onClick = { showModelDialog = true }
            )
            IosDivider()
            IosActionRow(
                title = "BLE 오프라인 티켓 (TicketProvider)",
                subtitle = "상태: ${ui.authStatusText}",
                trailingValue = when {
                    ui.hasAutoTicketProvider -> "자동 갱신"
                    ui.hasManualTicket -> "주입됨"
                    else -> "붙여넣기"
                },
                trailingColor = if (ui.hasAutoTicketProvider || ui.hasManualTicket) c.tintGreen else c.tintBlue,
                onClick = { showTicketDialog = true }
            )
            if (ui.connected && (ui.hasManualTicket || ui.hasAutoTicketProvider)) {
                IosDivider()
                IosActionRow(
                    title = "지금 BLE 인증 핸드셰이크 실행",
                    subtitle = "UTC+8 동기화 → Mode 2 제출 → 현지 시각 복원",
                    trailingValue = "실행",
                    trailingColor = c.tintBlue,
                    onClick = onAuthenticateNow
                )
            }
        }

        // 4. Advanced & Quiet Mode & HA
        IosGroupedSection(
            header = "고급 · 조용한 모드 · 확장",
            footer = "조용한 모드는 앱의 효과음과 AI 음성 출력을 끄고 자막/기록만 남깁니다. 안경 펌웨어 자체 셔터음(0x51 ch3)은 기기 잠금으로 변경 불가합니다."
        ) {
            IosToggleRow(
                title = "조용한 모드 (앱 효과음·음성 무음)",
                subtitle = "도서관·지하철 등에서 텍스트 타임라인·자막 전용",
                checked = ui.quietMode,
                onCheckedChange = onToggleQuietMode
            )
            IosDivider()
            IosToggleRow(
                title = "스피커 에코 차단 (자동 마이크 뮤트)",
                subtitle = "AI가 말하는 동안 안경 마이크 입력을 무음 처리해 자가 끼어들기 방지",
                checked = ui.echoSuppressionEnabled,
                onCheckedChange = onToggleEchoSuppression
            )
            IosDivider()
            IosToggleRow(
                title = "연속 시야에서 안경 마이크 사용",
                subtitle = "끄면 실시간 영상 + 폰 마이크. 켜면 영상 대신 몇 초 간격 스냅샷을 쓰고 촬영 때마다 마이크가 약 2초 멈춤",
                checked = ui.liveVisionGlassesMic,
                onCheckedChange = onToggleLiveVisionGlassesMic
            )
            IosDivider()
            IosActionRow(
                title = "답변 길이",
                subtitle = "간결 1-2문장 · 보통 2-4문장 · 자세히 4-7문장 · 다음 세션부터 적용",
                trailingValue = when (ui.answerDetail) {
                    "brief" -> "간결"
                    "detailed" -> "자세히"
                    else -> "보통"
                },
                trailingColor = c.tintBlue,
                onClick = onCycleAnswerDetail
            )
            IosDivider()
            IosActionRow(
                title = "말 속도",
                subtitle = "AI에게 더 빠르게 말하도록 지시 · 다음 세션부터 적용",
                trailingValue = when (ui.speechPace) {
                    "normal" -> "보통"
                    "very_fast" -> "아주 빠르게"
                    else -> "빠르게"
                },
                trailingColor = c.tintBlue,
                onClick = onCycleSpeechPace
            )
            IosDivider()
            IosActionRow(
                title = "스냅샷 자동 삭제",
                subtitle = "AI가 보려고 찍은 사진을 기간이 지나면 삭제(대화가 끝날 때 정리) · 메모로 저장했거나 \"이 사진 보관해 줘\"로 갤러리에 옮긴 사진은 유지",
                trailingValue = if (ui.snapshotRetentionDays <= 0) "삭제 안 함" else "${ui.snapshotRetentionDays}일 뒤",
                trailingColor = c.tintBlue,
                onClick = onCycleSnapshotRetention
            )
            IosDivider()
            IosToggleRow(
                title = "Live에서 Google 검색 사용",
                subtitle = "유료 티어는 네이티브 검색, 무료 티어는 web_search(Google 검색 브리지)로 자동 전환",
                checked = ui.liveGoogleSearch,
                onCheckedChange = onToggleGoogleSearch
            )
            IosDivider()
            IosToggleRow(
                title = "능동 응답 (proactive audio·video)",
                subtitle = "카메라에 보이는 것에 AI가 먼저 말을 걸 수 있음 · gemini-4-live 전용",
                checked = ui.liveProactiveVideo,
                onCheckedChange = onToggleProactiveVideo
            )
            IosDivider()
            IosActionRow(
                title = "Home Assistant 웹훅",
                subtitle = ui.haWebhookUrl.ifBlank { "선택 사항 (미설정)" },
                trailingValue = "설정",
                trailingColor = c.tintBlue,
                onClick = { showHaDialog = true }
            )
        }

        Spacer(modifier = Modifier.height(92.dp))
    }

    // --- Dialogs ---
    if (showDevicePicker) {
        AlertDialog(
            onDismissRequest = { showDevicePicker = false },
            title = { Text("안경 선택") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("페어링된 기기", style = MaterialTheme.typography.labelSmall, color = c.labelSecondary)
                    ui.bondedDevices.forEach { d ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(c.pillBackground)
                                .clickable {
                                    onSelectDevice(d)
                                    showDevicePicker = false
                                }
                                .padding(10.dp)
                        ) {
                            Text(d.name, style = MaterialTheme.typography.bodyMedium)
                            Text(d.mac, style = MaterialTheme.typography.labelSmall, color = c.labelSecondary)
                        }
                    }
                    if (ui.scannedDevices.isNotEmpty()) {
                        Text("BLE 스캔 결과", style = MaterialTheme.typography.labelSmall, color = c.labelSecondary)
                        ui.scannedDevices.take(6).forEach { d ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(c.pillBackground)
                                    .clickable {
                                        onSelectDevice(d)
                                        showDevicePicker = false
                                    }
                                    .padding(10.dp)
                            ) {
                                Text("${d.name} (${d.rssi} dBm)", style = MaterialTheme.typography.bodyMedium)
                                Text(d.mac, style = MaterialTheme.typography.labelSmall, color = c.labelSecondary)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onToggleScan) {
                    Text(if (ui.isScanning) "스캔 중지" else "BLE 스캔")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDevicePicker = false }) { Text("닫기") }
            }
        )
    }

    ui.apiTestReport?.let { report ->
        AlertDialog(
            onDismissRequest = onDismissApiTest,
            title = { Text("Gemini 연결 테스트 결과") },
            text = {
                Text(
                    report,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(onClick = onDismissApiTest) { Text("닫기") }
            },
            dismissButton = {
                TextButton(onClick = { onDismissApiTest(); onRunApiTest() }) { Text("다시 실행") }
            }
        )
    }

    if (showApiKeyDialog) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showApiKeyDialog = false },
            title = { Text("Gemini API 키 입력 (BYOK)") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("AIza...") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onSaveApiKey(text.trim())
                    showApiKeyDialog = false
                }) { Text("저장") }
            },
            dismissButton = {
                TextButton(onClick = { showApiKeyDialog = false }) { Text("취소") }
            }
        )
    }

    if (showTicketDialog) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showTicketDialog = false },
            title = { Text("Mode 2 티켓 주입 (JSON 또는 Base64)") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("{\"mode\":2,\"issued\":...,\"expires\":...,\"signature\":\"...\"}") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onSaveTicket(text.trim())
                    showTicketDialog = false
                }) { Text("저장") }
            },
            dismissButton = {
                TextButton(onClick = { showTicketDialog = false }) { Text("취소") }
            }
        )
    }

    if (showModelDialog) {
        var live by remember { mutableStateOf(ui.liveModelId) }
        var trans by remember { mutableStateOf(ui.translateModelId) }
        var voice by remember { mutableStateOf(ui.voiceName) }
        var lang by remember { mutableStateOf(ui.translateLang) }
        AlertDialog(
            onDismissRequest = { showModelDialog = false },
            title = { Text("모델 및 음성 설정") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = live, onValueChange = { live = it }, label = { Text("기본 Live 모델") }, singleLine = true)
                    OutlinedTextField(value = trans, onValueChange = { trans = it }, label = { Text("통역 모델") }, singleLine = true)
                    OutlinedTextField(value = voice, onValueChange = { voice = it }, label = { Text("음성 이름 (예: Puck, Kore)") }, singleLine = true)
                    OutlinedTextField(value = lang, onValueChange = { lang = it }, label = { Text("통역 목표 언어 (예: ko, en)") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onSaveModels(live.trim(), trans.trim(), voice.trim(), lang.trim())
                    showModelDialog = false
                }) { Text("적용") }
            },
            dismissButton = {
                TextButton(onClick = { showModelDialog = false }) { Text("취소") }
            }
        )
    }

    if (showHaDialog) {
        var url by remember { mutableStateOf(ui.haWebhookUrl) }
        var token by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showHaDialog = false },
            title = { Text("Home Assistant 웹훅") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Webhook URL") }, singleLine = true)
                    OutlinedTextField(value = token, onValueChange = { token = it }, label = { Text("Bearer Token (선택)") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onSaveHaWebhook(url.trim(), token.trim())
                    showHaDialog = false
                }) { Text("저장") }
            },
            dismissButton = {
                TextButton(onClick = { showHaDialog = false }) { Text("취소") }
            }
        )
    }
}

@Composable
private fun RemapPickerRow(
    title: String,
    currentKey: String,
    onPick: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val c = LocalOpenLensColors.current
    Column {
        IosActionRow(
            title = title,
            trailingValue = remapLabel(currentKey),
            trailingColor = c.tintBlue,
            onClick = { expanded = true }
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            REMAP_CHOICES.forEach { (key, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        expanded = false
                        onPick(key)
                    }
                )
            }
        }
    }
}
