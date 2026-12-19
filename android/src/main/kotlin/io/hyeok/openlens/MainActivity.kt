package io.hyeok.openlens

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import io.hyeok.openlens.android.ble.ScannedGlass
import io.hyeok.openlens.android.data.SecurePreferences
import io.hyeok.openlens.android.data.SnapshotStore
import io.hyeok.openlens.android.service.CompanionAssociator
import io.hyeok.openlens.android.service.GlassSessionService
import io.hyeok.openlens.android.service.SessionStateHolder
import io.hyeok.openlens.android.service.SystemPromptBuilder
import io.hyeok.openlens.android.ui.components.FloatingTabItem
import io.hyeok.openlens.android.ui.components.GitHubStarSheet
import io.hyeok.openlens.android.ui.components.GlassStatusPill
import io.hyeok.openlens.android.ui.components.IosFloatingTabBar
import io.hyeok.openlens.android.ui.components.OPENLENS_GITHUB_URL
import io.hyeok.openlens.android.ui.components.UpdateAvailableDialog
import io.hyeok.openlens.android.ui.components.UpdateDialogUiState
import io.hyeok.openlens.android.ui.icons.OpenLensIcons
import io.hyeok.openlens.android.update.AppUpdater
import io.hyeok.openlens.android.update.ReleaseInfo
import io.hyeok.openlens.android.update.UpdateCheckResult
import io.hyeok.openlens.android.ui.screens.ControlsScreen
import io.hyeok.openlens.android.ui.screens.ControlsUiState
import io.hyeok.openlens.android.ui.screens.GalleryScreen
import io.hyeok.openlens.android.ui.screens.LiveScreen
import io.hyeok.openlens.android.ui.screens.LiveUiState
import io.hyeok.openlens.android.ui.screens.OnboardingScreen
import io.hyeok.openlens.android.ui.screens.OnboardingUiState
import io.hyeok.openlens.android.ui.screens.TimelineScreen
import io.hyeok.openlens.android.ui.theme.LocalOpenLensColors
import io.hyeok.openlens.android.ui.theme.OpenLensTheme
import io.hyeok.openlens.core.realtime.LiveSelfTest
import io.hyeok.openlens.core.realtime.RealtimeConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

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
    private val showOnboarding = mutableStateOf(false)
    private val showStarSheet = mutableStateOf(false)
    private val updateChecking = mutableStateOf(false)
    private val updateDialogState = mutableStateOf<UpdateDialogUiState?>(null)
    private var updateDownloadJob: Job? = null
    private var pendingInstallApk: File? = null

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
                getString(if (observing) R.string.toast_companion_ok else R.string.toast_companion_partial),
                Toast.LENGTH_SHORT,
            ).show()
        } else {
            Toast.makeText(this, getString(R.string.toast_companion_cancel), Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        prefs = OpenLensApplication.instance.prefs
        associator = CompanionAssociator(this)

        // Existing users who already configured both glasses and API key skip onboarding smoothly.
        if (!prefs.onboardingCompleted && prefs.savedDeviceMac.isNotBlank() && prefs.apiKey.isNotBlank()) {
            prefs.onboardingCompleted = true
        }
        val shouldStartOnboarding = !prefs.onboardingCompleted
        showOnboarding.value = shouldStartOnboarding
        showStarSheet.value = !prefs.starPromptDismissed

        if (!shouldStartOnboarding) {
            requestNeededPermissions()
            if (prefs.autoCheckUpdates) {
                checkForUpdates(manual = false)
            }
        }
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
        val visionMic = if (BuildConfig.DEBUG) intent?.getStringExtra(EXTRA_DEBUG_VISION_MIC) else null
        if (visionMic != null) {
            intent?.removeExtra(EXTRA_DEBUG_VISION_MIC)
            prefs.liveVisionGlassesMic = visionMic == "glasses"
            prefsVersion.value++
            Log.i("GlassSessionService", "debug vision mic = ${if (prefs.liveVisionGlassesMic) "glasses" else "phone"}")
        }
    }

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
        resumePendingApkInstallIfAllowed()
        val cur = SessionStateHolder.state.value
        if (cur.connected) {
            sendServiceAction(GlassSessionService.ACTION_REFRESH_CONFIG)
            if (cur.needsUnlockGuide) {
                sendServiceAction(GlassSessionService.ACTION_AUTHENTICATE)
            }
        }
    }

    private fun isPersistentNotificationHidden(): Boolean {
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) return true
        val nm = getSystemService(NotificationManager::class.java) ?: return false
        val ch = nm.getNotificationChannel(GlassSessionService.CHANNEL_ID) ?: return false
        return ch.importance == NotificationManager.IMPORTANCE_NONE
    }

    private fun openPersistentNotificationSettings() {
        // Ensure the minimal channel exists before deep-linking to its toggle in system settings.
        getSystemService(NotificationManager::class.java)?.let { nm ->
            if (nm.getNotificationChannel(GlassSessionService.CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        GlassSessionService.CHANNEL_ID,
                        "OpenLens 안경 연결 (최소화)",
                        NotificationManager.IMPORTANCE_MIN,
                    ).apply {
                        setShowBadge(false)
                        setSound(null, null)
                        enableVibration(false)
                        enableLights(false)
                        lockscreenVisibility = Notification.VISIBILITY_SECRET
                    }
                )
            }
        }
        val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, GlassSessionService.CHANNEL_ID)
        }
        val fallbackIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
        runCatching { startActivity(channelIntent) }
            .onFailure { runCatching { startActivity(fallbackIntent) } }
    }

    private fun checkForUpdates(manual: Boolean) {
        if (updateChecking.value) return
        updateChecking.value = true
        lifecycleScope.launch {
            val result = AppUpdater.checkLatestRelease(BuildConfig.VERSION_NAME)
            updateChecking.value = false
            when (result) {
                is UpdateCheckResult.UpdateAvailable -> {
                    val release = result.release
                    if (!manual && prefs.skippedUpdateTag.equals(release.tagName, ignoreCase = true)) {
                        return@launch
                    }
                    updateDialogState.value = UpdateDialogUiState(
                        release = release,
                        isPersonalBuild = GlassSessionService.hasAutoTicketProvider(),
                    )
                }
                is UpdateCheckResult.UpToDate -> {
                    if (manual) {
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.toast_update_latest, BuildConfig.VERSION_NAME),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                is UpdateCheckResult.Error -> {
                    Log.w("AppUpdater", "Update check failed: ${result.message}")
                    if (manual) {
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.toast_update_failed, result.message),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
    }

    private fun startUpdateDownloadAndInstall(release: ReleaseInfo) {
        if (!AppUpdater.canRequestPackageInstalls(this)) {
            updateDialogState.value = updateDialogState.value?.copy(
                needsInstallPermission = true,
                errorMessage = null,
            )
            return
        }
        updateDownloadJob?.cancel()
        updateDialogState.value = updateDialogState.value?.copy(
            isDownloading = true,
            downloadedBytes = 0L,
            totalBytes = release.apkSizeBytes,
            needsInstallPermission = false,
            errorMessage = null,
        )
        updateDownloadJob = lifecycleScope.launch {
            runCatching {
                val apkFile = AppUpdater.downloadApk(this@MainActivity, release) { dl, total ->
                    runOnUiThread {
                        updateDialogState.value = updateDialogState.value?.copy(
                            isDownloading = true,
                            downloadedBytes = dl,
                            totalBytes = total,
                        )
                    }
                }
                pendingInstallApk = apkFile
                updateDialogState.value = updateDialogState.value?.copy(isDownloading = false)
                if (AppUpdater.canRequestPackageInstalls(this@MainActivity)) {
                    pendingInstallApk = null
                    AppUpdater.launchApkInstaller(this@MainActivity, apkFile)
                    updateDialogState.value = null
                } else {
                    updateDialogState.value = updateDialogState.value?.copy(needsInstallPermission = true)
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) return@onFailure
                Log.w("AppUpdater", "APK download/install failed", err)
                updateDialogState.value = updateDialogState.value?.copy(
                    isDownloading = false,
                    errorMessage = err.message ?: err.javaClass.simpleName,
                )
            }
        }
    }

    private fun resumePendingApkInstallIfAllowed() {
        if (!AppUpdater.canRequestPackageInstalls(this)) return
        val apk = pendingInstallApk
        if (apk != null && apk.exists()) {
            pendingInstallApk = null
            updateDialogState.value = null
            runCatching { AppUpdater.launchApkInstaller(this, apk) }
            return
        }
        val dialog = updateDialogState.value
        if (dialog != null && dialog.needsInstallPermission && !dialog.isDownloading) {
            startUpdateDownloadAndInstall(dialog.release)
        }
    }

    private fun missingPermissions(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Intentionally do NOT request POST_NOTIFICATIONS: on Android 13+ the foreground service
            // keeps BLE auto-wake and background AI running without showing a persistent shade card.
            add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        add(Manifest.permission.RECORD_AUDIO)
    }.filter {
        ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
    }

    private fun requestNeededPermissions() {
        val needed = missingPermissions()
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
                onSuccess = { r -> getString(if (r.ok) R.string.selftest_pass else R.string.selftest_fail) + r.format() },
                onFailure = { e -> "${e.message ?: e.javaClass.simpleName}" },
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

        val bonded = remember(version) { GlassSessionService.bondedDevices(this) }
        val hasPermissions = remember(version) { missingPermissions().isEmpty() }

        if (showOnboarding.value) {
            OnboardingScreen(
                ui = OnboardingUiState(
                    hasPermissions = hasPermissions,
                    connected = session.connected,
                    connecting = session.connecting,
                    savedMac = prefs.savedDeviceMac,
                    savedName = prefs.savedDeviceName,
                    bondedDevices = bonded,
                    scannedDevices = session.scannedDevices,
                    isScanning = session.isScanning,
                    hasApiKey = prefs.apiKey.isNotBlank(),
                    hasAutoTicketProvider = GlassSessionService.hasAutoTicketProvider(),
                ),
                onRequestPermissions = { requestNeededPermissions() },
                onSelectDevice = { dev: ScannedGlass ->
                    prefs.savedDeviceMac = dev.mac
                    prefs.savedDeviceName = dev.name
                    prefsVersion.value++
                    GlassSessionService.startForDevice(this@MainActivity, dev.mac)
                },
                onToggleScan = { sendServiceAction(GlassSessionService.ACTION_TOGGLE_SCAN) },
                onSaveApiKey = { key ->
                    prefs.apiKey = key
                    prefsVersion.value++
                    Toast.makeText(this@MainActivity, getString(R.string.toast_key_saved), Toast.LENGTH_SHORT).show()
                },
                onFinish = {
                    prefs.onboardingCompleted = true
                    showOnboarding.value = false
                    requestNeededPermissions()
                },
                onSkip = {
                    prefs.onboardingCompleted = true
                    showOnboarding.value = false
                },
            )
            return
        }

        val tabLive = stringResource(R.string.tab_live)
        val tabTimeline = stringResource(R.string.tab_timeline)
        val tabGallery = stringResource(R.string.tab_gallery)
        val tabSettings = stringResource(R.string.tab_settings)
        val tabs = remember(tabLive, tabTimeline, tabGallery, tabSettings) {
            listOf(
                FloatingTabItem("live", tabLive, OpenLensIcons.Mic),
                FloatingTabItem("timeline", tabTimeline, OpenLensIcons.Chat),
                FloatingTabItem("gallery", tabGallery, OpenLensIcons.Photo),
                FloatingTabItem("controls", tabSettings, OpenLensIcons.Sliders),
            )
        }

        val filteredSessions = remember(session.timelineSessions, searchQuery) {
            if (searchQuery.isBlank()) session.timelineSessions
            else OpenLensApplication.instance.timelineDb.listSessions(searchQuery)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(c.groupedBackground)
                .statusBarsPadding(),
        ) {
            // Clean top header with status pill
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            ) {
                Text(
                    text = when (selectedTab) {
                        "live" -> "OpenLens"
                        "timeline" -> stringResource(R.string.title_timeline)
                        "gallery" -> stringResource(R.string.title_gallery)
                        else -> stringResource(R.string.title_settings)
                    },
                    style = MaterialTheme.typography.headlineLarge,
                    color = c.labelPrimary,
                    modifier = Modifier.align(Alignment.CenterStart),
                )
                Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                    GlassStatusPill(
                        connected = session.connected,
                        connecting = session.connecting,
                        needsUnlock = session.needsUnlockGuide,
                        deviceName = session.deviceName.ifBlank { prefs.savedDeviceName },
                        batteryPercent = session.batteryPercent,
                        onClick = {
                            if (!session.connected && prefs.savedDeviceMac.isNotBlank()) {
                                GlassSessionService.startForDevice(this@MainActivity, prefs.savedDeviceMac)
                            } else {
                                selectedTab = "controls"
                            }
                        },
                    )
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                when (selectedTab) {
                    "live" -> LiveScreen(
                        ui = LiveUiState(
                            connected = session.connected,
                            connecting = session.connecting,
                            hasSavedDevice = prefs.savedDeviceMac.isNotBlank(),
                            deviceName = session.deviceName,
                            batteryPercent = session.batteryPercent,
                            isActive = session.isActive,
                            isTranslateMode = session.isTranslateMode,
                            isLiveVisionOn = session.isLiveVisionOn,
                            isQuietMode = prefs.quietMode,
                            needsUnlockGuide = session.needsUnlockGuide,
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
                                    showOnboarding.value = true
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
                        onOpenSetupGuide = { showOnboarding.value = true },
                        onRecheckUnlock = {
                            Toast.makeText(this@MainActivity, getString(R.string.toast_rechecking_unlock), Toast.LENGTH_SHORT).show()
                            sendServiceAction(GlassSessionService.ACTION_AUTHENTICATE)
                        },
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
                        },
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
                            Toast.makeText(this@MainActivity, getString(R.string.toast_saved_gallery), Toast.LENGTH_SHORT).show()
                        },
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
                            remapSingleIdle = prefs.remapAiSingleIdle,
                            remapSingleActive = prefs.remapAiSingleActive,
                            remapDouble = prefs.remapAiDouble,
                            remapWakeWord = prefs.remapWakeWord,
                            authStatusText = session.authStatusText,
                            liveGoogleSearch = prefs.liveGoogleSearch,
                            liveThinkingLevel = prefs.liveThinkingLevel,
                            liveProactiveVideo = prefs.liveProactiveVideo,
                            echoSuppressionEnabled = prefs.echoSuppressionEnabled,
                            liveVisionGlassesMic = prefs.liveVisionGlassesMic,
                            answerDetail = prefs.answerDetail,
                            speechPace = prefs.speechPace,
                            snapshotRetentionDays = prefs.snapshotRetentionDays,
                            persistentNotifHidden = remember(version) { isPersistentNotificationHidden() },
                            autoCheckUpdates = prefs.autoCheckUpdates,
                            updateChecking = updateChecking.value,
                            apiTestRunning = apiTestRunning.value,
                            apiTestReport = apiTestReport.value,
                        ),
                        onOpenSetupGuide = { showOnboarding.value = true },
                        onRunApiTest = { runGeminiSelfTest() },
                        onDismissApiTest = { apiTestReport.value = null; prefsVersion.value++ },
                        onToggleGoogleSearch = { enabled ->
                            prefs.liveGoogleSearch = enabled
                            prefsVersion.value++
                        },
                        onToggleThinkingLevel = {
                            prefs.liveThinkingLevel = if (prefs.liveThinkingLevel.equals("LOW", ignoreCase = true)) {
                                ""
                            } else {
                                SecurePreferences.DEFAULT_THINKING_LEVEL
                            }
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
                            prefs.snapshotRetentionDays = steps[(steps.indexOf(prefs.snapshotRetentionDays) + 1) % steps.size]
                            prefsVersion.value++
                        },
                        onOpenNotificationSettings = { openPersistentNotificationSettings() },
                        onCheckForUpdates = { checkForUpdates(manual = true) },
                        onToggleAutoCheckUpdates = { enabled ->
                            prefs.autoCheckUpdates = enabled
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
                                    getString(R.string.toast_pick_glasses_first),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            } else if (associator.isAssociated(prefs.savedDeviceMac)) {
                                val ok = associator.startObserving(prefs.savedDeviceMac)
                                Toast.makeText(
                                    this@MainActivity,
                                    getString(if (ok) R.string.toast_companion_already_on else R.string.toast_companion_already_fail),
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
                                        Toast.makeText(this@MainActivity, getString(R.string.toast_companion_ok), Toast.LENGTH_SHORT).show()
                                    },
                                    onError = { msg ->
                                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                    },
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
                            Toast.makeText(this@MainActivity, getString(R.string.toast_key_saved), Toast.LENGTH_SHORT).show()
                        },
                        onSaveTicket = { json ->
                            prefs.manualTicketJson = json
                            prefsVersion.value++
                            Toast.makeText(this@MainActivity, getString(R.string.toast_ticket_saved), Toast.LENGTH_SHORT).show()
                        },
                        onSaveModels = { live, trans, voice, lang ->
                            if (live.isNotBlank()) {
                                prefs.liveModelId = live
                                prefs.live1ExhaustedUntilMs = 0L
                            }
                            if (trans.isNotBlank()) prefs.translateModelId = trans
                            if (voice.isNotBlank()) prefs.voiceName = voice
                            if (lang.isNotBlank()) prefs.translateTargetLang = lang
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
                        },
                    )
                }
            }

            // Clean native-proportioned bottom navigation bar
            IosFloatingTabBar(
                items = tabs,
                selectedId = selectedTab,
                onSelect = { selectedTab = it },
                modifier = Modifier.navigationBarsPadding(),
            )
        }

        if (showStarSheet.value) {
            GitHubStarSheet(
                onOpenGitHub = {
                    prefs.starPromptDismissed = true
                    showStarSheet.value = false
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(OPENLENS_GITHUB_URL)))
                    }
                },
                onLater = {
                    showStarSheet.value = false
                },
                onNeverShowAgain = {
                    prefs.starPromptDismissed = true
                    showStarSheet.value = false
                },
            )
        }

        updateDialogState.value?.let { dialogState ->
            UpdateAvailableDialog(
                state = dialogState,
                onDownloadAndInstall = { startUpdateDownloadAndInstall(dialogState.release) },
                onOpenInstallPermission = {
                    runCatching { AppUpdater.openInstallPermissionSettings(this@MainActivity) }
                },
                onOpenReleasePage = {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(dialogState.release.htmlUrl)))
                    }
                },
                onSkipVersion = {
                    prefs.skippedUpdateTag = dialogState.release.tagName
                    updateDialogState.value = null
                },
                onDismiss = {
                    updateDialogState.value = null
                },
            )
        }
    }
}
