package io.hyeok.openlens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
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
import io.hyeok.openlens.android.ble.ScannedGlass
import io.hyeok.openlens.android.data.SecurePreferences
import io.hyeok.openlens.android.service.CompanionAssociator
import io.hyeok.openlens.android.service.GlassSessionService
import io.hyeok.openlens.android.service.SessionStateHolder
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

class MainActivity : ComponentActivity() {

    private lateinit var prefs: SecurePreferences
    private lateinit var associator: CompanionAssociator
    private val prefsVersion = mutableStateOf(0)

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
            if (saved.isNotBlank()) associator.startObserving(saved)
            Toast.makeText(this, "컴패니언 기기 등록 완료", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        prefs = OpenLensApplication.instance.prefs
        associator = CompanionAssociator(this)

        requestNeededPermissions()
        refreshTimelineAndSnapshots()

        setContent {
            OpenLensTheme {
                OpenLensRootScreen()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshTimelineAndSnapshots()
        refreshBondedAndUi()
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
        }.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun refreshTimelineAndSnapshots() {
        val db = OpenLensApplication.instance.timelineDb
        val snapDir = getExternalFilesDir("snapshots") ?: filesDir
        val snaps = snapDir.listFiles { f -> f.extension.equals("jpg", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        SessionStateHolder.update {
            it.copy(
                timelineEntries = db.listRecent(),
                snapshotFiles = snaps,
                isQuietMode = prefs.quietMode,
                wakeWordEnabled = prefs.wakeWordEnabled,
            )
        }
    }

    private fun refreshBondedAndUi() {
        prefsVersion.value++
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
        val filteredEntries = remember(session.timelineEntries, searchQuery) {
            if (searchQuery.isBlank()) session.timelineEntries
            else OpenLensApplication.instance.timelineDb.listRecent(searchQuery)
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
                            entries = filteredEntries,
                            searchQuery = searchQuery,
                            onSearchChange = { searchQuery = it },
                            onDeleteEntry = { id ->
                                OpenLensApplication.instance.timelineDb.deleteById(id)
                                refreshTimelineAndSnapshots()
                            }
                        )

                        "gallery" -> GalleryScreen(
                            snapshotFiles = session.snapshotFiles,
                            glassesMediaCountLabel = session.glassesMediaCountLabel,
                            onAskAboutSnapshot = { file ->
                                sendServiceAction(GlassSessionService.ACTION_ASK_SNAPSHOT_FILE) {
                                    putExtra(GlassSessionService.EXTRA_PATH, file.absolutePath)
                                }
                                selectedTab = "live"
                            },
                            onRefreshMediaCount = {
                                sendServiceAction(GlassSessionService.ACTION_REFRESH_MEDIA)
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
                            ),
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
                                associator.requestAssociation(
                                    activity = this@MainActivity,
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
