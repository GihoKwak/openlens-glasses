package io.hyeok.openlens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import io.hyeok.openlens.android.network.RtspFrameGrabber
import io.hyeok.openlens.core.realtime.LiveSelfTest
import io.hyeok.openlens.core.realtime.RealtimeConfig
import kotlinx.coroutines.launch
import io.hyeok.openlens.android.ble.ScannedGlass
import io.hyeok.openlens.android.data.SecurePreferences
import io.hyeok.openlens.android.data.SnapshotStore
import io.hyeok.openlens.android.service.CompanionAssociator
import io.hyeok.openlens.android.service.GlassSessionService
import io.hyeok.openlens.android.service.SessionStateHolder
import io.hyeok.openlens.android.service.SystemPromptBuilder
import io.hyeok.openlens.android.ui.components.FloatingTabItem
import io.hyeok.openlens.android.ui.components.GlassStatusPill
import io.hyeok.openlens.android.ui.components.IosFloatingTabBar
import io.hyeok.openlens.android.ui.screens.ControlsScreen
import io.hyeok.openlens.android.ui.screens.ControlsUiState
import io.hyeok.openlens.android.ui.screens.GalleryScreen
import io.hyeok.openlens.android.ui.screens.LiveScreen
import io.hyeok.openlens.android.ui.screens.LiveUiState
import io.hyeok.openlens.android.ui.screens.TimelineScreen
import io.hyeok.openlens.android.ui.theme.LocalOpenLensColors
import io.hyeok.openlens.android.ui.theme.OpenLensTheme

private const val EXTRA_DEBUG_TOOL_PROBE = "debug_tool_probe"
private const val EXTRA_DEBUG_ACTION = "debug_action"
private const val EXTRA_DEBUG_BLE = "debug_ble"
private const val EXTRA_DEBUG_VISION_MIC = "debug_vision_mic"
private const val EXTRA_DEBUG_SAY = "debug_say"
private const val EXTRA_DEBUG_SNAPSHOT_DELIVERY = "debug_snapshot_delivery"
private const val EXTRA_DEBUG_BLE_BOOST = "debug_ble_boost"

class MainActivity : ComponentActivity() {

    private lateinit var prefs: SecurePreferences
    private lateinit var associator: CompanionAssociator
    private val prefsVersion = mutableStateOf(0)
    private val apiTestRunning = mutableStateOf(false)
    private val apiTestReport = mutableStateOf<String?>(null)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        refreshBondedAndUi()
    }

    private val companionLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val saved = prefs.savedDeviceMac
            val observing = if (saved.isNotBlank()) associator.startObserving(saved) else false
            Toast.makeText(
                this,
                if (observing) "자동 기동 등록 완료 — 안경이 켜지면 자동 연결됩니다"
                else "기기는 등록됐지만 자동 기동 감시를 켜지 못했습니다",
                Toast.LENGTH_SHORT,
            ).show()
        } else {
            Toast.makeText(this, "컴패니언 기기 등록이 취소됐습니다", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        prefs = OpenLensApplication.instance.prefs
        associator = CompanionAssociator(this)

        requestNeededPermissions()
        refreshTimelineAndSnapshots()
        handleLaunchIntent(intent)

        setContent {
            OpenLensTheme {
                OpenLensRootScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        val savedMac = prefs.savedDeviceMac
        val st = SessionStateHolder.state.value
        if (savedMac.isNotBlank() && !st.connected && !st.connecting) {
            GlassSessionService.startForDevice(this, savedMac)
        }
        if (BuildConfig.DEBUG && intent?.getBooleanExtra(EXTRA_DEBUG_TOOL_PROBE, false) == true) {
            intent.removeExtra(EXTRA_DEBUG_TOOL_PROBE)
            runToolCallProbe()
        }
        // Debug builds only: drive the same service actions as the on-screen buttons (works while the
        // device is locked), e.g. `--es debug_action toggle_vision`, or send one documented BLE frame
        // with `--es debug_ble "41 0201070 1"`.
        if (BuildConfig.DEBUG) {
            val debugAction = when (intent?.getStringExtra(EXTRA_DEBUG_ACTION)) {
                "toggle_session" -> GlassSessionService.ACTION_TOGGLE_SESSION
                "toggle_vision" -> GlassSessionService.ACTION_TOGGLE_VISION
                "snapshot" -> GlassSessionService.ACTION_CAPTURE_SNAPSHOT
                else -> null
            }
            intent?.removeExtra(EXTRA_DEBUG_ACTION)
            if (debugAction != null) {
                startService(Intent(this, GlassSessionService::class.java).setAction(debugAction))
            }
            val debugBle = intent?.getStringExtra(EXTRA_DEBUG_BLE)
            intent?.removeExtra(EXTRA_DEBUG_BLE)
            if (debugBle != null) {
                startService(
                    Intent(this, GlassSessionService::class.java)
                        .setAction(GlassSessionService.ACTION_DEBUG_BLE)
                        .putExtra(GlassSessionService.EXTRA_DEBUG_HEX, debugBle)
                )
            }
        }
        if (BuildConfig.DEBUG) {
            // `--es debug_say look|again|<text_with_underscores>` types a question into the running
            // Live session; `--es debug_snapshot_delivery fn_parts|client_content|realtime_delay|realtime`
            // and `--es debug_ble_boost on|off` flip experimental settings.
            intent?.getStringExtra(EXTRA_DEBUG_SNAPSHOT_DELIVERY)?.let { mode ->
                intent.removeExtra(EXTRA_DEBUG_SNAPSHOT_DELIVERY)
                if (mode in setOf("fn_parts", "client_content", "realtime_delay", "realtime")) prefs.snapshotDelivery = mode
                Log.i("GlassSessionService", "debug snapshot delivery = ${prefs.snapshotDelivery}")
            }
            intent?.getStringExtra(EXTRA_DEBUG_BLE_BOOST)?.let { v ->
                intent.removeExtra(EXTRA_DEBUG_BLE_BOOST)
                prefs.bleBoostForSnapshot = v == "on"
                Log.i("GlassSessionService", "debug ble boost = ${prefs.bleBoostForSnapshot}")
            }
            intent?.getStringExtra(EXTRA_DEBUG_SAY)?.let { raw ->
                intent.removeExtra(EXTRA_DEBUG_SAY)
                val text = when (raw) {
                    "look" -> "지금 내 눈앞에 뭐가 보여?"
                    "again" -> "지금은 어때? 다시 봐 봐."
                    "chat" -> "오늘 저녁 메뉴 하나만 추천해 줘."
                    else -> raw.replace('_', ' ')
                }
                startService(
                    Intent(this, GlassSessionService::class.java)
                        .setAction(GlassSessionService.ACTION_DEBUG_SAY)
                        .putExtra(GlassSessionService.EXTRA_DEBUG_TEXT, text)
                )
            }
        }
        // Debug builds only: `--es debug_vision_mic glasses|phone` flips the continuous-vision
        // microphone setting without touching the UI.
        val visionMic = if (BuildConfig.DEBUG) intent?.getStringExtra(EXTRA_DEBUG_VISION_MIC) else null
        if (visionMic != null) {
            intent?.removeExtra(EXTRA_DEBUG_VISION_MIC)
            prefs.liveVisionGlassesMic = visionMic == "glasses"
            prefsVersion.value++
            Log.i("GlassSessionService", "debug vision mic = ${if (prefs.liveVisionGlassesMic) "glasses" else "phone"}")
        }
    }

    /**
     * Debug builds only: `am start -n <pkg>/.MainActivity --ez debug_tool_probe true` checks whether
     * the Live model emits function calls for visual requests under the app's real setup and a few
     * one-change variants. Results go to logcat (`LiveToolProbe`, raw messages under `LiveWire`).
     */
    private fun runToolCallProbe() {
        val apiKey = prefs.apiKey.trim()
        if (apiKey.isEmpty()) {
            Log.w("LiveToolProbe", "No API key saved — probe skipped")
            return
        }
        lifecycleScope.launch {
            val base = RealtimeConfig(
                apiKey = apiKey,
                modelId = prefs.liveModelId,
                systemInstruction = SystemPromptBuilder.DEFAULT_SYSTEM_INSTRUCTION +
                    "\n\n[Live Smart Glasses Runtime State]\n" +
                    "- Glasses camera right now: OFF (call capture_snapshot or start_live_vision before claiming to see anything)\n" +
                    SystemPromptBuilder.WEB_SEARCH_TOOL_INSTRUCTION,
                voiceName = prefs.voiceName,
                enableTools = true,
                // Mirrors the free-tier session the app ends up in after the native search refusal.
                enableGoogleSearch = false,
                enableWebSearchTool = prefs.liveGoogleSearch,
                proactiveVideo = prefs.liveProactiveVideo,
                startOfSpeechSensitivity = GlassSessionService.START_SENSITIVITY,
            )
            Log.i("LiveToolProbe", "start: model=${prefs.liveModelId} proactiveVideo=${prefs.liveProactiveVideo}")
            val report = runCatching {
                LiveSelfTest(wireLogger = { dir, msg -> msg.chunked(3_500).forEach { Log.d("LiveWire", "$dir $it") } })
                    .toolCallProbe(base) { step ->
                        Log.i("LiveToolProbe", "[${if (step.ok) "CALL" else "NONE"}] ${step.name} (${step.millis}ms) -> ${step.detail}")
                    }
            }
            Log.i(
                "LiveToolProbe",
                report.fold(
                    onSuccess = { r -> "done: ${r.steps.count { it.ok }}/${r.steps.size} attempts produced a tool call" },
                    onFailure = { e -> "failed: ${e.message ?: e.javaClass.simpleName}" },
                ),
            )
        }
    }

    override fun onResume() {
        super.onResume()
        refreshTimelineAndSnapshots()
        refreshBondedAndUi()
        // A service that was started from the background (glasses appearing) runs without the
        // microphone type; a start command sent while the app is visible lets it pick that up.
        if (SessionStateHolder.state.value.connected) {
            sendServiceAction(GlassSessionService.ACTION_REFRESH_CONFIG)
        }
    }

    private fun requestNeededPermissions() {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
            add(Manifest.permission.RECORD_AUDIO)
        }.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun refreshTimelineAndSnapshots() {
        val db = OpenLensApplication.instance.timelineDb
        val store = SnapshotStore(this)
        val snaps = store.listSnapshots()
        val gallery = store.listGalleryMedia()
        SessionStateHolder.update {
            it.copy(
                timelineEntries = db.listRecent(),
                timelineSessions = db.listSessions(),
                snapshotFiles = snaps,
                galleryMedia = gallery,
                isQuietMode = prefs.quietMode,
                wakeWordEnabled = prefs.wakeWordEnabled,
            )
        }
    }

    private fun refreshBondedAndUi() {
        prefsVersion.value++
    }

    private fun runGeminiSelfTest() {
        if (apiTestRunning.value) return
        apiTestRunning.value = true
        apiTestReport.value = null
        lifecycleScope.launch {
            val report = runCatching {
                LiveSelfTest().run(
                    apiKey = prefs.apiKey,
                    liveModelId = prefs.liveModelId,
                    translateModelId = prefs.translateModelId,
                    translateTargetLang = prefs.translateTargetLang,
                    voiceName = prefs.voiceName,
                    systemInstruction = SystemPromptBuilder.DEFAULT_SYSTEM_INSTRUCTION,
                    enableGoogleSearch = prefs.liveGoogleSearch,
                    proactiveVideo = prefs.liveProactiveVideo,
                    startOfSpeechSensitivity = GlassSessionService.START_SENSITIVITY,
                )
            }
            val text = report.fold(
                onSuccess = { r -> (if (r.ok) "모두 통과\n\n" else "문제 발견\n\n") + r.format() },
                onFailure = { e -> "테스트 실행 오류: ${e.message ?: e.javaClass.simpleName}" },
            )
            Log.i("LiveSelfTest", text.replace("\n", " | "))
            apiTestReport.value = text
            apiTestRunning.value = false
        }
    }

    private fun sendServiceAction(action: String, extras: Intent.() -> Unit = {}) {
        val intent = Intent(this, GlassSessionService::class.java).apply {
            this.action = action
            extras()
        }
        ContextCompat.startForegroundService(this, intent)
    }

    @Composable
    private fun OpenLensRootScreen() {
        val c = LocalOpenLensColors.current
        val session by SessionStateHolder.state.collectAsState()
        val version by prefsVersion
        var selectedTab by remember { mutableStateOf("live") }
        var searchQuery by remember { mutableStateOf("") }

        val tabs = remember {
            listOf(
                FloatingTabItem("live", "라이브", Icons.Filled.PlayArrow),
                FloatingTabItem("timeline", "기록", Icons.Filled.List),
                FloatingTabItem("gallery", "미디어", Icons.Filled.Star),
                FloatingTabItem("controls", "제어", Icons.Filled.Build),
            )
        }

        val bonded = remember(version) { GlassSessionService.bondedDevices(this) }
        val filteredSessions = remember(session.timelineSessions, searchQuery) {
            if (searchQuery.isBlank()) session.timelineSessions
            else OpenLensApplication.instance.timelineDb.listSessions(searchQuery)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(c.groupedBackground)
                .statusBarsPadding()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top iOS-style header with centered/right status capsule
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = when (selectedTab) {
                            "live" -> "OpenLens"
                            "timeline" -> "기록"
                            "gallery" -> "미디어"
                            else -> "제어"
                        },
                        style = MaterialTheme.typography.headlineLarge,
                        color = c.labelPrimary,
                        modifier = Modifier.align(Alignment.CenterStart)
                    )
                    Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                        GlassStatusPill(
                            connected = session.connected,
                            deviceName = session.deviceName.ifBlank { prefs.savedDeviceName },
                            batteryPercent = session.batteryPercent,
                            channelTag = when {
                                session.isLiveVisionOn -> "RTSP"
                                session.isActive -> "OPUS"
                                else -> "BLE"
                            },
                            onClick = {
                                if (!session.connected && prefs.savedDeviceMac.isNotBlank()) {
                                    GlassSessionService.startForDevice(this@MainActivity, prefs.savedDeviceMac)
                                } else {
                                    selectedTab = "controls"
                                }
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Box(modifier = Modifier.weight(1f)) {
                    when (selectedTab) {
                        "live" -> LiveScreen(
                            ui = LiveUiState(
                                connected = session.connected,
                                deviceName = session.deviceName,
                                batteryPercent = session.batteryPercent,
                                isActive = session.isActive,
                                isTranslateMode = session.isTranslateMode,
                                isLiveVisionOn = session.isLiveVisionOn,
                                isQuietMode = prefs.quietMode,
                                statusLine = session.statusLine,
                                sessionTurns = session.currentSessionTurns,
                                lastUserTranscript = session.lastUserTranscript,
                                lastAssistantTranscript = session.lastAssistantTranscript,
                                lastSnapshotInfo = session.lastSnapshotInfo,
                                hasApiKey = prefs.apiKey.isNotBlank(),
                            ),
                            onSelectMode = { translate ->
                                sendServiceAction(GlassSessionService.ACTION_SET_TRANSLATE) {
                                    putExtra(GlassSessionService.EXTRA_BOOL, translate)
                                }
                            },
                            onToggleSession = {
                                if (!session.connected) {
                                    val mac = prefs.savedDeviceMac
                                    if (mac.isNotBlank()) {
                                        GlassSessionService.startForDevice(this@MainActivity, mac)
                                    } else {
                                        selectedTab = "controls"
                                    }
                                } else {
                                    sendServiceAction(GlassSessionService.ACTION_TOGGLE_SESSION)
                                }
                            },
                            onCaptureSnapshot = {
                                sendServiceAction(GlassSessionService.ACTION_CAPTURE_SNAPSHOT)
                            },
                            onToggleLiveVision = {
                                sendServiceAction(GlassSessionService.ACTION_TOGGLE_VISION)
                            },
                            onOpenSettings = { selectedTab = "controls" }
                        )

                        "timeline" -> TimelineScreen(
                            sessions = filteredSessions,
                            loadSessionEntries = { sid ->
                                OpenLensApplication.instance.timelineDb.listBySession(sid)
                            },
                            searchQuery = searchQuery,
                            onSearchChange = { searchQuery = it },
                            onContinueSession = { sid ->
                                sendServiceAction(GlassSessionService.ACTION_CONTINUE_SESSION) {
                                    putExtra(GlassSessionService.EXTRA_SESSION_ID, sid)
                                }
                                selectedTab = "live"
                            },
                            onDeleteSession = { sid ->
                                OpenLensApplication.instance.timelineDb.deleteSession(sid)
                                refreshTimelineAndSnapshots()
                            }
                        )

                        "gallery" -> GalleryScreen(
                            snapshotFiles = session.snapshotFiles,
                            galleryMedia = session.galleryMedia,
                            glassesMediaCountLabel = session.glassesMediaCountLabel,
                            mediaSyncProgress = session.mediaSyncProgress,
                            onAskAboutSnapshot = { file ->
                                sendServiceAction(GlassSessionService.ACTION_ASK_SNAPSHOT_FILE) {
                                    putExtra(GlassSessionService.EXTRA_PATH, file.absolutePath)
                                }
                                selectedTab = "live"
                            },
                            onRefreshMediaCount = {
                                sendServiceAction(GlassSessionService.ACTION_REFRESH_MEDIA)
                            },
                            onSyncMedia = {
                                sendServiceAction(GlassSessionService.ACTION_SYNC_MEDIA)
                            },
                            onDeleteMedia = { galleryIds, snapshotPaths ->
                                sendServiceAction(GlassSessionService.ACTION_DELETE_MEDIA) {
                                    putStringArrayListExtra(GlassSessionService.EXTRA_DELETE_IDS, ArrayList(galleryIds))
                                    putStringArrayListExtra(GlassSessionService.EXTRA_DELETE_PATHS, ArrayList(snapshotPaths))
                                }
                            },
                            onSaveSnapshotsToGallery = { snapshotPaths ->
                                sendServiceAction(GlassSessionService.ACTION_SAVE_SNAPSHOT_TO_GALLERY) {
                                    putStringArrayListExtra(GlassSessionService.EXTRA_DELETE_PATHS, ArrayList(snapshotPaths))
                                }
                                Toast.makeText(this@MainActivity, "갤러리(OpenLens)에 저장했습니다", Toast.LENGTH_SHORT).show()
                            }
                        )

                        else -> ControlsScreen(
                            ui = ControlsUiState(
                                connected = session.connected,
                                savedMac = prefs.savedDeviceMac,
                                savedName = prefs.savedDeviceName,
                                bondedDevices = bonded,
                                scannedDevices = session.scannedDevices,
                                isScanning = session.isScanning,
                                wakeWordEnabled = prefs.wakeWordEnabled,
                                quietMode = prefs.quietMode,
                                autoWakeOnConnect = prefs.autoWakeOnConnect,
                                hasApiKey = prefs.apiKey.isNotBlank(),
                                hasManualTicket = prefs.manualTicketJson.isNotBlank(),
                                hasAutoTicketProvider = GlassSessionService.hasAutoTicketProvider(),
                                liveModelId = prefs.liveModelId,
                                translateModelId = prefs.translateModelId,
                                voiceName = prefs.voiceName,
                                translateLang = prefs.translateTargetLang,
                                haWebhookUrl = prefs.haWebhookUrl,
                                remapSingleIdle = prefs.remapAiSingleIdle,
                                remapSingleActive = prefs.remapAiSingleActive,
                                remapDouble = prefs.remapAiDouble,
                                remapWakeWord = prefs.remapWakeWord,
                                authStatusText = session.authStatusText,
                                liveGoogleSearch = prefs.liveGoogleSearch,
                                liveProactiveVideo = prefs.liveProactiveVideo,
                                echoSuppressionEnabled = prefs.echoSuppressionEnabled,
                                liveVisionGlassesMic = prefs.liveVisionGlassesMic,
                                answerDetail = prefs.answerDetail,
                                speechPace = prefs.speechPace,
                                snapshotRetentionDays = prefs.snapshotRetentionDays,
                                apiTestRunning = apiTestRunning.value,
                                apiTestReport = apiTestReport.value,
                            ),
                            onRunApiTest = { runGeminiSelfTest() },
                            onDismissApiTest = { apiTestReport.value = null; prefsVersion.value++ },
                            onToggleGoogleSearch = { enabled ->
                                prefs.liveGoogleSearch = enabled
                                prefsVersion.value++
                            },
                            onToggleProactiveVideo = { enabled ->
                                prefs.liveProactiveVideo = enabled
                                prefsVersion.value++
                            },
                            onToggleEchoSuppression = { enabled ->
                                prefs.echoSuppressionEnabled = enabled
                                prefsVersion.value++
                            },
                            onToggleLiveVisionGlassesMic = { enabled ->
                                prefs.liveVisionGlassesMic = enabled
                                prefsVersion.value++
                            },
                            onCycleAnswerDetail = {
                                prefs.answerDetail = when (prefs.answerDetail) {
                                    "brief" -> "normal"
                                    "normal" -> "detailed"
                                    else -> "brief"
                                }
                                prefsVersion.value++
                            },
                            onCycleSpeechPace = {
                                prefs.speechPace = when (prefs.speechPace) {
                                    "normal" -> "fast"
                                    "fast" -> "very_fast"
                                    else -> "normal"
                                }
                                prefsVersion.value++
                            },
                            onCycleSnapshotRetention = {
                                val steps = listOf(1, 7, 30, 0)
                                // Nothing is deleted here: the sweep runs when a conversation ends, so
                                // cycling through "1 day" on the way to another value is harmless.
                                prefs.snapshotRetentionDays = steps[(steps.indexOf(prefs.snapshotRetentionDays) + 1) % steps.size]
                                prefsVersion.value++
                            },
                            onSelectDevice = { dev: ScannedGlass ->
                                prefs.savedDeviceMac = dev.mac
                                prefs.savedDeviceName = dev.name
                                prefsVersion.value++
                                GlassSessionService.startForDevice(this@MainActivity, dev.mac)
                            },
                            onToggleScan = {
                                sendServiceAction(GlassSessionService.ACTION_TOGGLE_SCAN)
                            },
                            onDisconnect = {
                                sendServiceAction(GlassSessionService.ACTION_DISCONNECT)
                            },
                            onRegisterCompanion = {
                                if (prefs.savedDeviceMac.isBlank()) {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "먼저 아래 목록에서 안경을 선택하세요",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                } else if (associator.isAssociated(prefs.savedDeviceMac)) {
                                    // Re-requesting creates duplicate associations; just (re)start observing.
                                    val ok = associator.startObserving(prefs.savedDeviceMac)
                                    Toast.makeText(
                                        this@MainActivity,
                                        if (ok) "이미 등록됨 · 자동 감지 켜짐" else "이미 등록됨 · 감지 시작 실패",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                } else {
                                    associator.requestAssociation(
                                        activity = this@MainActivity,
                                        savedMac = prefs.savedDeviceMac,
                                        savedName = prefs.savedDeviceName,
                                        onIntentSenderReady = { sender ->
                                            companionLauncher.launch(IntentSenderRequest.Builder(sender).build())
                                        },
                                        onAssociated = { mac ->
                                            prefs.savedDeviceMac = mac
                                            prefsVersion.value++
                                            Toast.makeText(this@MainActivity, "자동 기동 등록 완료: $mac", Toast.LENGTH_SHORT).show()
                                        },
                                        onError = { msg ->
                                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                }
                            },
                            onAuthenticateNow = {
                                sendServiceAction(GlassSessionService.ACTION_AUTHENTICATE)
                            },
                            onToggleWakeWord = { enabled ->
                                prefs.wakeWordEnabled = enabled
                                prefsVersion.value++
                                sendServiceAction(GlassSessionService.ACTION_SET_WAKEWORD) {
                                    putExtra(GlassSessionService.EXTRA_BOOL, enabled)
                                }
                            },
                            onToggleQuietMode = { quiet ->
                                prefs.quietMode = quiet
                                prefsVersion.value++
                                SessionStateHolder.update { it.copy(isQuietMode = quiet) }
                                sendServiceAction(GlassSessionService.ACTION_REFRESH_CONFIG)
                            },
                            onToggleAutoWake = { enabled ->
                                prefs.autoWakeOnConnect = enabled
                                prefsVersion.value++
                                if (enabled && prefs.savedDeviceMac.isNotBlank()) {
                                    associator.startObserving(prefs.savedDeviceMac)
                                }
                            },
                            onSaveApiKey = { key ->
                                prefs.apiKey = key
                                prefsVersion.value++
                                Toast.makeText(this@MainActivity, "API 키 저장 완료", Toast.LENGTH_SHORT).show()
                            },
                            onSaveTicket = { json ->
                                prefs.manualTicketJson = json
                                prefsVersion.value++
                                Toast.makeText(this@MainActivity, "티켓 저장 완료", Toast.LENGTH_SHORT).show()
                            },
                            onSaveModels = { live, trans, voice, lang ->
                                if (live.isNotBlank()) prefs.liveModelId = live
                                if (trans.isNotBlank()) prefs.translateModelId = trans
                                if (voice.isNotBlank()) prefs.voiceName = voice
                                if (lang.isNotBlank()) prefs.translateTargetLang = lang
                                prefsVersion.value++
                            },
                            onSaveHaWebhook = { url, token ->
                                prefs.haWebhookUrl = url
                                if (token.isNotBlank()) prefs.haWebhookToken = token
                                prefsVersion.value++
                            },
                            onChangeRemap = { slot, actionKey ->
                                when (slot) {
                                    "single_idle" -> prefs.remapAiSingleIdle = actionKey
                                    "single_active" -> prefs.remapAiSingleActive = actionKey
                                    "double" -> prefs.remapAiDouble = actionKey
                                    "wake" -> prefs.remapWakeWord = actionKey
                                }
                                prefsVersion.value++
                                sendServiceAction(GlassSessionService.ACTION_REFRESH_CONFIG)
                            }
                        )
                    }
                }
            }

            // Floating Apple-style bottom navigation bar
            IosFloatingTabBar(
                items = tabs,
                selectedId = selectedTab,
                onSelect = { selectedTab = it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
            )
        }
    }
}
