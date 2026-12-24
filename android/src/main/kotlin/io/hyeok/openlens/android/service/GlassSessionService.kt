package io.hyeok.openlens.android.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.provider.MediaStore
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.hyeok.openlens.MainActivity
import io.hyeok.openlens.OpenLensApplication
import io.hyeok.openlens.R
import io.hyeok.openlens.BuildConfig
import io.hyeok.openlens.android.audio.FallbackMicRoute
import io.hyeok.openlens.android.audio.LocalMicStreamer
import io.hyeok.openlens.android.audio.MicDebugRecorder
import io.hyeok.openlens.android.audio.OpusBleDecoder
import io.hyeok.openlens.android.audio.PcmAudioPlayer
import io.hyeok.openlens.android.audio.SoundCue
import io.hyeok.openlens.android.audio.SoundCuePlayer
import io.hyeok.openlens.android.ble.BleConnectionState
import io.hyeok.openlens.android.ble.BleGlassesClient
import io.hyeok.openlens.android.ble.ScannedGlass
import io.hyeok.openlens.android.data.SecurePreferences
import io.hyeok.openlens.android.data.SnapshotStore
import io.hyeok.openlens.android.data.TimelineDatabase
import io.hyeok.openlens.android.data.TimelineEntry
import io.hyeok.openlens.android.network.GlassesMediaSyncManager
import io.hyeok.openlens.android.network.MediaSyncProgress
import io.hyeok.openlens.android.network.RtspFrameGrabber
import io.hyeok.openlens.android.network.RtspNetworkBinder
import io.hyeok.openlens.android.network.RtspP2pConnector
import io.hyeok.openlens.android.tools.PhoneActionExecutor
import io.hyeok.openlens.core.auth.AuthHandshakePlanner
import io.hyeok.openlens.core.auth.AuthOutcome
import io.hyeok.openlens.core.auth.ManualTicketProvider
import io.hyeok.openlens.core.auth.TicketProvider
import io.hyeok.openlens.core.auth.TicketProviderFactory
import java.util.ServiceLoader
import io.hyeok.openlens.core.protocol.BleFrame
import io.hyeok.openlens.core.protocol.Cmd
import io.hyeok.openlens.core.protocol.GlassesCommands
import io.hyeok.openlens.core.protocol.GlassesEvent
import io.hyeok.openlens.core.protocol.GlassesEvents
import io.hyeok.openlens.core.protocol.SnapshotAssembler
import io.hyeok.openlens.core.protocol.VoiceState
import io.hyeok.openlens.core.realtime.LiveWebSocketProtocol
import io.hyeok.openlens.core.realtime.OkHttpLiveProvider
import io.hyeok.openlens.core.realtime.RealtimeConfig
import io.hyeok.openlens.core.realtime.RealtimeEvent
import io.hyeok.openlens.core.realtime.ToolResponse
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import io.hyeok.openlens.core.session.ButtonRemapConfig
import io.hyeok.openlens.core.session.Cues
import io.hyeok.openlens.core.session.LinkRecovery
import io.hyeok.openlens.core.session.LinkState
import io.hyeok.openlens.core.session.RemapAction
import io.hyeok.openlens.core.session.MicAction
import io.hyeok.openlens.core.session.MicStreamWatchdog
import io.hyeok.openlens.core.session.SessionEffect
import io.hyeok.openlens.core.session.SessionResume
import io.hyeok.openlens.core.session.SessionState
import io.hyeok.openlens.core.session.SessionStateMachine
import io.hyeok.openlens.core.session.TriggerInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Foreground service hosting the native OpenLens session core:
 * BLE GATT transport, SessionStateMachine, RFC 6716 Opus decoder, 24kHz A2DP PCM playback,
 * Live WebSocket client, local SQLite timeline persistence, and on-demand SoftAP RTSP binding.
 *
 * Designed for zero idle battery: started by CompanionDeviceService / ACL receiver or user tap,
 * and stops itself cleanly once glasses disconnect.
 */
class GlassSessionService : Service() {

    private data class PendingSnapshot(
        val autoPrompt: String?,
        val saveAsNote: Boolean,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateMutex = Mutex()

    private lateinit var prefs: SecurePreferences
    private lateinit var timelineDb: TimelineDatabase
    private lateinit var snapshotStore: SnapshotStore
    private lateinit var mediaSyncManager: GlassesMediaSyncManager
    private lateinit var bleClient: BleGlassesClient
    private lateinit var liveProvider: OkHttpLiveProvider
    private lateinit var opusDecoder: OpusBleDecoder
    private lateinit var localMic: LocalMicStreamer
    private lateinit var pcmPlayer: PcmAudioPlayer
    private lateinit var cuePlayer: SoundCuePlayer
    private lateinit var rtspBinder: RtspNetworkBinder
    private lateinit var rtspP2pConnector: RtspP2pConnector
    private lateinit var rtspGrabber: RtspFrameGrabber
    private lateinit var phoneActions: PhoneActionExecutor
    private val snapshotAssembler = SnapshotAssembler()

    // Unbounded: the model streams audio faster than real time; a bounded queue with trySend
    // silently dropped the tail of long answers.
    private val playbackQueue = Channel<ByteArray>(Channel.UNLIMITED)
    private var micRecorder: MicDebugRecorder? = null
    private var playbackJob: Job? = null
    private var heartbeatJob: Job? = null
    private var rtspHeartbeatJob: Job? = null
    private var bleVisionLoopJob: Job? = null
    private var rtspBootWatchdogJob: Job? = null
    private var rtspP2pJob: Job? = null
    private var micUpgradeWatchdogJob: Job? = null
    private var snapshotResumeWatchdogJob: Job? = null
    private var silenceTimerJob: Job? = null
    private var liveConnectJob: Job? = null
    private var mediaSyncJob: Job? = null

    /** Cached JPEG from double-press `CAPTURE_SNAPSHOT_AND_ASK` so a follow-up `capture_snapshot` tool call reuses it without re-shooting. */
    @Volatile private var recentButtonSnapshotBytes: ByteArray? = null
    @Volatile private var recentButtonSnapshotAtMs: Long = 0L
    /** Last time any BLE packet arrived from the glasses; used by the stall-recovery watchdog. */
    @Volatile private var lastBleActivityMs: Long = 0L
    @Volatile private var lastBleStallReconnectMs: Long = 0L
    /** Auto-reconnect counter for abnormal Live WebSocket closures (reset on SetupComplete). */
    @Volatile private var liveReconnectAttempts: Int = 0

    @Volatile private var sessionState: SessionState = SessionState.Idle
    @Volatile private var activeMac: String = ""
    @Volatile private var activeName: String = ""
    @Volatile private var wasEverConnected: Boolean = false
    /** Whether the firmware auth gate is currently open (reset on every new connection). */
    @Volatile private var gatePassed: Boolean = false
    /** True once an auth attempt this connection ended in rejection/expiry/error. */
    @Volatile private var lastAuthFailed: Boolean = false
    /** Whether an auth handshake has run (at least started) on the current connection. */
    @Volatile private var authAttempted: Boolean = false
    /** BLE LE link encryption status from `0x73 [26, 00/01]`; null until observed. */
    @Volatile private var bleLinkEncrypted: Boolean? = null
    @Volatile private var bleEncryptWaiter: CompletableDeferred<Boolean>? = null
    @Volatile private var isRepairingBond: Boolean = false
    @Volatile private var bleBondRepairAttempted: Boolean = false
    @Volatile private var pendingMigrateOldBindId: String? = null
    private val authMutex = Mutex()
    /** MAC of the glasses [linkRecovery] is bringing back. */
    @Volatile private var recoveringMac: String = ""
    private val sessionResume = SessionResume()
    private val linkRecovery = LinkRecovery(scope, object : LinkRecovery.Link {
        private var wifiLeftOn = false

        override val state: LinkState
            get() = when (bleClient.connectionState.value) {
                BleConnectionState.DISCONNECTED -> LinkState.DOWN
                BleConnectionState.CONNECTING -> LinkState.CONNECTING
                BleConnectionState.READY -> LinkState.READY
            }
        override val unlocked: Boolean get() = gatePassed

        override suspend fun endSession() {
            // No stop frames here: the link does not answer. [onRestored] sends them.
            wifiLeftOn = visionWifiStarted
            // Ending the session writes its last turn to the timeline and forgets its id.
            sessionResume.capture(sessionState, currentSessionId, System.currentTimeMillis())
            if (!endSessionWithError()) sessionResume.clear()
            SessionStateHolder.update { it.copy(statusLine = linkRecoveringStatus()) }
        }

        override fun disconnect() = bleClient.disconnect()
        override fun connect() = connectToDevice(recoveringMac)

        override suspend fun onRestored(unlocked: Boolean) {
            Log.i(TAG, "BLE link restored after a stall (unlocked=$unlocked)")
            if (unlocked && sessionState == SessionState.Idle) {
                // The glasses never heard that the session ended. Left in continuous voice mode they
                // would not report the AI button; left in RTSP mode they would refuse the microphone.
                if (wifiLeftOn) bleClient.sendFrame(GlassesCommands.stopWifi())
                bleClient.sendFrame(GlassesCommands.stopAiVoice())
                bleClient.sendFrame(GlassesCommands.voiceState(VoiceState.LISTENING))
            }
            if (sessionResume.isPending) resumeStalledSession(if (wifiLeftOn) RESUME_AFTER_WIFI_MS else RESUME_AFTER_STOP_MS)
        }

        override fun onFailed() {
            sessionResume.clear()
            Log.w(TAG, "BLE link did not come back after a stall")
            if (!isScanning && !isRepairingBond) disconnectAndStop(getString(R.string.svc_disconnected_idle))
        }
    })
    @Volatile private var isScanning: Boolean = false
    @Volatile private var snapshotFastMode: Boolean = false
    @Volatile private var pendingSnapshot: PendingSnapshot? = null
    @Volatile private var pendingToolSnapshot: CompletableDeferred<ByteArray>? = null
    /** Timestamp when we last sent `0x41 [02,01,07,01]` so its `0x73 [03,01]` echo is not misread as a stop press. */
    @Volatile private var lastContinuousStartSentMs: Long = 0L
    @Volatile private var continuousMicActive: Boolean = false
    @Volatile private var pendingContinuousUpgrade: Boolean = false
    @Volatile private var pausedMicForCamera: Boolean = false
    /** The last `0x07` was refused because the glasses are doing something else (recording, transfer...). */
    @Volatile private var micBlockedByMode: Boolean = false
    /** True while the ongoing notification shows a session text that must be cleared when it ends. */
    @Volatile private var notificationShowsSession: Boolean = false
    @Volatile private var retriedSnapAfterBusy7: Boolean = false
    @Volatile private var retriedRtspAfterBusy7: Boolean = false
    @Volatile private var rtspFallbackChannelTried: Boolean = false
    @Volatile private var bleVisionSnapWaiter: CompletableDeferred<Unit>? = null
    @Volatile private var modelSpeakingActive: Boolean = false
    @Volatile private var echoMuteUntilMs: Long = 0L
    @Volatile private var lastAudioFrameMs: Long = 0L
    @Volatile private var continuousBleSnapPending: Boolean = false
    @Volatile private var rtspBootAcked: Boolean = false
    @Volatile private var p2pConnected: Boolean = false
    @Volatile private var rtspStreamingActive: Boolean = false
    @Volatile private var firstLiveVisionFramePending: Boolean = false
    @Volatile private var rtspRetryCount: Int = 0
    @Volatile private var lastInteractionStatus: String = ""
    /** True when a filler `TurnComplete` arrived while `interactionStatus` was still `IN_PROGRESS`. */
    @Volatile private var deferredTurnCompleteWhileInProgress: Boolean = false
    /** True while the RTSP stream's own audio track is the session microphone. */
    @Volatile private var rtspMicActive: Boolean = false
    @Volatile private var debugOpusFrames: Long = 0
    @Volatile private var micResumeSentAtMs: Long = 0L
    @Volatile private var snapshotReadyAtMs: Long = 0L
    @Volatile private var snapshotMicFramesAtReady: Long = 0L
    @Volatile private var lastUserVoiceMs: Long = 0L
    private var loudMicFrames: Int = 0
    @Volatile private var lastVisionFrameMs: Long = 0L
    @Volatile private var classicCheckJob: Job? = null
    private val classicLock = Any()
    @Volatile private var rtspExitMicRetries: Int = 0
    private val micResumeMutex = Mutex()
    /** Until then a capture-done notification belongs to an abandoned loop frame, not a button press. */
    @Volatile private var orphanSnapshotUntilMs: Long = 0L
    @Volatile private var visionFrameRequest: CompletableDeferred<ByteArray>? = null
    @Volatile private var visionWifiStarted: Boolean = false
    private var throughputResetJob: Job? = null
    /** Wall-clock end of the thumbnail transfer in flight (0 = none); chunks outside it are strays. */
    @Volatile private var snapshotTransferUntilMs: Long = 0L
    @Volatile private var snapshotCaptureRetried = false
    @Volatile private var snapshotFailedAtMs: Long = 0L
    /** When the retry of a failed capture went out; Long.MAX_VALUE while it is still scheduled. */
    @Volatile private var snapshotRetrySentAtMs: Long = 0L
    /** Last snapshot shown to the model in this conversation (what "keep this photo" refers to). */
    @Volatile private var lastSessionSnapshotPath: String? = null
    @Volatile private var lastUserInputAtMs: Long = 0L
    /** Bumped by every chunk request and by the end of a transfer; lets a stall check see progress. */
    @Volatile private var snapshotChunkSeq: Int = 0
    /** Whether the foreground service currently holds the `microphone` type (see [ensureForeground]). */
    @Volatile private var fgsMicrophoneType = false
    @Volatile private var lastToolSnapshotAtMs: Long = 0L
    /**
     * Per-call slot through which a glasses tool hands back an image for its own function response
     * (see snapshotDelivery). It rides in the coroutine context so concurrent tool calls cannot mix.
     */
    private class ToolImageSlot : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<ToolImageSlot>
        @Volatile var image: ByteArray? = null
    }
    private val classicEnableSentAt = ArrayDeque<Long>()
    /** Most recent RTSP frame (JPEG) and when it arrived; lets `capture_snapshot` answer during live vision. */
    @Volatile private var lastRtspFrame: ByteArray? = null
    @Volatile private var lastRtspFrameAtMs: Long = 0L
    /** Bumped per grabber start so a superseded mic-decision wait exits. */
    @Volatile private var rtspGrabGen: Int = 0
    @Volatile private var lastRtspUrl: String? = null
    private val rtspStartLock = Any()
    @Volatile private var liveSessionGen: Int = 0
    @Volatile private var currentSessionId: String = ""
    @Volatile private var pendingResumeContext: String? = null
    private val sessionTurns = mutableListOf<LiveChatTurn>()

    private val turnUserBuf = StringBuilder()
    private val turnAssistantBuf = StringBuilder()
    private val turnToolBadges = mutableListOf<String>()
    private var turnSnapshotPath: String? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as OpenLensApplication
        prefs = app.prefs
        timelineDb = app.timelineDb
        snapshotStore = SnapshotStore(this)
        mediaSyncManager = GlassesMediaSyncManager(this, snapshotStore)
        runCatching {
            getSystemService(AudioManager::class.java)?.registerAudioDeviceCallback(audioDeviceCallback, null)
        }

        bleClient = BleGlassesClient(this, scope)
        val httpClient = OkHttpLiveProvider.defaultClient()
        liveProvider = OkHttpLiveProvider(
            client = httpClient,
            // Debug builds log every non-audio Live message (media payloads masked) so a missing
            // tool call can be told apart from one the parser dropped.
            wireLogger = if (BuildConfig.DEBUG) {
                { dir, msg -> msg.chunked(3_500).forEach { Log.d("LiveWire", "$dir $it") } }
            } else {
                null
            },
        )
        opusDecoder = OpusBleDecoder()
        localMic = LocalMicStreamer(this)
        pcmPlayer = PcmAudioPlayer().apply { quietMode = prefs.quietMode }
        cuePlayer = SoundCuePlayer().apply { quietMode = prefs.quietMode }
        rtspBinder = RtspNetworkBinder(this)
        rtspP2pConnector = RtspP2pConnector(this, scope)
        rtspGrabber = RtspFrameGrabber(this)
        if (BuildConfig.DEBUG) {
            micRecorder = MicDebugRecorder(File(getExternalFilesDir(null) ?: filesDir, "debug"))
        }
        phoneActions = PhoneActionExecutor(
            context = this,
            prefs = prefs,
            timelineDb = timelineDb,
            httpClient = httpClient,
            onGlassesTool = ::handleGlassesTool,
        )

        createNotificationChannel()
        startPlaybackLoop()
        observeBleState()
        observeBleEvents()
        observeLiveEvents()
        refreshLocalStoresInUi()
        if (BuildConfig.DEBUG) {
            ContextCompat.registerReceiver(
                this, debugReceiver, android.content.IntentFilter("io.hyeok.openlens.DEBUG"),
                ContextCompat.RECEIVER_EXPORTED,
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Debug builds only: `adb shell am broadcast -a io.hyeok.openlens.DEBUG --es action toggle_session`
     * (or `--es say <text_with_underscores>`) drives the service without opening the activity, so
     * behaviour of a service that was started from the background can be tested as it really is.
     */
    private val debugReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = when (intent.getStringExtra("action")) {
                "toggle_session" -> ACTION_TOGGLE_SESSION
                "toggle_vision" -> ACTION_TOGGLE_VISION
                "snapshot" -> ACTION_CAPTURE_SNAPSHOT
                else -> null
            }
            if (action != null) onStartCommand(Intent(action), 0, 0)
            if (intent.getStringExtra("action") == "stall") startLinkRecovery("debug request")
            intent.getStringExtra("say")?.let { raw ->
                onStartCommand(Intent(ACTION_DEBUG_SAY).putExtra(EXTRA_DEBUG_TEXT, raw.replace('_', ' ')), 0, 0)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground(SessionStateHolder.state.value.statusLine)
        val action = intent?.action ?: return START_NOT_STICKY

        when (action) {
            ACTION_CONNECT -> {
                val mac = intent.getStringExtra(EXTRA_MAC)?.uppercase()
                    ?.takeIf { it.isNotBlank() } ?: prefs.savedDeviceMac.uppercase()
                if (mac.isNotBlank()) {
                    connectToDevice(mac)
                } else {
                    stopServiceCleanly("연결할 안경이 선택되지 않았습니다")
                }
            }

            ACTION_DISCONNECT -> {
                disconnectAndStop("안경 연결을 해제했습니다")
            }

            ACTION_STOP_IF_DEVICE -> {
                val mac = intent.getStringExtra(EXTRA_MAC)?.uppercase().orEmpty()
                val sameDevice = mac.isBlank() || activeMac.equals(mac, ignoreCase = true)
                if (isRepairingBond || linkRecovery.isRunning) {
                    Log.i(TAG, "Ignoring STOP_IF_DEVICE($mac): BLE bond repair or link recovery in progress")
                } else if (sameDevice && bleClient.connectionState.value == BleConnectionState.READY) {
                    // One transport (BR/EDR or LE) dropping is not the glasses powering off; if they
                    // really went away, the GATT link reports DISCONNECTED and we stop then.
                    Log.i(TAG, "Ignoring STOP_IF_DEVICE($mac): GATT link still ready")
                    requestClassicAudioCheck("Classic link dropped", CLASSIC_DROP_CHECK_MS)
                } else if (sameDevice) {
                    disconnectAndStop("안경이 꺼져 자동 대기 모드로 전환했습니다")
                }
            }

            ACTION_TOGGLE_SCAN -> {
                if (isScanning) {
                    bleClient.stopScan()
                    isScanning = false
                    SessionStateHolder.update { it.copy(isScanning = false) }
                    if (bleClient.connectionState.value == BleConnectionState.DISCONNECTED) {
                        stopServiceCleanly()
                    }
                } else {
                    isScanning = true
                    SessionStateHolder.update { it.copy(isScanning = true) }
                    bleClient.startBroadScan()
                }
            }

            ACTION_AUTHENTICATE -> {
                scope.launch {
                    if (bleClient.connectionState.value != BleConnectionState.READY) {
                        val mac = activeMac.ifBlank { prefs.savedDeviceMac }.uppercase()
                        if (mac.isNotBlank()) connectToDevice(mac)
                    } else {
                        SessionStateHolder.update {
                            it.copy(
                                authStatusText = getString(R.string.svc_checking_unlock),
                                statusLine = getString(R.string.svc_checking_unlock),
                            )
                        }
                        val alreadyOpen = authMutex.withLock {
                            probeGateWithoutTicketLocked(updateUiWhenLocked = !canAuthenticate())
                        }
                        if (!alreadyOpen && canAuthenticate()) {
                            runAuthHandshake()
                        }
                    }
                }
            }

            ACTION_MIGRATE_USER_BIND -> {
                val oldId = intent.getStringExtra(EXTRA_OLD_BIND_ID)?.trim().orEmpty()
                if (oldId.isNotEmpty()) {
                    pendingMigrateOldBindId = oldId
                    if (bleClient.connectionState.value == BleConnectionState.READY) {
                        scope.launch { runAuthHandshake() }
                    } else {
                        val mac = prefs.savedDeviceMac.uppercase()
                        if (mac.isNotBlank()) connectToDevice(mac)
                    }
                }
            }

            ACTION_TOGGLE_SESSION -> {
                scope.launch {
                    val trigger = TriggerInput.AiButtonSingle
                    dispatchTrigger(trigger)
                }
            }

            ACTION_SET_TRANSLATE -> {
                val wantTranslate = intent.getBooleanExtra(EXTRA_BOOL, false)
                scope.launch {
                    val isCurrentlyTranslate = sessionState == SessionState.Translating
                    if (wantTranslate && !isCurrentlyTranslate) {
                        dispatchTrigger(TriggerInput.WatchToggleTranslate)
                    } else if (!wantTranslate && isCurrentlyTranslate) {
                        dispatchTrigger(TriggerInput.WatchToggleTranslate)
                    } else {
                        SessionStateHolder.update { it.copy(isTranslateMode = wantTranslate) }
                    }
                }
            }

            ACTION_CAPTURE_SNAPSHOT -> {
                scope.launch {
                    dispatchTrigger(TriggerInput.AiButtonDouble)
                }
            }

            ACTION_TOGGLE_VISION -> {
                scope.launch {
                    dispatchTrigger(TriggerInput.WatchToggleVision)
                }
            }

            ACTION_ASK_SNAPSHOT_FILE -> {
                val path = intent.getStringExtra(EXTRA_PATH).orEmpty()
                scope.launch { askAboutExistingSnapshot(path) }
            }

            ACTION_CONTINUE_SESSION -> {
                val sid = intent.getStringExtra(EXTRA_SESSION_ID)?.trim().orEmpty()
                if (sid.isNotEmpty()) {
                    scope.launch { continueExistingSession(sid) }
                }
            }

            ACTION_REFRESH_MEDIA -> {
                scope.launch {
                    if (bleClient.connectionState.value == BleConnectionState.READY) {
                        bleClient.sendFrame(GlassesCommands.mediaCountQuery())
                    }
                    refreshLocalStoresInUi()
                }
            }

            ACTION_SYNC_MEDIA -> {
                scope.launch { syncGlassesMedia() }
            }

            ACTION_DELETE_MEDIA -> {
                val ids = intent.getStringArrayListExtra(EXTRA_DELETE_IDS).orEmpty().toSet()
                val paths = intent.getStringArrayListExtra(EXTRA_DELETE_PATHS).orEmpty().toSet()
                scope.launch(Dispatchers.IO) {
                    var deleted = 0
                    if (ids.isNotEmpty()) {
                        val toDelete = SessionStateHolder.state.value.galleryMedia.filter { it.id in ids }
                        deleted += snapshotStore.deleteItems(toDelete)
                    }
                    if (paths.isNotEmpty()) {
                        deleted += snapshotStore.deleteSnapshotFiles(paths.map { File(it) })
                    }
                    Log.i(TAG, "Deleted $deleted media item(s)")
                    refreshLocalStoresInUi()
                }
            }

            ACTION_SAVE_SNAPSHOT_TO_GALLERY -> {
                val paths = intent.getStringArrayListExtra(EXTRA_DELETE_PATHS).orEmpty()
                scope.launch(Dispatchers.IO) {
                    var saved = 0
                    for (p in paths) {
                        if (snapshotStore.copySnapshotToGallery(File(p)) != null) saved++
                    }
                    Log.i(TAG, "Copied $saved snapshot(s) to Gallery")
                    refreshLocalStoresInUi()
                }
            }

            ACTION_SET_WAKEWORD -> {
                val enabled = intent.getBooleanExtra(EXTRA_BOOL, true)
                scope.launch {
                    SessionStateHolder.update { it.copy(wakeWordEnabled = enabled) }
                    if (bleClient.connectionState.value == BleConnectionState.READY) {
                        bleClient.sendFrame(GlassesCommands.setWakeWord(enabled))
                    }
                }
            }

            ACTION_DEBUG_SAY -> {
                // Debug builds only: put a typed question into the running Live session, as if spoken.
                val text = intent.getStringExtra(EXTRA_DEBUG_TEXT).orEmpty()
                if (BuildConfig.DEBUG && text.isNotBlank()) {
                    lastUserInputAtMs = System.currentTimeMillis()
                    val sent = liveProvider.sendRealtimeText(text)
                    Log.i(TAG, "DEBUG SAY sent=$sent state=$sessionState delivery=${prefs.snapshotDelivery}: $text")
                }
            }

            ACTION_DEBUG_BLE -> {
                // Debug builds only: send one documented frame ("41 0201070 1" = cmd + payload hex) and
                // report how many microphone (Opus) frames arrive in the following seconds.
                val hex = intent.getStringExtra(EXTRA_DEBUG_HEX).orEmpty().filter { it.isLetterOrDigit() }
                if (BuildConfig.DEBUG && hex.length >= 2 && hex.length % 2 == 0) {
                    scope.launch {
                        val bytes = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
                        val frame = BleFrame(bytes[0].toInt() and 0xFF, bytes.copyOfRange(1, bytes.size))
                        val before = debugOpusFrames
                        val sent = bleClient.sendFrame(frame)
                        Log.i(TAG, "DEBUG TX cmd=0x%02x payload=%s sent=%s state=%s".format(
                            frame.cmd, hex.substring(2), sent, sessionState))
                        repeat(3) { i ->
                            delay(1_000L)
                            Log.i(TAG, "DEBUG mic frames ${i + 1}s after TX: ${debugOpusFrames - before}")
                        }
                    }
                }
            }

            ACTION_REFRESH_CONFIG -> {
                pcmPlayer.quietMode = prefs.quietMode
                cuePlayer.quietMode = prefs.quietMode
                SessionStateHolder.update { it.copy(isQuietMode = prefs.quietMode) }
                if (bleClient.connectionState.value == BleConnectionState.DISCONNECTED && !isScanning) {
                    stopServiceCleanly()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        if (BuildConfig.DEBUG) runCatching { unregisterReceiver(debugReceiver) }
        runCatching {
            getSystemService(AudioManager::class.java)?.unregisterAudioDeviceCallback(audioDeviceCallback)
        }
        runCatching { bleClient.stopScan() }
        runCatching { bleClient.disconnect() }
        runCatching { liveProvider.disconnect() }
        runCatching { opusDecoder.stop() }
        runCatching { localMic.stop() }
        runCatching { pcmPlayer.release() }
        runCatching { rtspGrabber.stop() }
        runCatching { rtspP2pConnector.disconnect() }
        runCatching { rtspBinder.disconnect() }
        playbackQueue.close()
        scope.cancel()
    }

    private fun connectToDevice(mac: String) {
        // The user picked other glasses while the old link was being brought back.
        if (linkRecovery.isRunning && !mac.equals(recoveringMac, ignoreCase = true)) linkRecovery.cancel()
        val bleState = bleClient.connectionState.value
        if (activeMac.equals(mac, ignoreCase = true) && bleState != BleConnectionState.DISCONNECTED) {
            // CDM presence, the ACL receiver and the UI can all ask at once; reopening a live link
            // is what used to wedge the GATT client until the glasses were re-paired.
            Log.i(TAG, "connectToDevice($mac) ignored: already $bleState")
            return
        }
        if (isScanning) {
            bleClient.stopScan()
            isScanning = false
        }
        activeMac = mac
        activeName = prefs.savedDeviceName.ifBlank { mac }
        wasEverConnected = false
        gatePassed = false
        lastAuthFailed = false
        authAttempted = false
        bleLinkEncrypted = null
        bleEncryptWaiter?.cancel()
        bleEncryptWaiter = null
        SessionStateHolder.update {
            it.copy(
                connecting = true,
                connected = false,
                gateUnlocked = false,
                needsUnlockGuide = false,
                isScanning = false,
                deviceMac = activeMac,
                deviceName = activeName,
                statusLine = getString(R.string.svc_connecting_named, activeName)
            )
        }
        ensureForeground(getString(R.string.svc_connecting_named, activeName))
        bleClient.connect(mac, autoConnect = false)
    }

    private fun observeBleState() {
        scope.launch {
            bleClient.lastError.collect { err ->
                if (err != null) {
                    Log.w(TAG, "BLE error: $err")
                    SessionStateHolder.update { it.copy(statusLine = "안경 연결 실패: $err") }
                }
            }
        }
        scope.launch {
            bleClient.scannedDevices.collect { list ->
                SessionStateHolder.update { it.copy(scannedDevices = list) }
            }
        }
        scope.launch {
            bleClient.connectionState.collect { st ->
                when (st) {
                    BleConnectionState.CONNECTING -> {
                        SessionStateHolder.update { it.copy(connecting = true, connected = false) }
                    }
                    BleConnectionState.READY -> {
                        wasEverConnected = true
                        SessionStateHolder.update {
                            it.copy(
                                connected = true,
                                connecting = false,
                                deviceMac = activeMac,
                                deviceName = activeName,
                                statusLine = getString(R.string.svc_preparing)
                            )
                        }
                        ensureForeground(getString(R.string.svc_ready_short))
                        onBleReady()
                    }
                    BleConnectionState.DISCONNECTED -> {
                        synchronized(classicLock) { classicCheckJob?.cancel() }
                        SessionStateHolder.update { it.copy(audioLinkConnected = null) }
                        val shouldShutDown = wasEverConnected
                        gatePassed = false
                        authAttempted = false
                        bleLinkEncrypted = null
                        bleEncryptWaiter?.cancel()
                        bleEncryptWaiter = null
                        // No session survives its link; left active, the next button press would "stop" it.
                        stateMutex.withLock { sessionState = SessionState.Idle }
                        stopRealtimeInternal(sendBleEnd = false)
                        rtspP2pConnector.disconnect()
                        rtspBinder.disconnect()
                        SessionStateHolder.update {
                            it.copy(
                                connected = false,
                                connecting = false,
                                gateUnlocked = false,
                                needsUnlockGuide = false,
                                isActive = false,
                                isLiveVisionOn = false,
                                statusLine = when {
                                    linkRecovery.isRunning -> linkRecoveringStatus()
                                    shouldShutDown -> getString(R.string.svc_disconnected_idle)
                                    else -> getString(R.string.svc_idle_wait)
                                }
                            )
                        }
                        if (shouldShutDown && !isScanning && !isRepairingBond && !linkRecovery.isRunning) {
                            stopServiceCleanly()
                        }
                    }
                }
            }
        }
    }

    private suspend fun onBleReady() {
        delay(120)
        bleClient.sendFrame(GlassesCommands.batteryQuery())
        delay(80)
        bleClient.sendFrame(GlassesCommands.firmwareQuery())
        delay(80)
        bleClient.sendFrame(GlassesCommands.mediaCountQuery())
        delay(80)

        val bondState = bleClient.currentBondState()
        if (bondState == BluetoothDevice.BOND_NONE) {
            val encrypted = ensureBleLinkEncrypted()
            Log.i(TAG, "onBleReady: bleLinkEncrypted=$bleLinkEncrypted ensured=$encrypted bondState=$bondState")
        } else {
            // Already bonded (BR/EDR + LE dual bond saved): skip the 5.5s 0x69 poll and go straight
            // to 0x72+0x71 auth (<0.6s). If the 0x41 probe still returns 0x03, runAuthHandshakeLocked()
            // automatically repairs the bond.
            Log.i(TAG, "onBleReady: bondState=$bondState bleLinkEncrypted=$bleLinkEncrypted — proceeding directly to auth")
        }

        bleClient.sendFrame(GlassesCommands.wakeWordQuery())

        delay(100)
        // Always probe first: if the glasses are already unlocked (e.g., via the official app in
        // this power cycle, or non-gated firmware), never touch 0x72 or 0x71 user binding.
        val alreadyOpen = authMutex.withLock { probeGateWithoutTicketLocked(updateUiWhenLocked = !canAuthenticate()) }
        if (!alreadyOpen && canAuthenticate()) {
            runAuthHandshake()
        }
    }

    /**
     * Checks whether the glasses' AI/camera gate is already open without sending any ticket or
     * touching `0x71` user binding. Returns true when unlocked.
     */
    private suspend fun probeGateWithoutTicketLocked(updateUiWhenLocked: Boolean = true): Boolean {
        authAttempted = true
        val probe = bleClient.exchange(GlassesCommands.cameraConfigQuery(), Cmd.CAMERA)
        val probeHex = probe?.payload?.joinToString("") { "%02x".format(it) }
        Log.i(TAG, "Open-gate probe (0x41 [01,02]): $probeHex")
        val unlocked = probe != null && probe.payload.size > 1
        gatePassed = unlocked
        lastAuthFailed = !unlocked
        if (unlocked) {
            bleClient.sendFrame(GlassesCommands.wakeWordQuery())
            val qReply = bleClient.exchange(GlassesCommands.setSnapshotQuality(), Cmd.CAMERA)
            Log.i(TAG, "Set snapshot quality after open-gate probe: ${qReply?.payload?.joinToString("") { "%02x".format(it) }}")
            SessionStateHolder.update {
                it.copy(
                    gateUnlocked = true,
                    needsUnlockGuide = false,
                    authStatusText = getString(R.string.svc_ready_short),
                    statusLine = if (sessionState == SessionState.Idle) getString(R.string.svc_ready) else it.statusLine,
                )
            }
            if (sessionState == SessionState.Idle) {
                ensureForeground(getString(R.string.svc_ready_short))
            }
            synchronized(classicLock) { classicEnableSentAt.clear() }
            requestClassicAudioCheck("open-gate probe passed", CLASSIC_AUTH_CHECK_MS)
        } else if (updateUiWhenLocked) {
            SessionStateHolder.update {
                it.copy(
                    gateUnlocked = false,
                    needsUnlockGuide = true,
                    authStatusText = getString(R.string.svc_unlock_needed),
                    statusLine = getString(R.string.svc_unlock_hint),
                )
            }
        }
        return unlocked
    }

    /**
     * Ensures the BLE LE link is encrypted (`0x73 [26, 01]`).
     * On dual-mode glasses paired via Android Settings (BR/EDR only), the BLE LE link starts
     * unencrypted (`0x73 [26, 00]`) and firmware rejects `0x41`/`0x44`/`0x45` with 1-byte `0x03`
     * even after RSA `0x72` succeeds. Triggers either native `createBond(TRANSPORT_LE)` (when
     * unbonded) or firmware-initiated SMP encryption (`0x69 [02, 02, 00]`).
     */
    private suspend fun ensureBleLinkEncrypted(): Boolean {
        // Give the glasses a brief window to push their initial `0x73 [26, 00/01]` frame.
        if (bleLinkEncrypted == null) {
            repeat(6) {
                if (bleLinkEncrypted != null) return@repeat
                delay(75)
            }
        }
        if (bleLinkEncrypted == true) return true

        val queryReply = bleClient.exchange(GlassesCommands.linkSecurityQuery(), Cmd.LINK_SECURITY)
        Log.i(TAG, "BLE 0x69 query reply: ${queryReply?.payload?.joinToString("") { "%02x".format(it) }}")
        if (bleLinkEncrypted == true) return true

        val bondState = bleClient.currentBondState()
        val waiter = CompletableDeferred<Boolean>()
        bleEncryptWaiter = waiter

        if (bondState == BluetoothDevice.BOND_NONE) {
            Log.i(TAG, "BLE link unencrypted (bondState=NONE) — requesting createBond(TRANSPORT_LE)")
            SessionStateHolder.update { it.copy(statusLine = "안경 보안 연결 중이에요 (팝업이 뜨면 확인을 눌러 주세요)") }
            val started = bleClient.requestLeBond()
            Log.i(TAG, "createBond(TRANSPORT_LE) started=$started")
            if (started) {
                val ok = withTimeoutOrNull(18_000L) { waiter.await() } == true
                if (ok || bleLinkEncrypted == true) {
                    if (bleEncryptWaiter === waiter) bleEncryptWaiter = null
                    return true
                }
            }
        }

        // Either Classic BR/EDR is already bonded (LE LTK missing) or native LE bonding didn't finish:
        // ask firmware to initiate BLE SMP pairing/encryption via `0x69 [02, 02, 00]`.
        Log.i(TAG, "BLE link unencrypted (bondState=$bondState) — sending firmware 0x69 [02,02,00]")
        SessionStateHolder.update { it.copy(statusLine = "안경 보안 연결을 확인하고 있어요...") }
        val startReply = bleClient.exchange(GlassesCommands.requestLinkSecurity(), Cmd.LINK_SECURITY)
        Log.i(TAG, "BLE 0x69 start reply: ${startReply?.payload?.joinToString("") { "%02x".format(it) }}")

        // If 0x69 got no reply at all (null), don't waste 10s polling on firmware that ignores 0x69.
        val waitMs = if (startReply != null) 10_000L else 1_500L
        val ok = withTimeoutOrNull(waitMs) {
            if (startReply != null) {
                val pollJob = scope.launch {
                    repeat(5) {
                        delay(1_500L)
                        if (bleLinkEncrypted == true) return@launch
                        val st = bleClient.exchange(GlassesCommands.linkSecurityQuery(), Cmd.LINK_SECURITY)
                        Log.i(TAG, "BLE 0x69 poll reply: ${st?.payload?.joinToString("") { "%02x".format(it) }}")
                    }
                }
                try {
                    waiter.await()
                } finally {
                    pollJob.cancel()
                }
            } else {
                waiter.await()
            }
        } == true

        if (bleEncryptWaiter === waiter) bleEncryptWaiter = null
        return ok || bleLinkEncrypted == true
    }

    /**
     * Repairs a Classic BR/EDR-only Android bond (where `0x73 [26, 00]` stays unencrypted and
     * `0x41` returns `0x03` even after `0x72` passes) by removing the old bond, reconnecting GATT,
     * and triggering `createBond(TRANSPORT_LE)` so CTKD encrypts both BLE and Classic audio.
     */
    private suspend fun repairBleBondForEncryption(mac: String) {
        if (mac.isBlank() || isRepairingBond) return
        isRepairingBond = true
        try {
            Log.i(TAG, "Starting BLE-first CTKD bond repair for $mac")
            SessionStateHolder.update {
                it.copy(
                    statusLine = "안경 블루투스 연결을 다시 맞추고 있어요...",
                    authStatusText = "보안 연결 재설정 중..."
                )
            }
            bleClient.disconnect()
            delay(400L)

            val removed = bleClient.removeBond(mac)
            val unbonded = if (removed) {
                bleClient.waitForBondState(mac, BluetoothDevice.BOND_NONE, timeoutMs = 6_000L)
            } else {
                bleClient.currentBondState(mac) == BluetoothDevice.BOND_NONE
            }
            Log.i(TAG, "BLE bond repair removeBond=$removed unbonded=$unbonded state=${bleClient.currentBondState(mac)}")

            if (!unbonded) {
                SessionStateHolder.update {
                    it.copy(
                        statusLine = "폰 블루투스 설정에서 안경을 지운 뒤 다시 연결해 주세요",
                        authStatusText = "블루투스 재연결 필요"
                    )
                }
                // Reconnect GATT anyway so basic battery/status still works
                bleClient.connect(mac, autoConnect = false)
                return
            }

            // Give Android BT stack & glasses Classic ACL time to drop cleanly before BLE-first reconnect
            delay(1_800L)
            SessionStateHolder.update { it.copy(statusLine = "안경에 다시 연결하고 있어요...") }
            bleClient.connect(mac, autoConnect = false)
        } finally {
            // Keep isRepairingBond true until reconnect kicks off; clear after short grace window
            scope.launch {
                delay(4_000L)
                isRepairingBond = false
            }
        }
    }

    private suspend fun runAuthHandshake() = authMutex.withLock { runAuthHandshakeLocked() }

    private suspend fun runAuthHandshakeLocked() {
        authAttempted = true
        val autoProvider: TicketProvider? = loadExternalTicketProvider()
        val usingAuto = autoProvider != null
        val provider: TicketProvider = autoProvider ?: run {
            val raw = prefs.manualTicketJson.trim()
            if (raw.isEmpty()) {
                probeGateWithoutTicketLocked(updateUiWhenLocked = true)
                return
            }
            runCatching { ManualTicketProvider.from(raw) }.getOrElse { e ->
                SessionStateHolder.update {
                    it.copy(
                        gateUnlocked = false,
                        needsUnlockGuide = true,
                        authStatusText = "인증 키 형식이 올바르지 않아요"
                    )
                }
                return
            }
        }
        SessionStateHolder.update {
            it.copy(authStatusText = if (usingAuto) "안경 인증 확인 중..." else "인증 키 확인 중...")
        }
        val offsetSec = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000
        // Probe gate immediately after 0x72 (before any local-time 0x40 restore) so we can verify
        // whether 0x41 is actually unlocked right after 0x72 [02, 01].
        val planner = AuthHandshakePlanner(language = 0x0D, localOffsetSeconds = offsetSec, restoreLocalTime = false)
        val outcome = planner.execute(bleClient, provider) { System.currentTimeMillis() / 1000L }
        var bindBlockedByOtherApp = false
        var bindTimedOut = false
        if (outcome is AuthOutcome.Passed) {
            // Complete user-bind verification (0x71) required by newer firmware after 0x72 passes.
            // Without 0x71 [03] -> [03, 01] (verified), firmware rejects 0x41/0x44/0x45 with 1-byte 0x03.
            val localBindId = prefs.glassesBindId
            val oldMigrateId = pendingMigrateOldBindId
            if (!oldMigrateId.isNullOrBlank()) {
                pendingMigrateOldBindId = null
                val oldCheck = bleClient.exchange(GlassesCommands.userBindVerify(oldMigrateId), Cmd.USER_BIND)
                val oldCheckEv = oldCheck?.let { GlassesEvents.parse(it) as? GlassesEvent.UserBind }
                Log.i(TAG, "UserBind migrate verify oldId: status=${oldCheckEv?.status} raw=${oldCheck?.payload?.joinToString("") { "%02x".format(it) }}")
                if (oldCheckEv?.status == 0x01) {
                    val clearFrame = bleClient.exchange(GlassesCommands.userBindClear(), Cmd.USER_BIND)
                    Log.i(TAG, "UserBind migrate 0x71 clear: raw=${clearFrame?.payload?.joinToString("") { "%02x".format(it) }}")
                }
            }

            val checkFrame = bleClient.exchange(GlassesCommands.userBindVerify(localBindId), Cmd.USER_BIND)
            val checkEv = checkFrame?.let { GlassesEvents.parse(it) as? GlassesEvent.UserBind }
            Log.i(TAG, "UserBind 0x71 check($localBindId): status=${checkEv?.status} raw=${checkFrame?.payload?.joinToString("") { "%02x".format(it) }}")

            suspend fun runInteractiveBindWrite(): Boolean {
                // Firmware requires a physical button press on the glasses (within ~20s) to confirm `0x71 [02]`.
                SessionStateHolder.update {
                    it.copy(
                        statusLine = "안경 버튼을 한 번 눌러 등록을 확인해 주세요 (20초 이내)",
                        authStatusText = "안경 버튼 1회 확인 기다리는 중..."
                    )
                }
                ensureForeground("안경 버튼을 1회 눌러 등록을 확인해 주세요")
                val writeFrame = bleClient.exchange(
                    GlassesCommands.userBindWrite(localBindId),
                    Cmd.USER_BIND,
                    timeoutMs = 25_000L,
                )
                val writeEv = writeFrame?.let { GlassesEvents.parse(it) as? GlassesEvent.UserBind }
                Log.i(TAG, "UserBind 0x71 write($localBindId): id='${writeEv?.userId}' raw=${writeFrame?.payload?.joinToString("") { "%02x".format(it) }}")
                if (writeEv != null && writeEv.userId == localBindId) {
                    val recheck = bleClient.exchange(GlassesCommands.userBindVerify(localBindId), Cmd.USER_BIND)
                    Log.i(TAG, "UserBind 0x71 recheck: raw=${recheck?.payload?.joinToString("") { "%02x".format(it) }}")
                    SessionStateHolder.update {
                        it.copy(statusLine = "준비 완료 · 안경 버튼을 눌러 말해 보세요")
                    }
                    ensureForeground("안경 연결됨 · 대기 중")
                    return true
                }
                return false
            }

            if (checkEv?.status == 0x00) {
                // Bound to a previous app/account ID — attempt clear (0x71 [04]); firmware rejects with 0400 unless previously verified.
                val clearFrame = bleClient.exchange(GlassesCommands.userBindClear(), Cmd.USER_BIND)
                val clearEv = clearFrame?.let { GlassesEvents.parse(it) as? GlassesEvent.UserBind }
                Log.i(TAG, "UserBind 0x71 clear: status=${clearEv?.status} raw=${clearFrame?.payload?.joinToString("") { "%02x".format(it) }}")
                if (clearEv?.status == 0x01) {
                    if (!runInteractiveBindWrite()) bindTimedOut = true
                } else {
                    bindBlockedByOtherApp = true
                }
            } else if (checkEv?.status == 0x02) {
                // Device is unbound — write our local binding ID (awaits 1x glasses button confirmation).
                if (!runInteractiveBindWrite()) bindTimedOut = true
            }

            // Re-query wake-word state now that auth + bind are complete.
            bleClient.sendFrame(GlassesCommands.wakeWordQuery())

            val probePre = bleClient.exchange(GlassesCommands.cameraConfigQuery(), Cmd.CAMERA)
            val probeHex = probePre?.payload?.joinToString("") { "%02x".format(it) }
            Log.i(TAG, "Gate probe (pre-restore 0x41 [01,02]): $probeHex")
            val isGateLocked03 = probePre != null && probePre.payload.size == 1 && (probePre.payload[0].toInt() and 0xFF) == 0x03
            if (isGateLocked03) {
                Log.w(TAG, "Gate STILL locked (0x03) immediately after 0x72+0x71! encrypted=$bleLinkEncrypted bondState=${bleClient.currentBondState()} bindBlocked=$bindBlockedByOtherApp bindTimedOut=$bindTimedOut")
                if (bleLinkEncrypted == false &&
                    bleClient.currentBondState() == BluetoothDevice.BOND_BONDED &&
                    !bleBondRepairAttempted &&
                    activeMac.isNotBlank()
                ) {
                    bleBondRepairAttempted = true
                    val targetMac = activeMac
                    scope.launch { repairBleBondForEncryption(targetMac) }
                    return
                }
            } else if (probePre != null && probePre.payload.size > 1) {
                // Gate is genuinely unlocked! Restore local clock (e.g. KST) and re-probe.
                val nowSec = System.currentTimeMillis() / 1000L
                if (offsetSec != 8 * 3600) {
                    bleClient.exchange(GlassesCommands.timeSyncAt(nowSec, offsetSec, 0x0D), Cmd.TIME_SYNC)
                    val probePost = bleClient.exchange(GlassesCommands.cameraConfigQuery(), Cmd.CAMERA)
                    Log.i(TAG, "Gate probe (post-KST-restore 0x41 [01,02]): ${probePost?.payload?.joinToString("") { "%02x".format(it) }}")
                }
                // Persist max snapshot clarity tier (5 = Detailed) on the glasses so both physical
                // AI button 2x and app snapshot requests capture readable high-resolution images.
                val qReply = bleClient.exchange(
                    GlassesCommands.setSnapshotQuality(),
                    Cmd.CAMERA,
                )
                Log.i(TAG, "Set max snapshot quality 0x41 [02,0B,05,05]: ${qReply?.payload?.joinToString("") { "%02x".format(it) }}")
            }
        }
        val text = when {
            bindBlockedByOtherApp -> "다른 앱에 묶여 있어요 — 안경 초기화나 이전 앱 연결 해제가 필요해요"
            bindTimedOut -> "안경 버튼 확인 시간이 지났어요 — 다시 시도해 주세요"
            outcome == AuthOutcome.Passed -> "연결 준비 완료"
            outcome == AuthOutcome.Rejected -> "인증이 거부됐어요 — 인증 키를 확인해 주세요"
            outcome == AuthOutcome.NoTicket -> if (usingAuto) "인터넷 연결을 확인한 뒤 다시 시도해 주세요" else "안경 잠금 해제 필요"
            outcome is AuthOutcome.Expired -> "인증 키가 만료됐어요 — 새 키가 필요해요"
            outcome is AuthOutcome.Timeout -> "안경 응답이 늦어지고 있어요 — 다시 시도해 주세요"
            outcome is AuthOutcome.ProtocolError -> "안경과 통신 중 오류가 났어요"
            else -> "확인 중"
        }
        gatePassed = outcome is AuthOutcome.Passed && !bindBlockedByOtherApp && !bindTimedOut
        lastAuthFailed = bindBlockedByOtherApp || bindTimedOut ||
            outcome is AuthOutcome.Rejected ||
            outcome is AuthOutcome.Expired ||
            outcome is AuthOutcome.ProtocolError
        Log.i(TAG, "Auth outcome: $outcome (auto=$usingAuto)")
        SessionStateHolder.update {
            it.copy(
                gateUnlocked = gatePassed,
                needsUnlockGuide = !gatePassed && !usingAuto,
                authStatusText = text,
                statusLine = if (gatePassed && sessionState == SessionState.Idle) {
                    getString(R.string.svc_ready)
                } else {
                    it.statusLine
                }
            )
        }
        if (gatePassed && sessionState == SessionState.Idle) {
            ensureForeground("안경 연결됨 · 대기 중")
        }
        if (gatePassed) {
            synchronized(classicLock) { classicEnableSentAt.clear() }
            requestClassicAudioCheck("auth passed", CLASSIC_AUTH_CHECK_MS)
        }
    }

    /**
     * Watches the glasses' A2DP output appear and disappear. It works without the auto-wake receiver
     * and is what notices the Classic link going away while the GATT link stays up.
     */
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (addedDevices.any(::isGlassesA2dp) && bleClient.connectionState.value == BleConnectionState.READY && gatePassed) {
                publishAudioLink(linked = true)
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (removedDevices.any(::isGlassesA2dp)) {
                requestClassicAudioCheck("A2DP output removed", CLASSIC_DROP_CHECK_MS)
            }
        }
    }

    private fun isGlassesA2dp(dev: AudioDeviceInfo): Boolean {
        val mac = activeMac.ifBlank { prefs.savedDeviceMac }
        return mac.length >= 5 && dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP &&
            dev.address.takeLast(5).equals(mac.takeLast(5), ignoreCase = true)
    }

    /** True when Android currently lists these glasses as an A2DP output. */
    private fun isGlassesAudioOutputPresent(): Boolean {
        val am = getSystemService(AudioManager::class.java) ?: return false
        return runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any(::isGlassesA2dp) }.getOrDefault(false)
    }

    private fun publishAudioLink(linked: Boolean, gaveUp: Boolean = false) {
        SessionStateHolder.update {
            it.copy(
                audioLinkConnected = linked,
                statusLine = when {
                    sessionState != SessionState.Idle || !gatePassed -> it.statusLine
                    linked -> getString(R.string.svc_ready)
                    gaveUp -> "안경 소리가 끊겼어요 — 폰 블루투스에서 다시 연결해 주세요"
                    else -> "안경 소리를 다시 연결하고 있어요..."
                }
            )
        }
    }

    /**
     * Asks the glasses for their Classic Bluetooth state (`0x49 [01, 00]`). The glasses can drop the
     * A2DP/HFP link on their own while BLE stays up (seen about a minute after power-on), which
     * leaves the app "connected" with no speakers; [handleClassicBtState] turns the switch back on.
     */
    private fun requestClassicAudioCheck(reason: String, delayMs: Long) {
        synchronized(classicLock) {
            classicCheckJob?.cancel()
            classicCheckJob = scope.launch {
                delay(delayMs)
                if (bleClient.connectionState.value != BleConnectionState.READY || !gatePassed) return@launch
                Log.i(TAG, "Checking glasses Classic audio link ($reason)")
                bleClient.sendFrame(GlassesCommands.classicBtQuery())
            }
        }
    }

    private fun handleClassicBtState(event: GlassesEvent.ClassicBtState) {
        if (event.op == 0x02) {
            // Switch-on acknowledged: Android reconnects the audio profiles within a few seconds.
            requestClassicAudioCheck("after switch-on", CLASSIC_RECHECK_MS)
            return
        }
        if (event.op != 0x01 || !gatePassed) return
        val androidLinked = isGlassesAudioOutputPresent()
        val glassesLinked = event.switchOn == true && event.connected == true
        Log.i(TAG, "Glasses Classic BT: switchOn=${event.switchOn} connected=${event.connected} androidA2dp=$androidLinked")
        if (androidLinked && glassesLinked) {
            publishAudioLink(linked = true)
            return
        }
        // 0 = just asked, wait; 1 = budget spent; 2 = send the switch-on now.
        val decision = synchronized(classicLock) {
            val now = SystemClock.elapsedRealtime()
            while (classicEnableSentAt.isNotEmpty() && now - classicEnableSentAt.first() > CLASSIC_ENABLE_WINDOW_MS) {
                classicEnableSentAt.removeFirst()
            }
            val last = classicEnableSentAt.lastOrNull()
            when {
                last != null && now - last < CLASSIC_ENABLE_MIN_GAP_MS -> 0
                classicEnableSentAt.size >= CLASSIC_ENABLE_MAX -> 1
                else -> {
                    classicEnableSentAt.addLast(now)
                    2
                }
            }
        }
        when (decision) {
            0 -> {
                publishAudioLink(androidLinked)
                if (!androidLinked) requestClassicAudioCheck("waiting for reconnect", CLASSIC_ENABLE_MIN_GAP_MS)
            }
            1 -> {
                Log.w(TAG, "Classic audio link not restored after $CLASSIC_ENABLE_MAX switch-on attempts; leaving it")
                publishAudioLink(androidLinked, gaveUp = true)
            }
            else -> {
                publishAudioLink(androidLinked)
                Log.i(TAG, "Turning the glasses' Classic Bluetooth switch on (0x49 [02,01])")
                scope.launch { bleClient.sendFrame(GlassesCommands.classicBtEnable()) }
            }
        }
    }

    private fun loadExternalTicketProvider(): TicketProvider? {
        if (activeMac.isBlank()) return null
        return runCatching {
            val loader = ServiceLoader.load(TicketProviderFactory::class.java)
            loader.firstNotNullOfOrNull { factory ->
                factory.create(
                    deviceMac = activeMac,
                    cachedTicketJson = prefs.autoTicketCacheJson.ifBlank { null },
                    onSaveCache = { json -> prefs.autoTicketCacheJson = json }
                )
            }
        }.onFailure {
            Log.w(TAG, "Failed to load external TicketProviderFactory: ${it.message}")
        }.getOrNull()
    }

    private fun observeBleEvents() {
        scope.launch {
            bleClient.events.collect { event ->
                lastBleActivityMs = System.currentTimeMillis()
                when (event) {
                    is GlassesEvent.Battery -> SessionStateHolder.update {
                        it.copy(batteryPercent = event.levelPercent, isCharging = event.charging)
                    }

                    is GlassesEvent.BatteryChanged -> SessionStateHolder.update {
                        it.copy(batteryPercent = event.levelPercent, isCharging = event.charging)
                    }

                    is GlassesEvent.FirmwareVersion -> {
                        Log.i(TAG, "Glasses firmware: ${event.version}")
                    }

                    is GlassesEvent.WakeWordState -> {
                        prefs.wakeWordEnabled = event.enabled
                        SessionStateHolder.update { it.copy(wakeWordEnabled = event.enabled) }
                    }

                    is GlassesEvent.MediaCount -> {
                        val label = "가져오지 않은 미디어 ${event.total}개"
                        SessionStateHolder.update { it.copy(glassesMediaCountLabel = label) }
                    }

                    is GlassesEvent.ClassicBtState -> handleClassicBtState(event)

                    is GlassesEvent.CameraResponse -> {
                        val sub = event.actionSubCmd
                        val status = event.actionStatus
                        val busy = event.busyType
                        Log.i(TAG, "BLE 0x41 reply: sub=0x${sub?.toString(16)} status=$status busy=$busy raw=${event.payload.joinToString("") { "%02x".format(it) }}")
                        when (sub) {
                            0x07 -> {
                                micBlockedByMode = event.isActionRejected && busy in MIC_BLOCKING_MODES
                                if (event.isActionRejected) {
                                    if (sessionState == SessionState.LiveVision && busy == 0x14) {
                                        // Firmware holds the bus in RTSP mode (busy=20). The RTSP audio track
                                        // normally covers voice; the local mic is only for streams without one.
                                        if (rtspMicActive) {
                                            Log.i(TAG, "Glasses BLE mic busy in RTSP (busy=20) — RTSP audio track already serves as mic")
                                        } else {
                                            Log.i(TAG, "Glasses mic busy in RTSP (busy=20) and no RTSP audio — starting fallback AudioRecord mic")
                                            startFallbackLocalMicForRtsp()
                                        }
                                    } else {
                                        pendingContinuousUpgrade = true
                                        micResumeSentAtMs = 0L
                                        Log.w(TAG, "Continuous AI voice (0x07) rejected (status=$status busy=$busy); will retry on DeviceVoiceEnded")
                                        if ((busy == 0x14 || busy == 0x06) && rtspExitMicRetries < 3) {
                                            // Transient: the glasses are still leaving RTSP mode (under 2.2 s
                                            // after `0x15`) or finishing a capture (about 2.4 s). Ask again
                                            // shortly instead of waiting for the watchdog.
                                            rtspExitMicRetries++
                                            scope.launch {
                                                delay(900L)
                                                if (!continuousMicActive && !pausedMicForCamera) {
                                                    resumeContinuousMicAfterCamera(duringLiveVision = bleVisionLoopJob?.isActive == true)
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    localMic.stop()
                                    pcmPlayer.setCommunicationMode(false)
                                    continuousMicActive = true
                                    rtspExitMicRetries = 0
                                    pendingContinuousUpgrade = false
                                }
                            }
                            0x1A -> {
                                if (event.isActionRejected && (pendingSnapshot != null || pendingToolSnapshot != null || continuousBleSnapPending)) {
                                    Log.w(TAG, "In-chat snapshot (0x1A) rejected (busy=$busy) — pausing mic and retrying standard snapshot (0x06)")
                                    scope.launch {
                                        pauseContinuousMicForCamera()
                                        bleClient.sendFrame(retrySnapshotFrame())
                                    }
                                }
                            }
                            0x06 -> {
                                if (event.isActionRejected && busy == 0x07 && !retriedSnapAfterBusy7 &&
                                    (pendingSnapshot != null || pendingToolSnapshot != null || continuousBleSnapPending)
                                ) {
                                    retriedSnapAfterBusy7 = true
                                    Log.w(TAG, "Standard snapshot (0x06) hit busy=7 — pausing mic (0x0B) and retrying once")
                                    scope.launch {
                                        pauseContinuousMicForCamera(forceStop = true)
                                        bleClient.sendFrame(retrySnapshotFrame())
                                    }
                                } else if (event.isActionRejected) {
                                    // No photo is coming: end the tool call now instead of at its timeout.
                                    Log.w(TAG, "Snapshot (0x06) rejected (busy=$busy)")
                                    pendingToolSnapshot?.let { waiter ->
                                        pendingToolSnapshot = null
                                        waiter.complete(ByteArray(0))
                                    }
                                }
                            }
                            0x14 -> {
                                if (event.isActionRejected && sessionState == SessionState.LiveVision) {
                                    if (busy == 0x07 && !retriedRtspAfterBusy7) {
                                        retriedRtspAfterBusy7 = true
                                        Log.w(TAG, "RTSP (0x14) hit busy=7 — pausing mic (0x0B) and retrying P2P once")
                                        scope.launch {
                                            pauseContinuousMicForCamera(forceStop = true)
                                            if (sessionState == SessionState.LiveVision) {
                                                bleClient.sendFrame(GlassesCommands.startRtspP2p())
                                            }
                                        }
                                    } else {
                                        rtspBootAcked = true
                                        rtspBootWatchdogJob?.cancel()
                                        rtspP2pJob?.cancel()
                                        startBleContinuousVisionFallback("RTSP 거절됨(code=${busy ?: status}) — BLE 연속 스냅샷(960×720)으로 전환")
                                    }
                                } else if (!event.isActionRejected && sessionState == SessionState.LiveVision) {
                                    rtspBootAcked = true
                                    startRtspHeartbeatLoop()
                                }
                            }
                        }
                    }

                    is GlassesEvent.VoiceInvoke -> {
                        if (event.startListening) {
                            val sinceContinuous = System.currentTimeMillis() - lastContinuousStartSentMs
                            if (sessionState != SessionState.Idle && sinceContinuous in 0..3_500L) {
                                // Echo from our own `0x41 [02,01,07,01]`: mic is now open in continuous mode.
                                Log.i(TAG, "Continuous AI mic confirmed by glasses (0x73 [03,01] after ${sinceContinuous}ms)")
                                continuousMicActive = true
                                pendingContinuousUpgrade = false
                                bleClient.sendFrame(GlassesCommands.voiceState(VoiceState.LISTENING))
                            } else if (sessionState == SessionState.Idle && sinceContinuous in 0..3_500L) {
                                // Late echo of a `0x07` sent just before the session ended: close the
                                // microphone again instead of treating it as a button press.
                                Log.i(TAG, "Ignoring late mic confirmation after session end (${sinceContinuous}ms)")
                                bleClient.sendFrame(GlassesCommands.stopAiVoice())
                            } else {
                                dispatchTrigger(TriggerInput.AiButtonSingle)
                            }
                        }
                    }

                    GlassesEvent.DeviceVoiceEnded -> {
                        continuousMicActive = false
                        if (sessionState != SessionState.Idle && !pausedMicForCamera && sessionState != SessionState.LiveVision) {
                            Log.i(TAG, "DeviceVoiceEnded (0x73 [0A]) during $sessionState — upgrading to continuous AI voice")
                            scope.launch {
                                delay(150L)
                                if (sessionState != SessionState.Idle && !pausedMicForCamera && sessionState != SessionState.LiveVision) {
                                    dispatchTrigger(TriggerInput.DeviceVoiceEnded)
                                }
                            }
                        } else if (pausedMicForCamera) {
                            Log.i(TAG, "DeviceVoiceEnded (0x73 [0A]) ignored while camera/RTSP owns glasses bus")
                        }
                    }

                    is GlassesEvent.AiInterrupted -> {
                        dispatchTrigger(TriggerInput.DeviceInterrupted)
                    }

                    is GlassesEvent.AudioFrame -> {
                        debugOpusFrames++
                        // Receiving an Opus stream proves the firmware gate is open.
                        if (!gatePassed) {
                            gatePassed = true
                            lastAuthFailed = false
                        }
                        lastAudioFrameMs = System.currentTimeMillis()
                        if (sessionState != SessionState.Idle) {
                            resetSilenceTimer()
                            val pcm = opusDecoder.decodeFrame(event.opus)
                            micRecorder?.onFrame(event.opus.size, pcm)
                            if (pcm != null && pcm.isNotEmpty()) {
                                // Open-ear speakers sit 2cm from the glasses mic with no hardware AEC on BLE 0x59.
                                // Gate outbound PCM with silence while Gemini is speaking + A2DP tail so Gemini
                                // never hears its own voice and self-interrupts.
                                val nowMs = System.currentTimeMillis()
                                val suppressEcho = prefs.echoSuppressionEnabled &&
                                    (modelSpeakingActive || pcmPlayer.isAudible(tailMs = 750L) || nowMs < echoMuteUntilMs)
                                val outbound = if (suppressEcho) ByteArray(pcm.size) else pcm
                                liveProvider.sendAudioPcm16k(outbound)
                                // Two loud 20 ms frames in a row count as the wearer talking; the BLE
                                // vision loop keeps the camera (and its mic pause) away from that.
                                if (!suppressEcho && pcmPeak16(pcm) >= USER_VOICE_PEAK) {
                                    if (++loudMicFrames >= 2) lastUserVoiceMs = nowMs
                                } else {
                                    loudMicFrames = 0
                                }
                            }
                        }
                    }

                    is GlassesEvent.SnapshotReady -> {
                        handleSnapshotReady(event)
                    }

                    is GlassesEvent.ThumbnailChunk -> {
                        handleThumbnailChunk(event)
                    }

                    is GlassesEvent.SoftApStarted -> {
                        rtspBootAcked = true
                        rtspBootWatchdogJob?.cancel()
                        startRtspHeartbeatLoop()
                        if (rtspP2pJob?.isActive == true || p2pConnected) {
                            // P2P mode (0x41 [02,01,14,01]) returns the same 47B Wi-Fi credentials frame;
                            // do NOT open a SoftAP WifiNetworkSpecifier dialog—WifiP2pManager connects silently.
                            Log.i(TAG, "Glasses Wi-Fi P2P ready (name=${event.credentials.ssid}) — WifiP2pManager connecting without popup")
                            SessionStateHolder.update {
                                it.copy(statusLine = "실시간 화면을 연결하고 있어요...")
                            }
                        } else {
                            SessionStateHolder.update {
                                it.copy(statusLine = "안경 카메라에 연결하고 있어요...")
                            }
                            scope.launch {
                                val net = rtspBinder.connectSoftAp(event.credentials, timeoutMs = 15_000L)
                                if (sessionState != SessionState.LiveVision) return@launch
                                if (net != null) {
                                    SessionStateHolder.update {
                                        it.copy(statusLine = "카메라 연결됨 · 화면을 불러오고 있어요...")
                                    }
                                    val url = lastRtspUrl ?: waitForRtspIpOrDefault()
                                    if (sessionState == SessionState.LiveVision) {
                                        startRtspStreamIfIdle(url, useSoftApNetwork = true)
                                    }
                                } else {
                                    startBleContinuousVisionFallback("연속 사진 모드로 전환했어요")
                                }
                            }
                        }
                    }

                    is GlassesEvent.InitialState -> {
                        val prev = bleLinkEncrypted
                        bleLinkEncrypted = event.isBleEncrypted
                        Log.i(TAG, "BLE link state 0x73 [26, %02x] (encrypted=${event.isBleEncrypted}, prev=$prev)".format(event.flag))
                        if (event.isBleEncrypted) {
                            bleEncryptWaiter?.complete(true)
                            SessionStateHolder.update {
                                it.copy(statusLine = if (gatePassed) "준비 완료 · 안경 버튼을 눌러 말해 보세요" else "안경 보안 연결 완료")
                            }
                            if (prev == false && authAttempted) {
                                scope.launch {
                                    delay(150)
                                    bleClient.sendFrame(GlassesCommands.wakeWordQuery())
                                    runAuthHandshake()
                                }
                            }
                        }
                    }

                    is GlassesEvent.LinkSecurity -> {
                        Log.i(TAG, "BLE 0x69 event: op=0x%02x status=0x%02x raw=%s".format(
                            event.op,
                            event.status,
                            event.raw.joinToString("") { "%02x".format(it) },
                        ))
                    }

                    is GlassesEvent.WifiIp -> {
                        Log.i(TAG, "Glasses Wi-Fi IP ready: ${event.rtspUrl} (p2pConnected=$p2pConnected streaming=$rtspStreamingActive)")
                        lastRtspUrl = event.rtspUrl
                        if (sessionState == SessionState.LiveVision && (p2pConnected || rtspBinder.localNetwork != null)) {
                            startRtspStreamIfIdle(event.rtspUrl, useSoftApNetwork = !p2pConnected)
                        } else {
                            SessionStateHolder.update { it.copy(statusLine = "안경 카메라 준비 완료") }
                        }
                    }

                    is GlassesEvent.Malformed -> {
                        Log.w(TAG, "BLE RX Malformed cmd=0x%02x (%dB): %s".format(event.cmd, event.payload.size, event.reason))
                    }

                    else -> Unit
                }
            }
        }
    }

    /**
     * Experimental (off unless [SecurePreferences.bleBoostForSnapshot]): shortens the BLE connection
     * interval for thumbnail transfers (35 ms -> 15 ms, a 57 KB image in 2.6 s instead of 4.3 s).
     * Measured twice on firmware 1.00.06: when that update took effect in the middle of a transfer
     * with the microphone stream running, the glasses stopped answering at that instant — once until
     * the interval was put back 8 s later, once until the link supervision timeout dropped BLE and
     * Classic together. If used at all it is requested before the capture, while the link is quiet,
     * and held until the session ends.
     */
    private fun boostBleLinkForSnapshot() {
        if (!prefs.bleBoostForSnapshot) return
        bleClient.setHighThroughput(true)
        throughputResetJob?.cancel()
        throughputResetJob = scope.launch {
            delay(12_000L)
            relaxBleLinkIfIdle()
        }
    }

    private fun relaxBleLinkIfIdle() {
        if (sessionState == SessionState.Idle) bleClient.setHighThroughput(false)
    }

    /**
     * `0x73 [02]` with zero chunks: the shutter ran but there is no image. Retry the capture once;
     * after a second failure give up at once instead of letting the caller run into its timeout.
     */
    private fun handleSnapshotCaptureFailed(event: GlassesEvent.SnapshotReady) {
        val now = System.currentTimeMillis()
        // The firmware repeats the notice for a while. Repeats of the first failure must not count
        // as the failure of the retry: a capture takes 2 s, so a notice that arrives while the retry
        // is still scheduled, or within 1.2 s of sending it, still belongs to the first one.
        if (snapshotCaptureRetried &&
            (snapshotRetrySentAtMs == Long.MAX_VALUE || now - snapshotRetrySentAtMs < 1_200L)
        ) {
            return
        }
        if (!snapshotCaptureRetried && now - snapshotFailedAtMs < 1_500L) return
        snapshotFailedAtMs = now
        snapshotTransferUntilMs = 0L
        snapshotAssembler.reset()
        val loopOnly = continuousBleSnapPending && pendingSnapshot == null && pendingToolSnapshot == null
        val wanted = pendingSnapshot != null || pendingToolSnapshot != null || continuousBleSnapPending
        Log.w(
            TAG,
            "Glasses reported a failed capture (0x73 02${event.metadata.joinToString("") { "%02x".format(it) }}); wanted=$wanted retried=$snapshotCaptureRetried"
        )
        if (!wanted) return
        if (loopOnly) {
            // The vision loop simply takes its next frame; give the camera a moment to unlock first.
            // A tool call waiting on this frame fails now rather than making the loop hammer the camera.
            visionFrameRequest?.cancel()
            visionFrameRequest = null
            val waiter = bleVisionSnapWaiter
            scope.launch {
                delay(SNAPSHOT_RETRY_DELAY_MS)
                waiter?.complete(Unit)
            }
            return
        }
        if (!snapshotCaptureRetried) {
            snapshotCaptureRetried = true
            snapshotRetrySentAtMs = Long.MAX_VALUE
            scope.launch {
                delay(SNAPSHOT_RETRY_DELAY_MS)
                // A tool snapshot only exists inside a session; a button snapshot may also run idle.
                val stillWanted = pendingSnapshot != null ||
                    (pendingToolSnapshot != null && sessionState != SessionState.Idle)
                if (bleClient.connectionState.value == BleConnectionState.READY && stillWanted) {
                    Log.i(TAG, "Retrying the failed capture once")
                    snapshotRetrySentAtMs = System.currentTimeMillis()
                    if (pendingSnapshot != null) scheduleSnapshotResumeWatchdog()
                    bleClient.sendFrame(retrySnapshotFrame())
                } else {
                    snapshotRetrySentAtMs = 0L
                }
            }
            return
        }
        pendingToolSnapshot?.let { waiter ->
            // The tool call reopens the microphone itself when it returns.
            pendingToolSnapshot = null
            waiter.complete(ByteArray(0))
        }
        if (pendingSnapshot != null) {
            pendingSnapshot = null
            SessionStateHolder.update { it.copy(statusLine = "안경 카메라가 촬영에 실패했습니다") }
            scope.launch {
                delay(SNAPSHOT_RETRY_DELAY_MS)
                if (sessionState == SessionState.Idle) {
                    pausedMicForCamera = false
                } else if (!rtspStreamingActive) {
                    resumeContinuousMicAfterCamera(duringLiveVision = bleVisionLoopJob?.isActive == true)
                }
            }
        }
    }

    private suspend fun handleSnapshotReady(event: GlassesEvent.SnapshotReady) {
        if (event.captureFailed) {
            handleSnapshotCaptureFailed(event)
            return
        }
        val fastMode = event.fastMode
        snapshotAssembler.reset()
        snapshotFastMode = fastMode
        Log.i(
            TAG,
            "SnapshotReady: fastMode=$fastMode chunkCount=${event.chunkCount} " +
                "pendingTool=${pendingToolSnapshot != null} pendingSnap=${pendingSnapshot != null} loop=$continuousBleSnapPending"
        )
        // The glasses captured an image, which proves the firmware gate is open.
        if (!gatePassed) {
            gatePassed = true
            lastAuthFailed = false
        }

        val unsolicited = pendingSnapshot == null && pendingToolSnapshot == null && !continuousBleSnapPending
        if (unsolicited && System.currentTimeMillis() < orphanSnapshotUntilMs) {
            // A loop frame whose wait was abandoned (vision stopped or timed out mid-capture).
            orphanSnapshotUntilMs = 0L
            relaxBleLinkIfIdle()
            Log.i(TAG, "Dropping capture-done of an abandoned vision frame")
            if (!continuousMicActive && !rtspStreamingActive) {
                resumeContinuousMicAfterCamera(duringLiveVision = bleVisionLoopJob?.isActive == true)
            }
            return
        }
        // Chunks are only requested, and only answered, inside this window.
        snapshotTransferUntilMs = System.currentTimeMillis() + SNAPSHOT_TRANSFER_WINDOW_MS

        // Physical AI button 2x triggers 0x73 [02] directly without prior app command
        if (unsolicited) {
            dispatchTrigger(TriggerInput.AiButtonDouble, alreadyCaptured = true)
        }

        if (fastMode) {
            bleClient.sendFrame(GlassesCommands.thumbnailStreamRequest())
        } else {
            requestSnapshotChunk(0)
        }

        // The camera lock ends with the capture itself (measured: `0x07` is refused with busy=6 while
        // the shutter is pending, accepted right after `0x73 [02]`). The thumbnail transfer does not
        // need the microphone off, so reopen it now instead of after the whole transfer.
        snapshotReadyAtMs = System.currentTimeMillis()
        snapshotMicFramesAtReady = debugOpusFrames
        // Keep BLE bandwidth 100% dedicated to chunk transfer during one-off snapshots (both voice
        // `capture_snapshot` tool calls and button/UI snapshots): reopening the 50fps Opus mic
        // (`0x07`) mid-transfer congests the 182B/notif BLE link and causes repeated 600ms chunk
        // stalls / timeouts. The tool call's `finally` block (or `handleThumbnailChunk` for button
        // snapshots) reopens the mic immediately once the JPEG finishes arriving.
        val rtspStarting = sessionState == SessionState.LiveVision && bleVisionLoopJob?.isActive != true
        val dedicatedTransferInFlight = pendingToolSnapshot != null || pendingSnapshot != null
        if (pausedMicForCamera && !dedicatedTransferInFlight && sessionState != SessionState.Idle && !rtspStreamingActive && !rtspStarting) {
            resumeContinuousMicAfterCamera(duringLiveVision = true)
        }
        // Give the transfer its own full watchdog period (the resume above cancels the running one,
        // and without the connection boost capture + transfer no longer fits into a single period).
        if (pendingSnapshot != null) scheduleSnapshotResumeWatchdog()
    }

    private fun retrySnapshotFrame() =
        if (continuousBleSnapPending) GlassesCommands.captureSnapshot(VISION_LOOP_QUALITY) else GlassesCommands.captureSnapshot()

    /**
     * Sequential transfer: every chunk is asked for by index, so one lost request or answer would
     * stall the whole photo until the caller times out. Ask again when nothing arrives in time.
     */
    private suspend fun requestSnapshotChunk(index: Int) {
        val seq = ++snapshotChunkSeq
        bleClient.sendFrame(GlassesCommands.thumbnailChunkRequest(index))
        scope.launch {
            repeat(SNAPSHOT_CHUNK_RETRIES) { attempt ->
                delay(SNAPSHOT_CHUNK_STALL_MS)
                if (snapshotChunkSeq != seq || System.currentTimeMillis() > snapshotTransferUntilMs) return@launch
                if (bleClient.connectionState.value != BleConnectionState.READY) return@launch
                Log.w(TAG, "Snapshot chunk $index did not arrive in ${SNAPSHOT_CHUNK_STALL_MS}ms — asking again (${attempt + 1}/$SNAPSHOT_CHUNK_RETRIES)")
                bleClient.sendFrame(GlassesCommands.thumbnailChunkRequest(index))
            }
        }
    }

    private suspend fun handleThumbnailChunk(chunk: GlassesEvent.ThumbnailChunk) {
        // A chunk with no transfer in flight, or an empty one (total 0), is a stray. Answering it
        // with "next chunk, please" starts a request ping-pong that never ends and walks the index
        // far past the image, so it is dropped without a reply.
        val now = System.currentTimeMillis()
        if (chunk.total == 0 || now > snapshotTransferUntilMs) {
            Log.w(TAG, "Dropping stray thumbnail chunk idx=${chunk.index}/${chunk.total} len=${chunk.data.size} expired=${now > snapshotTransferUntilMs}")
            return
        }
        val sameImage = snapshotAssembler.expectedChunks == chunk.total
        val before = snapshotAssembler.receivedChunks
        val assembled = snapshotAssembler.offer(chunk)
        if (assembled == null) {
            val received = snapshotAssembler.receivedChunks
            if (received == 1 || received % 15 == 0) {
                Log.d(TAG, "Snapshot progress: $received/${chunk.total} (idx=${chunk.index}, len=${chunk.data.size}, ${now - snapshotReadyAtMs}ms)")
            }
            if (!snapshotFastMode) {
                // A second answer to a chunk that was asked for twice: the first one already moved
                // the transfer on, so asking again here would double every request from now on.
                if (sameImage && snapshotAssembler.receivedChunks == before) return
                // Only ever ask for an index the glasses announced.
                val nextIdx = snapshotAssembler.missingIndices().firstOrNull() ?: return
                // Progress keeps the window open; a stalled transfer still ends 4 s after its last chunk.
                snapshotTransferUntilMs = System.currentTimeMillis() + SNAPSHOT_CHUNK_GAP_MS
                requestSnapshotChunk(nextIdx)
            }
            return
        }
        snapshotChunkSeq++

        snapshotTransferUntilMs = 0L
        relaxBleLinkIfIdle()
        val kb = (assembled.size / 1024).coerceAtLeast(1)

        // Continuous BLE vision loop frames go straight to Live without spamming disk/cues.
        if (continuousBleSnapPending && pendingSnapshot == null && pendingToolSnapshot == null) {
            continuousBleSnapPending = false
            bleVisionSnapWaiter?.complete(Unit)
            bleVisionSnapWaiter = null
            // A frame a tool call asked for goes back inside that call's response (so the model has
            // it before it answers); every other loop frame feeds the realtime video channel.
            val requested = visionFrameRequest
            visionFrameRequest = null
            if (liveProvider.isConnected) {
                if (requested == null || !snapshotInToolResponse()) liveProvider.sendImageJpeg(assembled)
                if (firstLiveVisionFramePending) {
                    firstLiveVisionFramePending = false
                    liveProvider.sendTextPrompt("방금 안경 카메라 첫 시야 프레임이 들어왔습니다. 지금 눈앞에 보이는 장면을 자연스럽게 설명해 주세요.")
                }
            }
            SessionStateHolder.update { it.copy(lastSnapshotInfo = "${kb} KB · BLE 연속 시야") }
            requested?.complete(assembled)
            return
        }

        val snapFile = saveSnapshotJpeg(assembled)
        Log.i(
            TAG,
            "BLE snapshot complete: ${assembled.size}B/${chunk.total} chunks -> ${snapFile.name} (transfer ${System.currentTimeMillis() - snapshotReadyAtMs}ms, " +
                "mic frames during transfer=${debugOpusFrames - snapshotMicFramesAtReady})"
        )
        cuePlayer.play(SoundCue.SNAPSHOT_CAPTURED)
        refreshLocalStoresInUi()

        val toolWaiter = pendingToolSnapshot
        if (toolWaiter != null) {
            pendingToolSnapshot = null
            turnSnapshotPath = snapFile.absolutePath
            lastSessionSnapshotPath = snapFile.absolutePath
            toolWaiter.complete(assembled)
            return
        }

        val req = pendingSnapshot
        pendingSnapshot = null

        if (req?.saveAsNote == true) {
            val sid = currentSessionId.ifBlank { "sess_${System.currentTimeMillis()}" }
            timelineDb.insert(
                TimelineEntry(
                    sessionId = sid,
                    timestampMs = System.currentTimeMillis(),
                    mode = "note",
                    userText = "스냅샷 메모",
                    assistantText = "안경으로 촬영한 이미지 (${kb} KB)",
                    snapshotPath = snapFile.absolutePath,
                    toolBadges = listOf("스냅샷 메모")
                )
            )
            refreshLocalStoresInUi()
            SessionStateHolder.update { it.copy(statusLine = "스냅샷을 기록 탭에 저장했습니다") }
            resumeContinuousMicAfterCamera()
            return
        }

        turnSnapshotPath = snapFile.absolutePath
        lastSessionSnapshotPath = snapFile.absolutePath
        // If this was `CAPTURE_SNAPSHOT_AND_ASK` (autoPrompt == null), cache the JPEG so if Gemini
        // calls `capture_snapshot` when the user speaks right after, we hand over this photo instead
        // of triggering a redundant shutter + 5s wait.
        if (req?.autoPrompt == null) {
            recentButtonSnapshotBytes = assembled
            recentButtonSnapshotAtMs = System.currentTimeMillis()
        } else {
            recentButtonSnapshotBytes = null
            recentButtonSnapshotAtMs = 0L
        }
        SessionStateHolder.update { it.copy(statusLine = "스냅샷 촬영 완료 (${kb} KB) · 질문하세요") }
        // Waiting for the Live socket here would stall the BLE event collector, delaying the
        // microphone confirmation (`0x73 [03,01]`) past its window, so finish on a separate coroutine.
        val connectJob = liveConnectJob
        scope.launch {
            connectJob?.join()
            if (liveProvider.isConnected) {
                liveProvider.sendImageJpeg(assembled)
                req?.autoPrompt?.let { prompt ->
                    liveProvider.sendTextPrompt(prompt)
                }
            }
            resumeContinuousMicAfterCamera(duringLiveVision = bleVisionLoopJob?.isActive == true)
        }
    }

    private fun observeLiveEvents() {
        scope.launch {
            liveProvider.events.collect { ev ->
                when (ev) {
                    RealtimeEvent.SetupComplete -> {
                        liveReconnectAttempts = 0
                        val label = when (sessionState) {
                            SessionState.Translating -> "동시통역 중 · 상대방 음성을 듣고 있습니다"
                            SessionState.LiveVision -> "연속 시야 · 말씀하세요"
                            else -> "듣는 중 · 말씀하세요"
                        }
                        SessionStateHolder.update { it.copy(statusLine = label) }
                        ensureForeground(label)
                    }

                    is RealtimeEvent.ModelAudio -> {
                        modelSpeakingActive = true
                        echoMuteUntilMs = maxOf(echoMuteUntilMs, System.currentTimeMillis() + 900L)
                        if (sessionState == SessionState.Listening) {
                            dispatchTrigger(TriggerInput.ModelSpeechStarted)
                        }
                        if (!prefs.quietMode) {
                            playbackQueue.trySend(ev.data)
                        }
                    }

                    is RealtimeEvent.InputTranscription -> {
                        if (BuildConfig.DEBUG) Log.d(TAG, "heard: ${ev.text}")
                        if (ev.text.isNotBlank()) {
                            lastUserInputAtMs = System.currentTimeMillis()
                            appendTranscript(turnUserBuf, ev.text)
                            SessionStateHolder.update { it.copy(lastUserTranscript = turnUserBuf.toString()) }
                        }
                    }

                    is RealtimeEvent.OutputTranscription -> {
                        if (ev.text.isNotBlank()) {
                            appendTranscript(turnAssistantBuf, ev.text)
                            SessionStateHolder.update { it.copy(lastAssistantTranscript = turnAssistantBuf.toString()) }
                        }
                    }

                    is RealtimeEvent.ModelText -> {
                        if (ev.text.isNotBlank()) {
                            appendTranscript(turnAssistantBuf, ev.text)
                            SessionStateHolder.update { it.copy(lastAssistantTranscript = turnAssistantBuf.toString()) }
                        }
                    }

                    RealtimeEvent.Interrupted -> {
                        Log.i(TAG, "Live interrupted (speaker audible=${pcmPlayer.isAudible()})")
                        modelSpeakingActive = false
                        lastInteractionStatus = ""
                        deferredTurnCompleteWhileInProgress = false
                        echoMuteUntilMs = System.currentTimeMillis() + 300L
                        drainPlaybackQueue()
                        pcmPlayer.interrupt()
                        dispatchTrigger(TriggerInput.ModelTurnComplete)
                    }

                    RealtimeEvent.TurnComplete -> {
                        Log.i(TAG, "Live turn complete (interactionStatus=$lastInteractionStatus)")
                        modelSpeakingActive = false
                        echoMuteUntilMs = maxOf(
                            System.currentTimeMillis() + 750L,
                            pcmPlayer.audibleUntilMs + 750L,
                        )
                        if (lastInteractionStatus == "IN_PROGRESS") {
                            // With thinking enabled (e.g. LOW), the model emits TurnComplete after
                            // a brief spoken filler ("잠시만요") while background reasoning / tool
                            // execution is still underway. Hold timeline flush & silence timeout
                            // until `interactionStatus` returns to `IDLE`.
                            deferredTurnCompleteWhileInProgress = true
                            silenceTimerJob?.cancel()
                            Log.i(TAG, "Deferring turn finalization while interactionStatus is IN_PROGRESS")
                        } else {
                            deferredTurnCompleteWhileInProgress = false
                            flushTurnToTimeline()
                            dispatchTrigger(TriggerInput.ModelTurnComplete)
                        }
                        scope.launch {
                            while (pcmPlayer.isAudible(tailMs = 250L)) {
                                delay(150L)
                            }
                            pcmPlayer.pauseIdle()
                        }
                    }

                    is RealtimeEvent.InteractionStatus -> {
                        if (ev.status != lastInteractionStatus) {
                            lastInteractionStatus = ev.status
                            Log.i(TAG, "Live interactionStatus: ${ev.status}")
                            if (ev.status == "IN_PROGRESS") {
                                silenceTimerJob?.cancel()
                            } else if (ev.status == "IDLE" && deferredTurnCompleteWhileInProgress) {
                                deferredTurnCompleteWhileInProgress = false
                                flushTurnToTimeline()
                                dispatchTrigger(TriggerInput.ModelTurnComplete)
                            }
                        }
                    }

                    is RealtimeEvent.ToolCall -> {
                        Log.i(TAG, "ToolCall received: ${ev.calls.joinToString { "${it.name}(${it.args})" }}")
                        val callGen = liveSessionGen
                        scope.launch {
                            val responses = ev.calls.map { call ->
                                turnToolBadges.add(toolBadgeLabel(call.name))
                                val slot = ToolImageSlot()
                                val res = withContext(slot) { phoneActions.execute(call.name, call.args) }
                                val image = slot.image
                                Log.i(TAG, "ToolCall result ${call.name} -> $res${if (image != null) " (+image ${image.size}B in response)" else ""}")
                                ToolResponse(id = call.id, name = call.name, response = res, imageJpeg = image)
                            }
                            // A tool that outlived its conversation must not answer into the next one.
                            if (callGen == liveSessionGen && sessionState != SessionState.Idle) {
                                liveProvider.sendToolResponse(responses)
                            } else {
                                Log.i(TAG, "Dropping tool response of an ended session (gen $callGen -> $liveSessionGen)")
                            }
                            refreshLocalStoresInUi()
                        }
                    }

                    is RealtimeEvent.Error -> {
                        Log.w(TAG, "Realtime error: ${ev.message}", ev.cause)
                        if (liveConnectJob?.isActive == true) {
                            Log.i(TAG, "Ignoring RealtimeEvent.Error while connect/fallback retry is active")
                        } else if (sessionState != SessionState.Idle) {
                            cuePlayer.play(SoundCue.ERROR)
                            stopRealtimeInternal(sendBleEnd = true)
                            SessionStateHolder.update {
                                it.copy(
                                    isActive = false,
                                    statusLine = "AI 연결 오류: ${ev.message.take(140)}"
                                )
                            }
                        }
                    }

                    is RealtimeEvent.Closed -> {
                        Log.i(TAG, "Live closed: ${ev.code} ${ev.reason}")
                        if (liveConnectJob?.isActive == true) {
                            Log.i(TAG, "Ignoring RealtimeEvent.Closed(${ev.code}) while connect/fallback retry is active")
                        } else if (sessionState != SessionState.Idle) {
                            val abnormal = ev.code != 1000
                            if (abnormal && liveReconnectAttempts < MAX_LIVE_AUTO_RECONNECTS) {
                                liveReconnectAttempts++
                                Log.w(TAG, "Live session closed abnormally (${ev.code}); auto-resuming attempt #$liveReconnectAttempts")
                                val wasTranslate = sessionState == SessionState.Translating
                                val history = sessionTurns.takeLast(6).joinToString("\n") { t ->
                                    buildString {
                                        if (t.userText.isNotBlank()) append("User: ${t.userText}\n")
                                        if (t.assistantText.isNotBlank()) append("Assistant: ${t.assistantText}")
                                    }
                                }.trim()
                                if (history.isNotBlank()) pendingResumeContext = history
                                SessionStateHolder.update { it.copy(statusLine = "AI 세션 자동 복구 중...") }
                                startRealtimeInternal(translateMode = wasTranslate)
                            } else {
                                if (abnormal) cuePlayer.play(SoundCue.ERROR)
                                stopRealtimeInternal(sendBleEnd = true)
                                SessionStateHolder.update {
                                    it.copy(
                                        isActive = false,
                                        statusLine = if (abnormal) {
                                            "AI 세션이 끊김 (${ev.code}): ${ev.reason.take(140)}"
                                        } else {
                                            "세션 종료 · AI 버튼 1회로 다시 시작"
                                        }
                                    )
                                }
                            }
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    /** We are confident the gate is closed only when a ticket is missing or its auth failed. */
    private fun isGateKnownClosed(): Boolean = !canAuthenticate() || lastAuthFailed

    private fun canAuthenticate(): Boolean = hasAutoTicketProvider() || prefs.manualTicketJson.isNotBlank()

    private fun warnGateClosed() {
        val hasTicket = canAuthenticate()
        val message = when {
            !hasTicket -> "기본 안경 앱을 한 번 연결해 잠금을 풀어 주세요"
            else -> SessionStateHolder.state.value.authStatusText
        }
        Log.w(TAG, "Trigger ignored, gate closed: $message")
        cuePlayer.play(SoundCue.ERROR)
        SessionStateHolder.update { it.copy(isActive = false, needsUnlockGuide = !hasTicket, statusLine = message) }
        ensureForeground(message)
    }

    private suspend fun dispatchTrigger(input: TriggerInput, alreadyCaptured: Boolean = false) {
        // Starting an AI session or capturing a snapshot needs the firmware gate open.
        // If we know it is closed, tell the user why instead of opening a dead session.
        val startsGlassesWork = input == TriggerInput.AiButtonSingle ||
            input == TriggerInput.AiButtonDouble ||
            input == TriggerInput.WakeWord ||
            input == TriggerInput.WatchToggleVision ||
            input == TriggerInput.WatchToggleTranslate
        if (startsGlassesWork && sessionState == SessionState.Idle && !gatePassed) {
            if (bleClient.connectionState.value != BleConnectionState.READY) {
                val msg = "안경이 연결되어 있지 않습니다 — 다시 연결하는 중"
                Log.w(TAG, "Trigger $input while BLE ${bleClient.connectionState.value}")
                cuePlayer.play(SoundCue.ERROR)
                SessionStateHolder.update { it.copy(statusLine = msg) }
                val mac = activeMac.ifBlank { prefs.savedDeviceMac }
                if (mac.isNotBlank()) connectToDevice(mac.uppercase())
                return
            }
            // Gate state unknown or last attempt failed: authenticate or re-probe now instead of failing blind.
            if (!authAttempted || lastAuthFailed) {
                SessionStateHolder.update { it.copy(statusLine = "안경 준비 상태를 확인하고 있어요...") }
                runAuthHandshake()
            }
            if (!gatePassed && isGateKnownClosed()) {
                warnGateClosed()
                return
            }
        }

        val transition = stateMutex.withLock {
            val cfg = currentRemapConfig()
            val from = sessionState
            val t = SessionStateMachine.reduce(from, input, cfg)
            sessionState = t.newState
            if (input != TriggerInput.ModelSpeechStarted || from != t.newState) {
                Log.i(TAG, "Trigger $input: $from -> ${t.newState} ${t.effects.map { it.javaClass.simpleName }}")
            }
            t
        }

        syncSessionUiFlags(transition.newState)

        // Never open continuous AI voice (`0x07`) in the same burst as a camera snapshot or RTSP boot;
        // firmware rejects camera/RTSP commands with `busy=7` while `0x07` holds the MCU bus.
        val hasCameraWork = transition.effects.any {
            it is SessionEffect.CaptureSnapshot || it is SessionEffect.StartLiveVision
        }

        for (effect in transition.effects) {
            when (effect) {
                is SessionEffect.SendBle -> {
                    val isContinuousStart = effect.frame.cmd == Cmd.CAMERA &&
                        effect.frame.payload.size >= 3 &&
                        (effect.frame.payload[2].toInt() and 0xFF) == 0x07
                    if (isContinuousStart && hasCameraWork) {
                        Log.i(TAG, "Deferring continuous mic (0x07) until camera/RTSP completes")
                        continue
                    }
                    if (isContinuousStart && input == TriggerInput.DeviceInterrupted && pausedMicForCamera) {
                        // A capture is running; its own path reopens the microphone when it is done.
                        Log.i(TAG, "Not reopening the mic after an interrupt: the camera owns the glasses bus")
                        continue
                    }
                    if (isContinuousStart) {
                        lastContinuousStartSentMs = System.currentTimeMillis()
                    }
                    bleClient.sendFrame(effect.frame)
                    if (isContinuousStart) {
                        scheduleMicUpgradeWatchdog()
                    }
                }

                is SessionEffect.StartRealtime -> {
                    startRealtimeInternal(effect.translateMode)
                }

                SessionEffect.StopRealtime -> {
                    stopRealtimeInternal(sendBleEnd = false)
                }

                SessionEffect.InterruptPlayback -> {
                    modelSpeakingActive = false
                    drainPlaybackQueue()
                    pcmPlayer.interrupt()
                }

                is SessionEffect.PlayCue -> {
                    cuePlayer.play(mapCue(effect.cueName))
                }

                is SessionEffect.CaptureSnapshot -> {
                    pendingSnapshot = PendingSnapshot(effect.autoPrompt, effect.saveAsNote)
                    retriedSnapAfterBusy7 = false
                    snapshotCaptureRetried = false
                    pausedMicForCamera = true
                    micResumeSentAtMs = 0L
                    scheduleSnapshotResumeWatchdog()
                    if (!alreadyCaptured) {
                        SessionStateHolder.update { it.copy(statusLine = "고화질 스냅샷 촬영 중...") }
                        scope.launch {
                            pauseContinuousMicForCamera()
                            boostBleLinkForSnapshot()
                            bleClient.sendFrame(GlassesCommands.captureSnapshot())
                        }
                    }
                }

                SessionEffect.StartLiveVision -> {
                    // Live vision talks through the phone microphone: make sure it may record
                    // before the stream is up (matters when the app has not been opened since the
                    // glasses connected and the screen is off).
                    requestMicrophoneGrant()
                    stopLiveVisionResources(sendStopWifi = false)
                    rtspBootAcked = false
                    p2pConnected = false
                    rtspStreamingActive = false
                    retriedRtspAfterBusy7 = false
                    rtspFallbackChannelTried = false
                    lastRtspUrl = null
                    visionWifiStarted = !prefs.liveVisionGlassesMic
                    if (prefs.liveVisionGlassesMic) {
                        SessionStateHolder.update { it.copy(isLiveVisionOn = true) }
                        startBleContinuousVisionFallback("연속 시야 · 안경 마이크 유지(스냅샷)", exitWifi = false)
                        continue
                    }
                    SessionStateHolder.update {
                        it.copy(isLiveVisionOn = true, statusLine = "실시간 화면을 켜고 있어요...")
                    }
                    rtspP2pJob = scope.launch {
                        pauseContinuousMicForCamera()
                        if (sessionState != SessionState.LiveVision) return@launch
                        // Android uses Wi-Fi Direct P2P (0x41 [02,01,14,01]) instead of SoftAP (02):
                        // zero Wi-Fi confirmation popup and zero disruption to existing internet Wi-Fi.
                        bleClient.sendFrame(GlassesCommands.startRtspP2p())
                        val p2p = rtspP2pConnector.connectToGlasses(
                            deviceName = activeName.ifBlank { prefs.savedDeviceName },
                            deviceMac = activeMac.ifBlank { prefs.savedDeviceMac },
                            timeoutMs = 18_000L,
                        )
                        if (sessionState != SessionState.LiveVision) return@launch
                        if (p2p != null) {
                            p2pConnected = true
                            startRtspHeartbeatLoop()
                            SessionStateHolder.update {
                                it.copy(statusLine = "안경 카메라 연결됨 · 화면을 불러오고 있어요...")
                            }
                            val url = resolveP2pRtspUrl(p2p.isGroupOwner, p2p.groupOwnerIp)
                            if (sessionState == SessionState.LiveVision) {
                                startRtspStreamIfIdle(url, useSoftApNetwork = false)
                            }
                        } else {
                            startBleContinuousVisionFallback("연속 사진 모드로 전환했어요")
                        }
                    }
                }

                SessionEffect.StopLiveVision -> {
                    stopLiveVisionResources(sendStopWifi = true)
                    SessionStateHolder.update { it.copy(isLiveVisionOn = false, lastSnapshotInfo = null) }
                    if (sessionState != SessionState.Idle) {
                        scope.launch {
                            delay(400L)
                            resumeContinuousMicAfterCamera()
                        }
                    }
                }
            }
        }
    }

    private fun startRealtimeInternal(translateMode: Boolean) {
        val apiKey = prefs.apiKey.trim()
        if (apiKey.isEmpty()) {
            cuePlayer.play(SoundCue.ERROR)
            scope.launch {
                stateMutex.withLock { sessionState = SessionState.Idle }
                bleClient.sendFrame(GlassesCommands.voiceState(VoiceState.END))
                syncSessionUiFlags(SessionState.Idle)
                SessionStateHolder.update {
                    it.copy(statusLine = getString(R.string.svc_need_api_key))
                }
            }
            return
        }

        modelSpeakingActive = false
        echoMuteUntilMs = 0L
        lastInteractionStatus = ""
        deferredTurnCompleteWhileInProgress = false
        if (currentSessionId.isBlank()) {
            currentSessionId = "sess_${System.currentTimeMillis()}"
            sessionTurns.clear()
            SessionStateHolder.update {
                it.copy(
                    currentSessionId = currentSessionId,
                    currentSessionTurns = emptyList(),
                    lastUserTranscript = "",
                    lastAssistantTranscript = "",
                    lastSnapshotInfo = null,
                )
            }
        }

        pcmPlayer.quietMode = prefs.quietMode
        cuePlayer.quietMode = prefs.quietMode
        opusDecoder.start()
        micRecorder?.start()
        pcmPlayer.start()
        startHeartbeatLoop()
        resetSilenceTimer()

        val baseInstruction = buildString {
            append(SystemPromptBuilder.DEFAULT_SYSTEM_INSTRUCTION)
            append("\n\n")
            // Quiet mode asks for one-sentence answers; do not contradict it with a long-answer style.
            append(SystemPromptBuilder.spokenStyleInstruction(if (prefs.quietMode) "brief" else prefs.answerDetail, prefs.speechPace))
            append("\n\n[Live Smart Glasses Runtime State]\n")
            val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm (EEE)", Locale.KOREA).format(Date())
            append("- Current local time: $nowStr\n")
            SessionStateHolder.state.value.batteryPercent?.let { bat ->
                val chg = if (SessionStateHolder.state.value.isCharging) " (charging)" else ""
                append("- Glasses battery: $bat%$chg\n")
            }
            append("- Glasses camera right now: ${if (sessionState == SessionState.LiveVision) "ON (live streaming)" else "OFF (call capture_snapshot or start_live_vision before claiming to see anything)"}\n")
            pendingResumeContext?.takeIf { it.isNotBlank() }?.let { history ->
                append("\nContinue this existing conversation room seamlessly. Prior conversation context:\n")
                append(history)
            }
        }
        val nowMs = System.currentTimeMillis()
        val configuredModelId = if (translateMode) prefs.translateModelId else prefs.liveModelId
        val skipExhaustedLive1 = !translateMode &&
            LiveWebSocketProtocol.isLive1Model(configuredModelId) &&
            nowMs < prefs.live1ExhaustedUntilMs
        val initialModelId = if (skipExhaustedLive1) {
            LiveWebSocketProtocol.FALLBACK_LIVE_MODEL
        } else {
            configuredModelId
        }
        val config = applyThinkingPolicy(
            RealtimeConfig(
                apiKey = apiKey,
                modelId = initialModelId,
                systemInstruction = baseInstruction,
                voiceName = prefs.voiceName,
                translateMode = translateMode,
                translateTargetLang = prefs.translateTargetLang,
                enableTools = !translateMode,
                quietMode = prefs.quietMode,
                enableGoogleSearch = prefs.liveGoogleSearch,
                proactiveVideo = prefs.liveProactiveVideo,
                startOfSpeechSensitivity = START_SENSITIVITY,
                enableContextCompression = !translateMode,
            )
        )

        SessionStateHolder.update {
            it.copy(
                isActive = true,
                isTranslateMode = translateMode,
                statusLine = if (translateMode) "동시통역 연결 중..." else "AI Live 연결 중..."
            )
        }
        ensureForeground(if (translateMode) "동시통역 실행 중" else "AI Live 대화 중")

        liveConnectJob?.cancel()
        val myGen = ++liveSessionGen
        liveConnectJob = scope.launch {
            var connectNotice: String? = if (skipExhaustedLive1) {
                "Live 1 일일 한도 도달 · 4 Live로 연결됨 · 말씀하세요"
            } else {
                null
            }
            Log.i(
                TAG,
                "Live connecting: model=${config.modelId} translate=$translateMode search=${config.enableGoogleSearch} " +
                    "thinking=${config.thinkingLevel ?: "MINIMAL"} gen=$myGen"
            )
            runCatching {
                try {
                    val usedSearchBridge = connectSingleModelWithFallbacks(config)
                    if (usedSearchBridge && connectNotice == null) {
                        connectNotice = "무료 Google 검색(web_search) 브리지로 연결됨 · 말씀하세요"
                    }
                } catch (e: java.io.IOException) {
                    // Free-tier `gemini-live-1` has a 20 RPD cap; when exhausted it rejects with
                    // 1011 / RESOURCE_EXHAUSTED even after dropping native googleSearch. Cache the
                    // cooldown until next Pacific Time midnight and seamlessly fall back to 4 Live.
                    if (translateMode || !LiveWebSocketProtocol.isLive1Model(config.modelId) || !isQuotaError(e)) {
                        throw e
                    }
                    val cooldownUntil = nextPacificMidnightUtcMs(System.currentTimeMillis())
                    prefs.live1ExhaustedUntilMs = cooldownUntil
                    Log.w(TAG, "gemini-live-1 quota exhausted; falling back to gemini-4-live until $cooldownUntil")
                    val fallbackConfig = applyThinkingPolicy(
                        config.copy(modelId = LiveWebSocketProtocol.FALLBACK_LIVE_MODEL)
                    )
                    connectSingleModelWithFallbacks(fallbackConfig)
                    connectNotice = "Live 1 일일 한도 도달 · 4 Live로 자동 전환됨 · 말씀하세요"
                }
                if (myGen != liveSessionGen) return@runCatching
                Log.i(TAG, "Live setup complete (gen=$myGen)")
                connectNotice?.let { notice ->
                    SessionStateHolder.update { it.copy(statusLine = notice) }
                    ensureForeground(notice)
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException || myGen != liveSessionGen) return@onFailure
                Log.e(TAG, "Live connect failed", err)
                cuePlayer.play(SoundCue.ERROR)
                stopRealtimeInternal(sendBleEnd = true)
                SessionStateHolder.update {
                    it.copy(
                        isActive = false,
                        statusLine = "AI 연결 실패: ${describeLiveError(err)}"
                    )
                }
            }
        }
    }

    /**
     * Applies user's thinking preference safely per model:
     * - `gemini-live-1` (and custom models): honors `prefs.liveThinkingLevel` (default `LOW`) and
     *   pairs it with `functionBehavior = "NON_BLOCKING"` as required by the Live API.
     * - `gemini-4-live` and translate sessions: always omits thinking (`MINIMAL`) because free-tier
     *   `gemini-4-live` stalled tool calls under `LOW`.
     */
    private fun applyThinkingPolicy(config: RealtimeConfig): RealtimeConfig {
        if (config.translateMode || LiveWebSocketProtocol.isFourLiveModel(config.modelId)) {
            return config.copy(thinkingLevel = null, functionBehavior = null)
        }
        val level = prefs.liveThinkingLevel.trim().uppercase(Locale.US).takeIf { it.isNotEmpty() && it != "MINIMAL" }
        return if (level != null) {
            config.copy(thinkingLevel = level, functionBehavior = "NON_BLOCKING")
        } else {
            config.copy(thinkingLevel = null, functionBehavior = null)
        }
    }

    /**
     * Connects to a single model with per-model compatibility fallbacks:
     * 1) If setup is rejected with 1007 while `contextWindowCompression` is enabled, retry without it.
     * 2) If native `googleSearch` triggers a free-tier quota error (1011), retry with our free
     *    `web_search` function bridge. Returns `true` if the search bridge was used.
     */
    private suspend fun connectSingleModelWithFallbacks(initial: RealtimeConfig): Boolean {
        var current = initial
        var usedSearchBridge = false
        while (true) {
            try {
                liveProvider.connect(current)
                return usedSearchBridge
            } catch (e: java.io.IOException) {
                val msg = e.message.orEmpty()
                if (current.enableContextCompression && "1007" in msg) {
                    Log.w(TAG, "Live setup rejected (1007) with contextWindowCompression; retrying without compression")
                    current = current.copy(enableContextCompression = false)
                    continue
                }
                if (current.enableTools && current.enableGoogleSearch && isQuotaError(e)) {
                    Log.w(TAG, "Native googleSearch refused (1011) on ${current.modelId}; retrying with free web_search tool bridge")
                    val bridgeInstruction = "${current.systemInstruction.orEmpty()}\n${SystemPromptBuilder.WEB_SEARCH_TOOL_INSTRUCTION}".trim()
                    current = current.copy(
                        enableGoogleSearch = false,
                        enableWebSearchTool = true,
                        systemInstruction = bridgeInstruction,
                    )
                    usedSearchBridge = true
                    continue
                }
                throw e
            }
        }
    }

    private fun nextPacificMidnightUtcMs(nowMs: Long): Long {
        val pacific = ZoneId.of("America/Los_Angeles")
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), pacific)
            .toLocalDate()
            .plusDays(1)
            .atStartOfDay(pacific)
            .toInstant()
            .toEpochMilli()
    }

    private fun isQuotaError(e: Throwable): Boolean {
        val m = e.message.orEmpty()
        return "1011" in m || "quota" in m.lowercase() || "RESOURCE_EXHAUSTED" in m
    }

    private fun describeLiveError(err: Throwable): String {
        val msg = err.message.orEmpty()
        return when {
            "API key not valid" in msg || "API_KEY_INVALID" in msg -> "API 키가 올바르지 않습니다 (제어 탭에서 연결 테스트)"
            "not found" in msg && "model" in msg.lowercase() -> "모델 ID를 찾을 수 없습니다: ${msg.take(100)}"
            "timed out" in msg -> "응답 시간 초과 — 네트워크를 확인하세요"
            isQuotaError(err) -> "할당량 초과 — AI Studio 사용량·결제 상태 확인 (제어 탭 연결 테스트로 원인 진단)"
            msg.isBlank() -> err.javaClass.simpleName
            else -> msg.take(140)
        }
    }

    private fun stopRealtimeInternal(sendBleEnd: Boolean) {
        liveSessionGen++
        lastInteractionStatus = ""
        deferredTurnCompleteWhileInProgress = false
        heartbeatJob?.cancel()
        heartbeatJob = null
        micUpgradeWatchdogJob?.cancel()
        micUpgradeWatchdogJob = null
        snapshotResumeWatchdogJob?.cancel()
        snapshotResumeWatchdogJob = null
        silenceTimerJob?.cancel()
        silenceTimerJob = null
        liveConnectJob?.cancel()
        liveConnectJob = null
        pendingSnapshot = null
        micResumeSentAtMs = 0L
        rtspExitMicRetries = 0
        visionFrameRequest?.cancel()
        visionFrameRequest = null
        throughputResetJob?.cancel()
        bleClient.setHighThroughput(false)
        snapshotTransferUntilMs = 0L
        pendingToolSnapshot?.cancel()
        pendingToolSnapshot = null
        lastToolSnapshotAtMs = 0L
        recentButtonSnapshotBytes = null
        recentButtonSnapshotAtMs = 0L
        snapshotCaptureRetried = false
        snapshotRetrySentAtMs = 0L
        snapshotFailedAtMs = 0L
        lastSessionSnapshotPath = null
        pruneOldSnapshots()
        continuousMicActive = false
        pendingContinuousUpgrade = false
        pausedMicForCamera = false
        micBlockedByMode = false
        modelSpeakingActive = false
        echoMuteUntilMs = 0L
        bleVisionSnapWaiter?.cancel()
        bleVisionSnapWaiter = null
        stopLiveVisionResources(sendStopWifi = sessionState == SessionState.LiveVision)

        flushTurnToTimeline()
        currentSessionId = ""
        pendingResumeContext = null
        SessionStateHolder.update { it.copy(lastSnapshotInfo = null) }
        clearSessionNotification()
        liveProvider.disconnect()
        opusDecoder.stop()
        localMic.stop()
        pcmPlayer.setCommunicationMode(false)
        micRecorder?.stop()
        drainPlaybackQueue()
        pcmPlayer.interrupt()

        if (sendBleEnd) {
            scope.launch {
                stateMutex.withLock { sessionState = SessionState.Idle }
                bleClient.sendFrame(GlassesCommands.stopAiVoice())
                bleClient.sendFrame(GlassesCommands.voiceState(VoiceState.LISTENING))
                syncSessionUiFlags(SessionState.Idle)
            }
        } else {
            syncSessionUiFlags(sessionState)
        }
    }

    private suspend fun pauseContinuousMicForCamera(forceStop: Boolean = false) {
        if (bleClient.connectionState.value != BleConnectionState.READY) return
        pausedMicForCamera = true
        micResumeSentAtMs = 0L
        micUpgradeWatchdogJob?.cancel()
        micUpgradeWatchdogJob = null
        val wasActive = forceStop ||
            continuousMicActive ||
            (System.currentTimeMillis() - lastContinuousStartSentMs) in 0..3_500L
        continuousMicActive = false
        if (wasActive) {
            Log.i(TAG, "Pausing continuous AI mic (0x0B) so camera/RTSP avoids busy=7")
            bleClient.sendFrame(GlassesCommands.stopAiVoice())
            delay(MIC_STOP_SETTLE_MS)
        }
    }

    private suspend fun resumeContinuousMicAfterCamera(duringLiveVision: Boolean = false) {
        snapshotResumeWatchdogJob?.cancel()
        snapshotResumeWatchdogJob = null
        pausedMicForCamera = false
        if (sessionState == SessionState.Idle) return
        if (sessionState == SessionState.LiveVision && !duringLiveVision) return
        if (bleClient.connectionState.value != BleConnectionState.READY) return
        // Callers overlap (capture-done handler, then the tool/loop `finally`): send `0x07` only once.
        micResumeMutex.withLock {
            val resumePending = (System.currentTimeMillis() - micResumeSentAtMs) in 0..3_500L
            // A late reply to a `0x07` sent just before the pause can set the flag again although the
            // microphone was closed since, so the flag only counts while audio is really arriving.
            val streaming = continuousMicActive && System.currentTimeMillis() - lastAudioFrameMs < 1_000L
            if (!streaming && !resumePending) {
                Log.i(TAG, "Resuming continuous AI mic (0x07) after camera operation")
                micResumeSentAtMs = System.currentTimeMillis()
                lastContinuousStartSentMs = System.currentTimeMillis()
                bleClient.sendFrame(GlassesCommands.startContinuousAiVoice())
                scheduleMicUpgradeWatchdog()
            }
        }
    }

    private fun scheduleSnapshotResumeWatchdog() {
        snapshotResumeWatchdogJob?.cancel()
        snapshotResumeWatchdogJob = scope.launch {
            delay(SNAPSHOT_WATCHDOG_MS)
            if (pendingSnapshot == null && !pausedMicForCamera) return@launch
            // If chunks are still actively arriving inside the transfer window, give them one more grace window.
            if (System.currentTimeMillis() < snapshotTransferUntilMs) {
                delay(SNAPSHOT_CHUNK_GAP_MS + 1_000L)
                if (pendingSnapshot == null && !pausedMicForCamera) return@launch
            }
            Log.w(TAG, "Snapshot timed out after ${SNAPSHOT_WATCHDOG_MS}ms in $sessionState — clearing it")
            pendingSnapshot = null
            snapshotTransferUntilMs = 0L
            relaxBleLinkIfIdle()
            when {
                sessionState == SessionState.Idle -> pausedMicForCamera = false
                // RTSP owns the camera and the microphone; nothing to reopen there.
                sessionState == SessionState.LiveVision && bleVisionLoopJob?.isActive != true -> Unit
                else -> resumeContinuousMicAfterCamera(duringLiveVision = sessionState == SessionState.LiveVision)
            }
        }
    }

    private fun scheduleMicUpgradeWatchdog() {
        micUpgradeWatchdogJob?.cancel()
        micUpgradeWatchdogJob = scope.launch {
            val sentAt = lastContinuousStartSentMs
            delay(2_200L)
            if (sessionState == SessionState.Idle || pausedMicForCamera || rtspStreamingActive) return@launch
            if (bleClient.connectionState.value != BleConnectionState.READY) return@launch
            // An acknowledged start is no proof: only audio frames show that the microphone is open.
            val noAudioYet = lastAudioFrameMs < sentAt
            if (noAudioYet && !micBlockedByMode) {
                Log.w(TAG, "No Opus frames 2.2s after 0x41 [02,01,07,01] — retrying continuous AI voice start")
                lastContinuousStartSentMs = System.currentTimeMillis()
                bleClient.sendFrame(GlassesCommands.startContinuousAiVoice())
            }
        }
    }

    /** True when glasses microphone audio should be arriving right now. */
    private fun isGlassesMicExpected(): Boolean =
        sessionState != SessionState.Idle &&
            bleClient.connectionState.value == BleConnectionState.READY &&
            !pausedMicForCamera &&
            !rtspStreamingActive &&
            pendingSnapshot == null &&
            pendingToolSnapshot == null &&
            mediaSyncJob?.isActive != true &&
            // Live vision over RTSP talks through the phone microphone; only the snapshot loop keeps this one.
            (sessionState != SessionState.LiveVision || bleVisionLoopJob?.isActive == true)

    /** Runs every heartbeat: restarts a microphone that stopped sending audio, or ends the session visibly. */
    private suspend fun checkGlassesMic(watchdog: MicStreamWatchdog) {
        val now = System.currentTimeMillis()
        val action = watchdog.check(
            nowMs = now,
            micExpected = isGlassesMicExpected(),
            lastFrameMs = lastAudioFrameMs,
            lastStartMs = lastContinuousStartSentMs,
            blocked = micBlockedByMode,
        )
        when (action) {
            MicAction.NONE -> Unit
            MicAction.RESEND, MicAction.CYCLE -> {
                Log.w(TAG, "No glasses mic audio for ${now - lastAudioFrameMs}ms in $sessionState (blocked=$micBlockedByMode) — $action")
                continuousMicActive = false
                if (action == MicAction.CYCLE) {
                    bleClient.sendFrame(GlassesCommands.stopAiVoice())
                    delay(MIC_STOP_SETTLE_MS)
                }
                // The camera may have taken over, or the session ended, during the pause above.
                if (!isGlassesMicExpected()) return
                // Stamped so the `0x73 [03,01]` echo is not mistaken for a button press.
                lastContinuousStartSentMs = System.currentTimeMillis()
                bleClient.sendFrame(GlassesCommands.startContinuousAiVoice())
            }
            MicAction.GIVE_UP -> {
                // Let a running answer finish; the next heartbeat asks again.
                if (modelSpeakingActive || pcmPlayer.isAudible()) return
                Log.e(TAG, "Glasses mic did not come back — ending the session")
                endSessionForDeadMic()
            }
        }
    }

    /** Ends the running session (only if it is still [gen]) with an error tone; false if there was none. */
    private suspend fun endSessionWithError(gen: Int = liveSessionGen): Boolean {
        val ended = stateMutex.withLock {
            (gen == liveSessionGen && sessionState != SessionState.Idle).also { if (it) sessionState = SessionState.Idle }
        }
        if (!ended) return false
        cuePlayer.play(SoundCue.ERROR)
        stopRealtimeInternal(sendBleEnd = false)
        return true
    }

    /** The glasses stopped answering on an open link: end the session and reconnect. */
    private fun startLinkRecovery(reason: String) {
        val mac = activeMac.ifBlank { prefs.savedDeviceMac }.uppercase()
        if (mac.isBlank() || linkRecovery.isRunning || isRepairingBond) return
        recoveringMac = mac
        lastBleStallReconnectMs = System.currentTimeMillis()
        if (linkRecovery.start()) Log.w(TAG, "Reconnecting BLE link to $mac: $reason")
    }

    private fun linkRecoveringStatus(): String = getString(
        if (sessionResume.isPending) R.string.svc_link_recovering_resume else R.string.svc_link_recovering
    )

    /** Picks up the conversation the link stall ended, unless the user already did something else. */
    private suspend fun resumeStalledSession(settleMs: Long) {
        // The gate opens before the post-connect setup is through; do not mix the microphone start into it.
        authMutex.withLock { }
        // The glasses answer the stop frames first; that answer must not reach the new session.
        delay(settleMs)
        if (sessionState != SessionState.Idle || !gatePassed ||
            bleClient.connectionState.value != BleConnectionState.READY
        ) {
            Log.i(TAG, "Not resuming the conversation after the stall (state=$sessionState gate=$gatePassed)")
            sessionResume.clear()
            return
        }
        val plan = sessionResume.take(System.currentTimeMillis())
        if (plan == null) {
            Log.i(TAG, "Not resuming the conversation: the reconnect took too long")
            SessionStateHolder.update { it.copy(statusLine = getString(R.string.svc_link_restored_ended)) }
            return
        }
        Log.i(TAG, "Resuming conversation ${plan.sessionId} after the stall: ${plan.trigger}")
        loadConversation(plan.sessionId)
        dispatchTrigger(plan.trigger)
    }

    private fun endSessionForDeadMic() {
        val gen = liveSessionGen
        // Separate coroutine: stopping the session cancels the heartbeat loop that calls this.
        scope.launch {
            if (!endSessionWithError(gen)) return@launch
            SessionStateHolder.update { it.copy(statusLine = getString(R.string.svc_mic_stopped)) }
            bleClient.sendFrame(GlassesCommands.stopAiVoice())
            bleClient.sendFrame(GlassesCommands.voiceState(VoiceState.LISTENING))
        }
    }

    private fun startRtspHeartbeatLoop() {
        rtspHeartbeatJob?.cancel()
        rtspHeartbeatJob = scope.launch {
            while (isActive && sessionState == SessionState.LiveVision) {
                delay(5_000L)
                if (bleClient.connectionState.value == BleConnectionState.READY) {
                    bleClient.sendFrame(GlassesCommands.rtspHeartbeat())
                }
            }
        }
    }

    private suspend fun waitForRtspIpOrDefault(): String {
        repeat(16) {
            lastRtspUrl?.let { return it }
            delay(500L)
        }
        return "rtsp://192.168.49.49:8554/ch0"
    }

    private suspend fun resolveP2pRtspUrl(isGroupOwner: Boolean, groupOwnerIp: String?): String {
        val waitSteps = if (!isGroupOwner && !groupOwnerIp.isNullOrBlank()) 4 else 16
        repeat(waitSteps) {
            lastRtspUrl?.let { return it }
            delay(400L)
        }
        if (!isGroupOwner && !groupOwnerIp.isNullOrBlank()) {
            return "rtsp://$groupOwnerIp:8554/ch0"
        }
        return "rtsp://192.168.49.49:8554/ch0"
    }

    private fun startRtspStreamIfIdle(url: String, useSoftApNetwork: Boolean) {
        synchronized(rtspStartLock) {
            if (rtspStreamingActive || sessionState != SessionState.LiveVision) return
            rtspStreamingActive = true
            rtspRetryCount = 0
        }
        startRtspStream(url, useSoftApNetwork = useSoftApNetwork, initialDelayMs = 450L)
    }

    private fun startRtspStream(url: String, useSoftApNetwork: Boolean = false, initialDelayMs: Long = 0L) {
        bleVisionLoopJob?.cancel()
        bleVisionLoopJob = null
        continuousBleSnapPending = false
        SessionStateHolder.update { it.copy(statusLine = "실시간 화면을 불러오고 있어요...") }
        scope.launch {
            if (initialDelayMs > 0L) delay(initialDelayMs)
            if (sessionState != SessionState.LiveVision || !rtspStreamingActive) return@launch
            rtspGrabber.start(
                rtspUrl = url,
                network = if (useSoftApNetwork) rtspBinder.localNetwork else null,
                intervalMs = 1_000L,
                onFrame = { jpeg ->
                    lastRtspFrame = jpeg
                    lastRtspFrameAtMs = SystemClock.elapsedRealtime()
                    if (sessionState == SessionState.LiveVision && liveProvider.isConnected) {
                        liveProvider.sendImageJpeg(jpeg)
                        if (firstLiveVisionFramePending) {
                            firstLiveVisionFramePending = false
                            liveProvider.sendTextPrompt("방금 실시간 안경 카메라 첫 영상 프레임이 들어왔습니다. 지금 눈앞에 보이는 장면을 자연스럽게 설명해 주세요.")
                        }
                        SessionStateHolder.update {
                            it.copy(
                                statusLine = when {
                                    rtspMicActive -> "실시간 화면으로 함께 보고 있어요"
                                    localMic.isRunning -> "실시간 화면 켜짐 · 폰 마이크로 듣고 있어요"
                                    else -> "실시간 화면을 보고 있어요"
                                },
                                lastSnapshotInfo = "실시간 화면 전송 중"
                            )
                        }
                    }
                },
                onError = { err ->
                    if (sessionState == SessionState.LiveVision && rtspStreamingActive) {
                        if (rtspRetryCount < 2) {
                            rtspRetryCount++
                            Log.w(TAG, "RTSP error ($err) — retry #$rtspRetryCount on $url in 800ms")
                            startRtspStream(url, useSoftApNetwork = useSoftApNetwork, initialDelayMs = 800L)
                        } else if (!rtspFallbackChannelTried && url.endsWith("/ch0")) {
                            rtspFallbackChannelTried = true
                            rtspRetryCount = 0
                            val altUrl = url.removeSuffix("/ch0") + "/ch4"
                            Log.w(TAG, "RTSP /ch0 failed ($err) — retrying $altUrl")
                            startRtspStream(altUrl, useSoftApNetwork = useSoftApNetwork, initialDelayMs = 300L)
                        } else {
                            rtspStreamingActive = false
                            startBleContinuousVisionFallback("연속 사진 모드로 전환했어요")
                        }
                    }
                },
            )
            // Voice input alongside RTSP. Measured on firmware 1.00.06: the BLE microphone is refused
            // while streaming (busy=20) and the stream's audio track never carries a packet, so the
            // phone's own microphone takes over at once. Playback stays on A2DP; no call-audio link.
            ++rtspGrabGen
            rtspMicActive = false
            pausedMicForCamera = false
            startFallbackLocalMicForRtsp()
        }
    }

    private fun startFallbackLocalMicForRtsp() {
        if (sessionState != SessionState.LiveVision || localMic.isRunning) return
        pcmPlayer.setCommunicationMode(false)
        val route = localMic.start { pcm ->
            if (sessionState == SessionState.LiveVision && liveProvider.isConnected) {
                resetSilenceTimer()
                val nowMs = System.currentTimeMillis()
                val suppressEcho = prefs.echoSuppressionEnabled &&
                    (modelSpeakingActive || pcmPlayer.isAudible(tailMs = 750L) || nowMs < echoMuteUntilMs)
                val outbound = if (suppressEcho) ByteArray(pcm.size) else pcm
                liveProvider.sendAudioPcm16k(outbound)
            }
        }
        when (route) {
            FallbackMicRoute.DEVICE_MIC -> {
                SessionStateHolder.update { it.copy(statusLine = getString(R.string.svc_live_vision_phone_mic)) }
                scope.launch {
                    delay(1_200L)
                    if (localMic.isRunning && localMic.isSilencedBySystem() && !fgsMicrophoneType) {
                        requestMicrophoneGrant()
                        delay(1_500L)
                    }
                    if (localMic.isRunning && localMic.isSilencedBySystem()) {
                        Log.w(TAG, "Device mic is silenced by the system (fgsMic=$fgsMicrophoneType) — the app must be opened once after connecting")
                        SessionStateHolder.update { it.copy(statusLine = "폰 마이크가 막혀 있습니다 · 앱을 한 번 열어 주세요") }
                        if (liveProvider.isConnected) {
                            liveProvider.sendTextPrompt("시스템 안내: 실시간 영상은 켜졌지만 휴대폰이 잠겨 있어 휴대폰 마이크가 막혔습니다. 사용자에게 '휴대폰에서 앱을 한 번 열어 주세요'라고 한 문장으로만 안내하세요.")
                        }
                    }
                }
            }
            FallbackMicRoute.NONE -> {
                Log.w(TAG, "Device mic unavailable during RTSP (permission or audio focus) — vision continues without voice input")
                SessionStateHolder.update { it.copy(statusLine = "연속 시야 실시간 영상 · 마이크 권한 필요") }
            }
        }
    }

    /**
     * Continuous vision over BLE snapshots, keeping the glasses microphone. The firmware cannot
     * capture while its microphone streams (busy=7), so every frame costs a microphone pause of
     * about 2.3 s (capture only; the transfer runs with the microphone back on). Frames are
     * therefore taken while the model is talking (the microphone is echo-gated then anyway) or
     * once the wearer has been quiet for a moment, and never mid-sentence unless long overdue.
     */
    private fun startBleContinuousVisionFallback(statusReason: String, exitWifi: Boolean = true) {
        rtspMicActive = false
        rtspGrabGen++
        rtspGrabber.stop()
        localMic.stop()
        pcmPlayer.setCommunicationMode(false)
        rtspStreamingActive = false
        p2pConnected = false
        rtspHeartbeatJob?.cancel()
        rtspHeartbeatJob = null
        rtspP2pConnector.disconnect()
        rtspBinder.disconnect()
        Log.i(TAG, "Starting BLE continuous vision loop: $statusReason")
        SessionStateHolder.update { it.copy(statusLine = statusReason) }

        bleVisionLoopJob?.cancel()
        bleVisionLoopJob = scope.launch {
            // Exit glasses RTSP Wi-Fi mode (0x15) first so BLE snapshots (0x06) do not hit busy=20.
            if (exitWifi && bleClient.connectionState.value == BleConnectionState.READY) {
                bleClient.sendFrame(GlassesCommands.stopWifi())
                visionWifiStarted = false
                delay(500L)
            }
            lastVisionFrameMs = 0L
            while (isActive && sessionState == SessionState.LiveVision) {
                val now = System.currentTimeMillis()
                val sinceFrame = now - lastVisionFrameMs
                // While the model talks the microphone only sends silence (echo gate): a free window.
                val freeWindow = modelSpeakingActive && prefs.echoSuppressionEnabled
                val userQuiet = now - lastUserVoiceMs >= VISION_USER_QUIET_MS
                val due = sinceFrame >= (if (freeWindow) VISION_GAP_WHILE_MODEL_TALKS_MS else VISION_GAP_IDLE_MS)
                val overdue = sinceFrame >= VISION_GAP_MAX_MS
                if (bleClient.connectionState.value == BleConnectionState.READY &&
                    pendingSnapshot == null &&
                    pendingToolSnapshot == null &&
                    ((due && (freeWindow || userQuiet)) || overdue || visionFrameRequest != null)
                ) {
                    pauseContinuousMicForCamera()
                    boostBleLinkForSnapshot()
                    retriedSnapAfterBusy7 = false
                    continuousBleSnapPending = true
                    val waiter = CompletableDeferred<Unit>()
                    bleVisionSnapWaiter = waiter
                    bleClient.sendFrame(GlassesCommands.captureSnapshot(VISION_LOOP_QUALITY))
                    val arrived = withTimeoutOrNull(6_000L) { waiter.await() } != null
                    continuousBleSnapPending = false
                    if (bleVisionSnapWaiter === waiter) bleVisionSnapWaiter = null
                    lastVisionFrameMs = System.currentTimeMillis()
                    if (!arrived) {
                        orphanSnapshotUntilMs = System.currentTimeMillis() + ORPHAN_SNAPSHOT_WINDOW_MS
                        snapshotTransferUntilMs = 0L
                        visionFrameRequest?.cancel()
                        visionFrameRequest = null
                    }
                    // Normally already reopened at capture-done; this covers a capture that never came.
                    if (isActive && sessionState == SessionState.LiveVision) {
                        resumeContinuousMicAfterCamera(duringLiveVision = true)
                    }
                }
                delay(250L)
            }
        }
    }

    private fun stopLiveVisionResources(sendStopWifi: Boolean) {
        rtspBootWatchdogJob?.cancel()
        rtspBootWatchdogJob = null
        rtspP2pJob?.cancel()
        rtspP2pJob = null
        bleVisionLoopJob?.cancel()
        bleVisionLoopJob = null
        if (continuousBleSnapPending) {
            orphanSnapshotUntilMs = System.currentTimeMillis() + ORPHAN_SNAPSHOT_WINDOW_MS
            snapshotTransferUntilMs = 0L
        }
        continuousBleSnapPending = false
        visionFrameRequest?.cancel()
        visionFrameRequest = null
        p2pConnected = false
        rtspStreamingActive = false
        firstLiveVisionFramePending = false
        rtspMicActive = false
        lastRtspFrame = null
        rtspGrabGen++
        rtspHeartbeatJob?.cancel()
        rtspHeartbeatJob = null
        rtspGrabber.stop()
        localMic.stop()
        pcmPlayer.setCommunicationMode(false)
        rtspP2pConnector.disconnect()
        rtspBinder.disconnect()
        lastRtspUrl = null
        if (sendStopWifi && visionWifiStarted && bleClient.connectionState.value == BleConnectionState.READY) {
            scope.launch { bleClient.sendFrame(GlassesCommands.stopWifi()) }
        }
        visionWifiStarted = false
    }

    private suspend fun handleGlassesTool(toolName: String, args: JsonObject): JsonObject = when (toolName) {
        "capture_snapshot" -> {
            if (bleClient.connectionState.value != BleConnectionState.READY) {
                buildJsonObject {
                    put("ok", JsonPrimitive(false))
                    put("error", JsonPrimitive("안경이 연결되어 있지 않습니다."))
                }
            } else if (sessionState == SessionState.LiveVision && rtspStreamingActive) {
                // The camera belongs to the RTSP stream now: a BLE snapshot is refused (busy=20) and
                // would only time out. Answer with the freshest stream frame instead.
                val requestedAt = SystemClock.elapsedRealtime()
                var frame = lastRtspFrame?.takeIf { requestedAt - lastRtspFrameAtMs <= RTSP_SNAPSHOT_MAX_AGE_MS }
                if (frame == null) {
                    withTimeoutOrNull(RTSP_SNAPSHOT_WAIT_MS) {
                        while (lastRtspFrameAtMs < requestedAt) delay(100L)
                    }
                    frame = lastRtspFrame?.takeIf { lastRtspFrameAtMs >= requestedAt }
                }
                if (frame != null) {
                    val slot = currentCoroutineContext()[ToolImageSlot]
                    if (snapshotInToolResponse() && slot != null) slot.image = frame else liveProvider.sendImageJpeg(frame)
                    buildJsonObject {
                        put("ok", JsonPrimitive(true))
                        put("bytes", JsonPrimitive(frame.size))
                        put("message", JsonPrimitive("연속 시야가 켜져 있어 실시간 영상의 최신 프레임을 다시 보냈습니다. 지금 들어온 이미지를 보고 사용자 질문에 바로 답하세요."))
                    }
                } else {
                    buildJsonObject {
                        put("ok", JsonPrimitive(false))
                        put("error", JsonPrimitive("연속 시야가 연결 중이라 아직 영상 프레임이 없습니다. 몇 초 뒤 영상이 들어오면 그 장면으로 답하세요."))
                    }
                }
            } else if (sessionState == SessionState.LiveVision && bleVisionLoopJob?.isActive == true) {
                // The snapshot loop owns the camera: ask it for a frame now instead of racing it.
                val request = CompletableDeferred<ByteArray>()
                visionFrameRequest = request
                val frame = withTimeoutOrNull(8_500L) { runCatching { request.await() }.getOrNull() }
                if (visionFrameRequest === request) visionFrameRequest = null
                if (frame != null) {
                    if (snapshotInToolResponse()) currentCoroutineContext()[ToolImageSlot]?.image = frame
                    buildJsonObject {
                        put("ok", JsonPrimitive(true))
                        put("bytes", JsonPrimitive(frame.size))
                        put("message", JsonPrimitive("연속 시야의 방금 찍은 새 프레임입니다. 이 이미지를 보고 사용자 질문에 바로 답하세요."))
                    }
                } else {
                    buildJsonObject {
                        put("ok", JsonPrimitive(false))
                        put("error", JsonPrimitive("새 프레임 수신 시간 초과 — 잠시 후 다음 프레임이 들어오면 그 장면으로 답하세요."))
                    }
                }
            } else if (sessionState == SessionState.LiveVision) {
                // RTSP is still connecting: the camera is already reserved for the stream.
                buildJsonObject {
                    put("ok", JsonPrimitive(false))
                    put("error", JsonPrimitive("연속 시야가 연결 중이라 아직 영상 프레임이 없습니다. 몇 초 뒤 영상이 들어오면 그 장면으로 답하세요."))
                }
            } else if (pendingToolSnapshot != null) {
                buildJsonObject {
                    put("ok", JsonPrimitive(false))
                    put("error", JsonPrimitive("이미 촬영 중입니다. 그 사진이 도착하면 답하세요."))
                }
            } else if (recentButtonSnapshotBytes != null &&
                System.currentTimeMillis() - recentButtonSnapshotAtMs in 0 until BUTTON_SNAPSHOT_CACHE_MS
            ) {
                // User just double-pressed the temple for `CAPTURE_SNAPSHOT_AND_ASK` and spoke their
                // question. Hand over that fresh JPEG in the tool response instead of shooting again.
                val cached = recentButtonSnapshotBytes!!
                val ageMs = System.currentTimeMillis() - recentButtonSnapshotAtMs
                recentButtonSnapshotBytes = null
                recentButtonSnapshotAtMs = 0L
                lastToolSnapshotAtMs = System.currentTimeMillis()
                Log.i(TAG, "capture_snapshot reusing button snapshot (${cached.size}B, age=${ageMs}ms) — skipping redundant shutter")
                val slot = currentCoroutineContext()[ToolImageSlot]
                if (snapshotInToolResponse() && slot != null) {
                    slot.image = cached
                } else {
                    liveProvider.sendImageJpeg(cached)
                }
                buildJsonObject {
                    put("ok", JsonPrimitive(true))
                    put("bytes", JsonPrimitive(cached.size))
                    put("message", JsonPrimitive("사용자가 방금 안경 버튼으로 촬영한 사진입니다. 다시 촬영하지 않았으니 이 이미지를 보고 질문에 바로 답하세요."))
                }
            } else if (System.currentTimeMillis() - lastToolSnapshotAtMs in 0 until SNAPSHOT_REPEAT_GUARD_MS &&
                lastUserInputAtMs <= lastToolSnapshotAtMs
            ) {
                // The model sometimes fires a second capture for the same question (the user has said
                // nothing since the photo was delivered): one shutter is enough.
                Log.i(TAG, "capture_snapshot repeated ${System.currentTimeMillis() - lastToolSnapshotAtMs}ms after the last photo — not shooting again")
                buildJsonObject {
                    put("ok", JsonPrimitive(true))
                    put("message", JsonPrimitive("방금 촬영해 전달한 사진이 이 질문의 사진입니다. 다시 촬영하지 않았으니 그 사진으로 답하세요."))
                }
            } else {
                val deferred = CompletableDeferred<ByteArray>()
                pendingToolSnapshot = deferred
                retriedSnapAfterBusy7 = false
                snapshotCaptureRetried = false
                try {
                    pauseContinuousMicForCamera()
                    boostBleLinkForSnapshot()
                    bleClient.sendFrame(GlassesCommands.captureSnapshot())
                    val jpeg = withTimeoutOrNull(SNAPSHOT_TOOL_WAIT_MS) { deferred.await() }
                    if (pendingToolSnapshot === deferred) pendingToolSnapshot = null
                    if (jpeg == null) {
                        Log.w(
                            TAG,
                            "capture_snapshot TIMEOUT after ${SNAPSHOT_TOOL_WAIT_MS}ms: " +
                                "received=${snapshotAssembler.receivedChunks}/${snapshotAssembler.expectedChunks}, " +
                                "missing=${snapshotAssembler.missingIndices().take(5)}, " +
                                "crcErrors=${bleClient.reassemblerCrcErrors}, " +
                                "fastMode=$snapshotFastMode"
                        )
                        // Whatever still arrives belongs to nobody: drop its chunks and its capture-done.
                        snapshotTransferUntilMs = 0L
                        orphanSnapshotUntilMs = System.currentTimeMillis() + ORPHAN_SNAPSHOT_WINDOW_MS
                    }
                    if (jpeg != null && jpeg.isNotEmpty()) {
                        lastToolSnapshotAtMs = System.currentTimeMillis()
                        // The tool response makes the model speak at once, so the picture has to be
                        // in its context first: a realtime frame sent just ahead of the response was
                        // still missing when the answer started ("아무것도 안 보여요", then a second,
                        // correct answer once the frame had been taken in).
                        // Measured on gemini-4-live: with the JPEG inside the function response the
                        // first answer already describes it, and no second answer follows.
                        when (prefs.snapshotDelivery) {
                            "client_content" -> liveProvider.sendImageContent(jpeg)
                            "realtime" -> liveProvider.sendImageJpeg(jpeg)
                            "realtime_delay" -> {
                                liveProvider.sendImageJpeg(jpeg)
                                delay(SNAPSHOT_FRAME_SETTLE_MS)
                            }
                            else -> {
                                val slot = currentCoroutineContext()[ToolImageSlot]
                                if (slot != null) slot.image = jpeg else liveProvider.sendImageJpeg(jpeg)
                            }
                        }
                        buildJsonObject {
                            put("ok", JsonPrimitive(true))
                            put("bytes", JsonPrimitive(jpeg.size))
                            put("message", JsonPrimitive("안경 카메라로 방금 촬영한 1인칭 사진입니다. 이 사진을 보고 바로 답하세요. 이 사진은 촬영 순간의 장면이니, 사용자가 나중에 눈앞의 것을 다시 물으면 그때 새로 촬영하세요."))
                        }
                    } else {
                        val reason = if (jpeg == null) "사진을 받지 못했습니다(시간 초과)." else "안경 카메라가 촬영에 실패했습니다."
                        buildJsonObject {
                            put("ok", JsonPrimitive(false))
                            put("error", JsonPrimitive("$reason 이 도구를 다시 호출하지 말고, 잠시 후 다시 말해 달라고 한 문장으로만 안내하세요."))
                        }
                    }
                } finally {
                    if (pendingToolSnapshot === deferred) pendingToolSnapshot = null
                    resumeContinuousMicAfterCamera()
                }
            }
        }

        "keep_snapshot" -> {
            // Only a photo taken in this conversation counts: never fall back to some older file.
            val src = (turnSnapshotPath ?: lastSessionSnapshotPath)?.let(::File)?.takeIf { it.exists() }
            val kept = src != null && withContext(Dispatchers.IO) { copySnapshotToGallery(src) }
            buildJsonObject {
                put("ok", JsonPrimitive(kept))
                if (kept) {
                    put("message", JsonPrimitive("방금 사진을 휴대폰 갤러리의 OpenLens 앨범에 보관했습니다. 자동 삭제되지 않습니다."))
                } else {
                    put("error", JsonPrimitive(if (src == null) "이번 대화에서 찍은 스냅샷이 없습니다. 먼저 사진을 찍은 뒤 보관하세요." else "갤러리에 저장하지 못했습니다."))
                }
            }
        }

        "take_photo" -> {
            if (bleClient.connectionState.value != BleConnectionState.READY) {
                buildJsonObject {
                    put("ok", JsonPrimitive(false))
                    put("error", JsonPrimitive("안경이 연결되어 있지 않습니다."))
                }
            } else if (sessionState == SessionState.LiveVision) {
                // RTSP refuses every camera command (busy=20), and the snapshot loop owns the camera.
                buildJsonObject {
                    put("ok", JsonPrimitive(false))
                    put("error", JsonPrimitive("연속 시야 중에는 사진을 저장할 수 없습니다. 연속 시야를 끈 뒤 다시 시도하세요."))
                }
            } else {
                try {
                    pauseContinuousMicForCamera()
                    bleClient.sendFrame(GlassesCommands.takePhoto())
                    delay(1_200L)
                    bleClient.sendFrame(GlassesCommands.mediaCountQuery())
                    buildJsonObject {
                        put("ok", JsonPrimitive(true))
                        put("message", JsonPrimitive("안경 카메라로 고화질 사진을 촬영했습니다."))
                    }
                } finally {
                    resumeContinuousMicAfterCamera()
                }
            }
        }

        "start_live_vision" -> {
            val alreadyOn = sessionState == SessionState.LiveVision
            if (!alreadyOn) {
                firstLiveVisionFramePending = true
                dispatchTrigger(TriggerInput.WatchToggleVision)
            }
            buildJsonObject {
                put("ok", JsonPrimitive(true))
                put(
                    "message",
                    JsonPrimitive(
                        if (alreadyOn) {
                            "실시간 안경 카메라가 이미 켜져 있습니다. 지금 들어오는 영상 프레임을 보고 답하세요."
                        } else {
                            "안경 Wi-Fi Direct 실시간 카메라를 켜고 있습니다 (약 2-4초 후 첫 영상 프레임이 도착합니다). 아직 영상이 도착하기 전에는 장면을 추측하지 말고 '안경 카메라 켜고 있어요' 정도로만 짧게 안내하세요."
                        }
                    )
                )
            }
        }

        "stop_live_vision" -> {
            if (sessionState == SessionState.LiveVision) {
                dispatchTrigger(TriggerInput.WatchToggleVision)
            }
            buildJsonObject {
                put("ok", JsonPrimitive(true))
                put("message", JsonPrimitive("연속 시야 모드를 종료했습니다."))
            }
        }

        "end_conversation" -> {
            val stopGen = liveSessionGen
            scope.launch {
                // Give the model ~2.4s to finish a short goodbye before closing the session.
                delay(2_400L)
                if (liveSessionGen == stopGen && sessionState != SessionState.Idle) {
                    dispatchTrigger(TriggerInput.AiButtonSingle)
                }
            }
            buildJsonObject {
                put("ok", JsonPrimitive(true))
                put("message", JsonPrimitive("대화를 곧 종료합니다. '네, 필요할 때 또 불러 주세요'처럼 아주 짧게 한 마디만 인사하세요."))
            }
        }

        "start_video" -> {
            if (bleClient.connectionState.value != BleConnectionState.READY) {
                buildJsonObject {
                    put("ok", JsonPrimitive(false))
                    put("error", JsonPrimitive("안경이 연결되어 있지 않습니다."))
                }
            } else {
                pauseContinuousMicForCamera()
                bleClient.sendFrame(GlassesCommands.toggleVideoRecording())
                delay(500L)
                pausedMicForCamera = false
                buildJsonObject {
                    put("ok", JsonPrimitive(true))
                    put("message", JsonPrimitive("안경 동영상 녹화를 시작(또는 전환)했습니다."))
                }
            }
        }

        else -> buildJsonObject {
            put("ok", JsonPrimitive(false))
            put("error", JsonPrimitive("Unsupported glasses tool: $toolName"))
        }
    }

    private suspend fun askAboutExistingSnapshot(path: String) {
        val file = File(path)
        if (!file.exists()) return
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return
        if (sessionState == SessionState.Idle) {
            dispatchTrigger(TriggerInput.AiButtonSingle)
        }
        liveConnectJob?.join()
        if (liveProvider.isConnected) {
            turnSnapshotPath = file.absolutePath
            liveProvider.sendImageJpeg(bytes)
            liveProvider.sendTextPrompt("방금 첨부한 사진에 대해 간단히 설명하고, 추가 질문이 있으면 답해줘.")
            SessionStateHolder.update { it.copy(statusLine = "기록 사진을 첨부해 질문 중...") }
        }
    }

    private suspend fun continueExistingSession(sessionId: String) {
        if (sessionState != SessionState.Idle) {
            stopRealtimeInternal(sendBleEnd = true)
            delay(250L)
        }
        loadConversation(sessionId)
        dispatchTrigger(TriggerInput.AiButtonSingle)
    }

    /** Makes [sessionId] the current conversation, so the next session start continues it. */
    private fun loadConversation(sessionId: String) {
        val history = timelineDb.listBySession(sessionId)
        currentSessionId = sessionId
        sessionTurns.clear()
        history.forEach { e ->
            sessionTurns.add(
                LiveChatTurn(
                    id = "db_${e.id}",
                    userText = e.userText,
                    assistantText = e.assistantText,
                    snapshotPath = e.snapshotPath,
                    toolBadges = e.toolBadges,
                )
            )
        }
        val recentLines = history.takeLast(10).mapNotNull { e ->
            val parts = mutableListOf<String>()
            if (e.userText.isNotBlank()) parts.add("User: ${e.userText.take(220)}")
            if (e.assistantText.isNotBlank()) parts.add("Assistant: ${e.assistantText.take(280)}")
            parts.takeIf { it.isNotEmpty() }?.joinToString("\n")
        }.joinToString("\n")
        pendingResumeContext = recentLines.ifBlank { null }
        SessionStateHolder.update {
            it.copy(
                currentSessionId = sessionId,
                currentSessionTurns = sessionTurns.toList(),
                lastUserTranscript = "",
                lastAssistantTranscript = "",
                lastSnapshotInfo = null,
            )
        }
    }

    private fun startHeartbeatLoop() {
        heartbeatJob?.cancel()
        val micWatchdog = MicStreamWatchdog()
        heartbeatJob = scope.launch {
            while (isActive && sessionState != SessionState.Idle) {
                delay(2_000L)
                if (bleClient.connectionState.value == BleConnectionState.READY) {
                    bleClient.sendFrame(GlassesCommands.heartbeat())
                    val now = System.currentTimeMillis()
                    val stalled = lastBleActivityMs > 0L &&
                        now - lastBleActivityMs > BLE_STALL_RECONNECT_MS &&
                        now - lastBleStallReconnectMs > BLE_STALL_RECONNECT_COOLDOWN_MS &&
                        now > snapshotTransferUntilMs &&
                        mediaSyncJob?.isActive != true
                    if (stalled) {
                        startLinkRecovery("no BLE data for ${now - lastBleActivityMs}ms")
                    } else if (now - lastBleActivityMs < BLE_LINK_SILENT_MS) {
                        // With heartbeats unanswered too, the link is the problem, not the microphone:
                        // giving up on the microphone here would end the session before the reconnect.
                        checkGlassesMic(micWatchdog)
                    }
                }
            }
        }
    }

    /** Downloads photos, videos, and audio files from the glasses over Wi-Fi Direct P2P into Gallery. */
    private suspend fun syncGlassesMedia() {
        if (mediaSyncJob?.isActive == true) {
            Log.i(TAG, "Media sync already running")
            return
        }
        if (bleClient.connectionState.value != BleConnectionState.READY) {
            SessionStateHolder.update {
                it.copy(mediaSyncProgress = MediaSyncProgress(running = false, phase = "안경이 연결되어 있지 않습니다"))
            }
            return
        }
        if (sessionState == SessionState.LiveVision) {
            SessionStateHolder.update {
                it.copy(mediaSyncProgress = MediaSyncProgress(running = false, phase = "연속 시야를 먼저 종료해 주세요"))
            }
            return
        }
        mediaSyncJob = scope.launch {
            if (sessionState != SessionState.Idle) {
                stopRealtimeInternal(sendBleEnd = true)
                delay(300L)
            }
            SessionStateHolder.update {
                it.copy(mediaSyncProgress = MediaSyncProgress(running = true, phase = "안경 Wi-Fi 미디어 전송 모드 시작 중..."))
            }
            try {
                lastRtspUrl = null
                bleClient.sendFrame(GlassesCommands.startMediaTransferP2p())

                val p2pResult = rtspP2pConnector.connectToGlasses(
                    deviceName = activeName.ifBlank { prefs.savedDeviceName },
                    deviceMac = activeMac.ifBlank { prefs.savedDeviceMac },
                    timeoutMs = 20_000L,
                )
                if (p2pResult == null) {
                    SessionStateHolder.update {
                        it.copy(mediaSyncProgress = MediaSyncProgress(running = false, phase = "안경 Wi-Fi Direct 연결 시간 초과 — 다시 시도해 주세요"))
                    }
                    return@launch
                }

                val rtspUrl = resolveP2pRtspUrl(p2pResult.isGroupOwner, p2pResult.groupOwnerIp)
                val ip = android.net.Uri.parse(rtspUrl).host ?: "192.168.49.49"
                Log.i(TAG, "Media sync P2P connected (go=${p2pResult.isGroupOwner}, goIp=${p2pResult.groupOwnerIp}) -> HTTP host=$ip")

                val result = mediaSyncManager.downloadAllFromServer(ip) { prog ->
                    SessionStateHolder.update { it.copy(mediaSyncProgress = prog) }
                }
                Log.i(TAG, "Media sync finished: ${result.phase}")
            } catch (e: Exception) {
                Log.w(TAG, "Media sync error: ${e.message}", e)
                SessionStateHolder.update {
                    it.copy(mediaSyncProgress = MediaSyncProgress(running = false, phase = "가져오기 오류: ${e.message ?: "알 수 없음"}"))
                }
            } finally {
                runCatching { bleClient.sendFrame(GlassesCommands.stopMediaTransfer()) }
                delay(250L)
                runCatching { rtspP2pConnector.disconnect() }
                if (bleClient.connectionState.value == BleConnectionState.READY) {
                    runCatching { bleClient.sendFrame(GlassesCommands.mediaCountQuery()) }
                }
                refreshLocalStoresInUi()
            }
        }
    }

    private fun resetSilenceTimer() {
        silenceTimerJob?.cancel()
        silenceTimerJob = scope.launch {
            delay(SILENCE_TIMEOUT_MS)
            if (sessionState == SessionState.Listening && lastInteractionStatus != "IN_PROGRESS") {
                dispatchTrigger(TriggerInput.SilenceTimeout)
            }
        }
    }

    private fun startPlaybackLoop() {
        playbackJob?.cancel()
        playbackJob = scope.launch(Dispatchers.IO) {
            for (chunk in playbackQueue) {
                pcmPlayer.write(chunk)
            }
        }
    }

    private fun drainPlaybackQueue() {
        while (playbackQueue.tryReceive().isSuccess) {
            // discard queued audio frames for instant barge-in
        }
    }

    private fun flushTurnToTimeline() {
        val user = turnUserBuf.toString().trim()
        val assistant = turnAssistantBuf.toString().trim()
        val snap = turnSnapshotPath
        val badges = turnToolBadges.distinct()

        turnUserBuf.clear()
        turnAssistantBuf.clear()
        turnToolBadges.clear()
        turnSnapshotPath = null

        if (user.isEmpty() && assistant.isEmpty() && snap == null) return
        sessionResume.onTurn()

        val sid = currentSessionId.ifBlank { "sess_${System.currentTimeMillis()}".also { currentSessionId = it } }
        val mode = when {
            sessionState == SessionState.Translating -> "translate"
            snap != null -> "snapshot"
            else -> "live"
        }
        val rowId = timelineDb.insert(
            TimelineEntry(
                sessionId = sid,
                timestampMs = System.currentTimeMillis(),
                mode = mode,
                userText = user,
                assistantText = assistant,
                snapshotPath = snap,
                toolBadges = badges,
            )
        )
        sessionTurns.add(
            LiveChatTurn(
                id = "t_$rowId",
                userText = user,
                assistantText = assistant,
                snapshotPath = snap,
                toolBadges = badges,
            )
        )
        SessionStateHolder.update {
            it.copy(
                currentSessionId = sid,
                currentSessionTurns = sessionTurns.toList(),
                lastUserTranscript = "",
                lastAssistantTranscript = "",
            )
        }
        refreshLocalStoresInUi()
    }

    private fun saveSnapshotJpeg(bytes: ByteArray): File = snapshotStore.saveSnapshotJpeg(bytes)

    /** Whether a tool snapshot travels inside the function response (the default) or as a realtime frame. */
    private fun snapshotInToolResponse(): Boolean =
        prefs.snapshotDelivery !in setOf("client_content", "realtime", "realtime_delay")

    /** Copies [src] into the shared gallery (Pictures/OpenLens), out of reach of the retention sweep. */
    private fun copySnapshotToGallery(src: File): Boolean =
        snapshotStore.copySnapshotToGallery(src) != null

    /**
     * Deletes plain snapshots older than the retention period. Snapshots saved as a note, and copies
     * kept in the gallery, are not touched.
     */
    private fun pruneOldSnapshots() {
        val days = prefs.snapshotRetentionDays
        if (days <= 0) return
        scope.launch(Dispatchers.IO) {
            val notes = runCatching { timelineDb.noteSnapshotPaths() }.getOrNull() ?: return@launch
            val removed = snapshotStore.pruneOldSnapshots(days, notes)
            if (removed > 0) refreshLocalStoresInUi()
        }
    }

    private fun refreshLocalStoresInUi() {
        val snaps = snapshotStore.listSnapshots()
        val gallery = snapshotStore.listGalleryMedia()
        SessionStateHolder.update {
            it.copy(
                timelineEntries = timelineDb.listRecent(),
                timelineSessions = timelineDb.listSessions(),
                snapshotFiles = snaps,
                galleryMedia = gallery,
            )
        }
    }

    private fun currentRemapConfig(): ButtonRemapConfig = ButtonRemapConfig(
        aiSingleIdle = parseRemap(prefs.remapAiSingleIdle, RemapAction.START_VOICE_LIVE),
        aiSingleActive = parseRemap(prefs.remapAiSingleActive, RemapAction.STOP_SESSION),
        aiDouble = parseRemap(prefs.remapAiDouble, RemapAction.CAPTURE_SNAPSHOT_AND_ASK),
        wakeWord = parseRemap(prefs.remapWakeWord, RemapAction.START_VOICE_LIVE),
        quietMode = prefs.quietMode,
    )

    private fun parseRemap(name: String, fallback: RemapAction): RemapAction =
        RemapAction.entries.firstOrNull { it.name == name } ?: fallback

    private fun syncSessionUiFlags(state: SessionState) {
        val active = state != SessionState.Idle
        SessionStateHolder.update {
            it.copy(
                isActive = active,
                isTranslateMode = state == SessionState.Translating,
                isLiveVisionOn = state == SessionState.LiveVision,
                statusLine = when (state) {
                    SessionState.Idle -> if (it.connected) getString(R.string.svc_ready) else it.statusLine
                    SessionState.Listening -> getString(R.string.svc_listening)
                    SessionState.Speaking -> getString(R.string.svc_speaking)
                    SessionState.Translating -> getString(R.string.svc_translating)
                    SessionState.LiveVision -> getString(R.string.svc_live_vision_streaming)
                }
            )
        }
    }

    private fun mapCue(name: String): SoundCue = when (name) {
        Cues.START -> SoundCue.LISTENING_START
        Cues.STOP -> SoundCue.SESSION_END
        Cues.TRANSLATE_ON -> SoundCue.TRANSLATE_MODE
        else -> SoundCue.SNAPSHOT_CAPTURED
    }

    private fun toolBadgeLabel(name: String): String = when (name) {
        "capture_snapshot", "take_photo" -> "시각 스냅샷"
        "keep_snapshot" -> "갤러리 보관"
        "start_live_vision", "stop_live_vision" -> "연속 시야"
        "web_search" -> "웹 검색"
        "start_navigation" -> "길안내"
        "save_note" -> "메모 저장"
        "add_calendar_event" -> "일정 추가"
        "end_conversation" -> "대화 종료"
        "set_timer" -> "타이머"
        "set_alarm" -> "알람"
        "control_media" -> "미디어 제어"
        "adjust_volume" -> "볼륨 조절"
        "toggle_flashlight" -> "손전등"
        "open_app" -> "앱 실행"
        "make_call" -> "전화"
        "send_sms" -> "문자"
        "get_device_status" -> "기기 상태"
        else -> name
    }

    private fun pcmPeak16(pcm: ByteArray): Int {
        var peak = 0
        var i = 0
        while (i + 1 < pcm.size) {
            val v = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
            val a = if (v < 0) -v else v
            if (a > peak) peak = a
            i += 2
        }
        return peak
    }

    private fun appendTranscript(buf: StringBuilder, piece: String) {
        if (buf.isNotEmpty() && !buf.endsWith(" ") && !piece.startsWith(" ")) {
            buf.append(' ')
        }
        buf.append(piece.trim())
    }

    private fun disconnectAndStop(status: String) {
        linkRecovery.cancel()
        wasEverConnected = false
        stopRealtimeInternal(sendBleEnd = false)
        bleClient.stopScan()
        bleClient.disconnect()
        rtspP2pConnector.disconnect()
        rtspBinder.disconnect()
        SessionStateHolder.update {
            it.copy(
                connected = false,
                connecting = false,
                isActive = false,
                isLiveVisionOn = false,
                isScanning = false,
                statusLine = status,
            )
        }
        stopServiceCleanly()
    }

    private fun stopServiceCleanly(status: String? = null) {
        if (status != null) {
            SessionStateHolder.update { it.copy(statusLine = status) }
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        // Retire the older IMPORTANCE_LOW channel so existing installs switch to the minimal channel
        // (Android ignores programmatic importance downgrades on an already-created channel).
        runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_ID) }
        val ch = NotificationChannel(
            CHANNEL_ID,
            "OpenLens 안경 연결 (최소화)",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "안경이 연결된 동안 백그라운드 동작을 유지합니다. 이 알림을 꺼도 자동 연결과 AI 대화는 정상 작동합니다."
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        nm.createNotificationChannel(ch)
    }

    /**
     * Asks for the `microphone` foreground-service type when the service does not hold it yet
     * (it was started from the background). See [MicGrantActivity].
     */
    private fun requestMicrophoneGrant() {
        if (fgsMicrophoneType || Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !localMic.hasPermission()) return
        runCatching {
            startActivity(
                Intent(this, MicGrantActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
            Log.i(TAG, "Requested the microphone type through MicGrantActivity")
        }.onFailure { Log.w(TAG, "MicGrantActivity could not be started: ${it.message}") }
    }

    /** Session texts ("listening...") must not outlive the session in the ongoing notification. */
    private fun clearSessionNotification() {
        if (!notificationShowsSession) return
        notificationShowsSession = false
        val notif = buildNotification(getString(R.string.svc_ready_short))
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notif) }
    }

    private fun ensureForeground(contentText: String) {
        notificationShowsSession = sessionState != SessionState.Idle
        val notif = buildNotification(contentText)

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        // The phone microphone (live vision) only delivers audio with the screen off or the app in
        // the background while this service also holds the `microphone` type. The system grants
        // that type only when the service was (re)started while the app was visible; a start from
        // the background (glasses appearing) is refused, and then the service runs without it until
        // the app is opened once.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && localMic.hasPermission()) {
            val withMic = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            val granted = runCatching { ServiceCompat.startForeground(this, NOTIF_ID, notif, withMic) }.isSuccess
            if (granted) {
                if (!fgsMicrophoneType) Log.i(TAG, "Foreground service now holds the microphone type")
                fgsMicrophoneType = true
                return
            }
            if (fgsMicrophoneType) {
                // Keep the type we already hold; only the notification text changes.
                runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notif) }
                return
            }
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
        }.onFailure {
            Log.w(TAG, "startForeground failed: ${it.message}")
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("OpenLens")
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        private const val TAG = "GlassSessionService"
        private const val LEGACY_CHANNEL_ID = "openlens_session"
        const val CHANNEL_ID = "openlens_session_silent"
        private const val NOTIF_ID = 1001
        private const val SILENCE_TIMEOUT_MS = 60_000L
        /** How long a double-press `CAPTURE_SNAPSHOT_AND_ASK` photo is reused if Gemini calls `capture_snapshot`. */
        private const val BUTTON_SNAPSHOT_CACHE_MS = 12_000L
        /** Auto-reconnect GATT if an active session gets zero BLE replies for this long. */
        private const val BLE_STALL_RECONNECT_MS = 12_000L
        private const val BLE_STALL_RECONNECT_COOLDOWN_MS = 30_000L
        /** Pause between stopping the microphone / the camera Wi-Fi and opening the microphone again. */
        private const val RESUME_AFTER_STOP_MS = 500L
        private const val RESUME_AFTER_WIFI_MS = 2_500L
        /** Heartbeats are answered every 2 s; without any reply for this long the whole link is suspect. */
        private const val BLE_LINK_SILENT_MS = 5_000L
        private const val MAX_LIVE_AUTO_RECONNECTS = 1
        /** `0x0B` is acknowledged in 50-75 ms; a snapshot sent 176 ms after it was accepted on the device. */
        private const val MIC_STOP_SETTLE_MS = 150L
        /**
         * `0x41` busy modes that can keep the microphone closed for long (docs/protocol.md, section 7).
         * Snapshot (`0x06`) and RTSP shutdown (`0x14`) clear within about 2.5 s, so they are retried normally.
         */
        private val MIC_BLOCKING_MODES = setOf(0x01, 0x02, 0x04, 0x05, 0x08, 0x21)
        private const val RTSP_SNAPSHOT_MAX_AGE_MS = 2_500L
        /** How long a chunk transfer may run before its chunks count as strays. */
        private const val SNAPSHOT_TRANSFER_WINDOW_MS = 10_000L
        /** Longest silence between two chunks of a running transfer. */
        private const val SNAPSHOT_CHUNK_GAP_MS = 4_000L
        /** A chunk normally answers in 50-80 ms. */
        private const val SNAPSHOT_CHUNK_STALL_MS = 600L
        private const val SNAPSHOT_CHUNK_RETRIES = 5
        /** Pause before a failed capture is retried (the camera stays locked for under a second). */
        private const val SNAPSHOT_RETRY_DELAY_MS = 900L
        /** capture_snapshot waits this long: capture ~2.4 s + q=5 transfer ~6-12 s, with retry headroom. */
        private const val SNAPSHOT_TOOL_WAIT_MS = 25_000L
        /** Watchdog for button/UI one-off snapshots before forcibly clearing and reopening the mic. */
        private const val SNAPSHOT_WATCHDOG_MS = 18_000L
        /** A second capture_snapshot this soon after a delivered photo reuses that photo. */
        private const val SNAPSHOT_REPEAT_GUARD_MS = 4_000L
        /** "realtime_delay" delivery: pause between the realtime frame and the tool response. */
        private const val SNAPSHOT_FRAME_SETTLE_MS = 1_200L

        /** BLE vision loop frames: quality 4 is 640x480, about 28 KB, 1.9 s to transfer. */
        private const val VISION_LOOP_QUALITY = 4
        private const val VISION_GAP_IDLE_MS = 4_000L
        private const val VISION_GAP_WHILE_MODEL_TALKS_MS = 1_500L
        private const val VISION_GAP_MAX_MS = 12_000L
        private const val VISION_USER_QUIET_MS = 1_200L
        /** 16-bit peak above which a glasses-mic frame counts as speech (about -18 dBFS). */
        private const val USER_VOICE_PEAK = 4_000

        private const val ORPHAN_SNAPSHOT_WINDOW_MS = 4_000L

        private const val CLASSIC_AUTH_CHECK_MS = 800L
        private const val CLASSIC_DROP_CHECK_MS = 1_500L
        private const val CLASSIC_RECHECK_MS = 4_000L
        private const val CLASSIC_ENABLE_MIN_GAP_MS = 8_000L
        private const val CLASSIC_ENABLE_WINDOW_MS = 10 * 60_000L
        private const val CLASSIC_ENABLE_MAX = 3
        private const val RTSP_SNAPSHOT_WAIT_MS = 3_000L

        const val ACTION_CONNECT = "io.hyeok.openlens.action.CONNECT"
        const val ACTION_DISCONNECT = "io.hyeok.openlens.action.DISCONNECT"
        const val ACTION_STOP_IF_DEVICE = "io.hyeok.openlens.action.STOP_IF_DEVICE"
        const val ACTION_TOGGLE_SCAN = "io.hyeok.openlens.action.TOGGLE_SCAN"
        const val ACTION_AUTHENTICATE = "io.hyeok.openlens.action.AUTHENTICATE"
        const val ACTION_TOGGLE_SESSION = "io.hyeok.openlens.action.TOGGLE_SESSION"
        const val ACTION_SET_TRANSLATE = "io.hyeok.openlens.action.SET_TRANSLATE"
        const val ACTION_CAPTURE_SNAPSHOT = "io.hyeok.openlens.action.CAPTURE_SNAPSHOT"
        const val ACTION_TOGGLE_VISION = "io.hyeok.openlens.action.TOGGLE_VISION"
        const val ACTION_ASK_SNAPSHOT_FILE = "io.hyeok.openlens.action.ASK_SNAPSHOT_FILE"
        const val ACTION_CONTINUE_SESSION = "io.hyeok.openlens.action.CONTINUE_SESSION"
        const val ACTION_REFRESH_MEDIA = "io.hyeok.openlens.action.REFRESH_MEDIA"
        const val ACTION_SYNC_MEDIA = "io.hyeok.openlens.action.SYNC_MEDIA"
        const val ACTION_DELETE_MEDIA = "io.hyeok.openlens.action.DELETE_MEDIA"
        const val ACTION_SAVE_SNAPSHOT_TO_GALLERY = "io.hyeok.openlens.action.SAVE_SNAPSHOT_TO_GALLERY"
        const val ACTION_SET_WAKEWORD = "io.hyeok.openlens.action.SET_WAKEWORD"
        const val ACTION_REFRESH_CONFIG = "io.hyeok.openlens.action.REFRESH_CONFIG"
        const val ACTION_MIGRATE_USER_BIND = "io.hyeok.openlens.action.MIGRATE_USER_BIND"
        const val ACTION_DEBUG_BLE = "io.hyeok.openlens.action.DEBUG_BLE"
        const val ACTION_DEBUG_SAY = "io.hyeok.openlens.action.DEBUG_SAY"
        const val EXTRA_DEBUG_TEXT = "extra_debug_text"

        const val EXTRA_MAC = "extra_mac"
        const val EXTRA_BOOL = "extra_bool"
        const val EXTRA_PATH = "extra_path"
        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_OLD_BIND_ID = "extra_old_bind_id"
        const val EXTRA_DEBUG_HEX = "extra_debug_hex"
        const val EXTRA_DELETE_IDS = "extra_delete_ids"
        const val EXTRA_DELETE_PATHS = "extra_delete_paths"

        /** Lower start-of-speech sensitivity: fewer echo-triggered barge-ins, voice barge-in still works. */
        internal const val START_SENSITIVITY = "START_SENSITIVITY_LOW"

        fun startForDevice(context: Context, mac: String) {
            val intent = Intent(context, GlassSessionService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_MAC, mac.uppercase())
            }
            // From the background the system may refuse this start; that must not take the process down
            // (the next presence event or opening the app starts the service instead).
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Log.w(TAG, "Session service start refused: ${it.message}") }
        }

        fun stopIfDevice(context: Context, mac: String) {
            val intent = Intent(context, GlassSessionService::class.java).apply {
                action = ACTION_STOP_IF_DEVICE
                putExtra(EXTRA_MAC, mac.uppercase())
            }
            runCatching { context.startService(intent) }
        }

        fun hasAutoTicketProvider(): Boolean = runCatching {
            ServiceLoader.load(TicketProviderFactory::class.java).iterator().hasNext()
        }.getOrDefault(false)

        @SuppressLint("MissingPermission")
        fun bondedDevices(context: Context): List<ScannedGlass> {
            return runCatching {
                val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                bm?.adapter?.bondedDevices.orEmpty().mapNotNull { dev ->
                    val mac = dev.address ?: return@mapNotNull null
                    ScannedGlass(name = dev.name ?: mac, mac = mac, rssi = 0)
                }.sortedBy { it.name }
            }.getOrDefault(emptyList())
        }
    }
}
