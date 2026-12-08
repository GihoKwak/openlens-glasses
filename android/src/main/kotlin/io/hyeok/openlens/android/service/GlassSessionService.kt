package io.hyeok.openlens.android.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.hyeok.openlens.MainActivity
import io.hyeok.openlens.OpenLensApplication
import io.hyeok.openlens.R
import io.hyeok.openlens.android.audio.OpusBleDecoder
import io.hyeok.openlens.android.audio.PcmAudioPlayer
import io.hyeok.openlens.android.audio.SoundCue
import io.hyeok.openlens.android.audio.SoundCuePlayer
import io.hyeok.openlens.android.ble.BleConnectionState
import io.hyeok.openlens.android.ble.BleGlassesClient
import io.hyeok.openlens.android.ble.ScannedGlass
import io.hyeok.openlens.android.data.SecurePreferences
import io.hyeok.openlens.android.data.TimelineDatabase
import io.hyeok.openlens.android.data.TimelineEntry
import io.hyeok.openlens.android.network.RtspNetworkBinder
import io.hyeok.openlens.android.tools.PhoneActionExecutor
import io.hyeok.openlens.core.auth.AuthHandshakePlanner
import io.hyeok.openlens.core.auth.AuthOutcome
import io.hyeok.openlens.core.auth.ManualTicketProvider
import io.hyeok.openlens.core.protocol.GlassesCommands
import io.hyeok.openlens.core.protocol.GlassesEvent
import io.hyeok.openlens.core.protocol.SnapshotAssembler
import io.hyeok.openlens.core.protocol.VoiceState
import io.hyeok.openlens.core.realtime.OkHttpLiveProvider
import io.hyeok.openlens.core.realtime.RealtimeConfig
import io.hyeok.openlens.core.realtime.RealtimeEvent
import io.hyeok.openlens.core.realtime.ToolResponse
import io.hyeok.openlens.core.session.ButtonRemapConfig
import io.hyeok.openlens.core.session.Cues
import io.hyeok.openlens.core.session.RemapAction
import io.hyeok.openlens.core.session.SessionEffect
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File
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
    private lateinit var bleClient: BleGlassesClient
    private lateinit var liveProvider: OkHttpLiveProvider
    private lateinit var opusDecoder: OpusBleDecoder
    private lateinit var pcmPlayer: PcmAudioPlayer
    private lateinit var cuePlayer: SoundCuePlayer
    private lateinit var rtspBinder: RtspNetworkBinder
    private lateinit var phoneActions: PhoneActionExecutor
    private val snapshotAssembler = SnapshotAssembler()

    private val playbackQueue = Channel<ByteArray>(capacity = 256)
    private var playbackJob: Job? = null
    private var heartbeatJob: Job? = null
    private var silenceTimerJob: Job? = null
    private var liveConnectJob: Job? = null

    @Volatile private var sessionState: SessionState = SessionState.Idle
    @Volatile private var activeMac: String = ""
    @Volatile private var activeName: String = ""
    @Volatile private var wasEverConnected: Boolean = false
    @Volatile private var isScanning: Boolean = false
    @Volatile private var snapshotFastMode: Boolean = false
    @Volatile private var pendingSnapshot: PendingSnapshot? = null
    @Volatile private var pendingToolSnapshot: CompletableDeferred<ByteArray>? = null

    private val turnUserBuf = StringBuilder()
    private val turnAssistantBuf = StringBuilder()
    private val turnToolBadges = mutableListOf<String>()
    private var turnSnapshotPath: String? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as OpenLensApplication
        prefs = app.prefs
        timelineDb = app.timelineDb

        bleClient = BleGlassesClient(this, scope)
        val httpClient = OkHttpLiveProvider.defaultClient()
        liveProvider = OkHttpLiveProvider(client = httpClient)
        opusDecoder = OpusBleDecoder()
        pcmPlayer = PcmAudioPlayer().apply { quietMode = prefs.quietMode }
        cuePlayer = SoundCuePlayer().apply { quietMode = prefs.quietMode }
        rtspBinder = RtspNetworkBinder(this)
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
    }

    override fun onBind(intent: Intent?): IBinder? = null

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
                if (mac.isBlank() || activeMac.equals(mac, ignoreCase = true)) {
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
                scope.launch { runAuthHandshake() }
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

            ACTION_REFRESH_MEDIA -> {
                scope.launch {
                    if (bleClient.connectionState.value == BleConnectionState.READY) {
                        bleClient.sendFrame(GlassesCommands.mediaCountQuery())
                    }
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
        runCatching { bleClient.stopScan() }
        runCatching { bleClient.disconnect() }
        runCatching { liveProvider.disconnect() }
        runCatching { opusDecoder.stop() }
        runCatching { pcmPlayer.release() }
        runCatching { rtspBinder.disconnect() }
        playbackQueue.close()
        scope.cancel()
    }

    private fun connectToDevice(mac: String) {
        if (isScanning) {
            bleClient.stopScan()
            isScanning = false
        }
        activeMac = mac
        activeName = prefs.savedDeviceName.ifBlank { mac }
        wasEverConnected = false
        SessionStateHolder.update {
            it.copy(
                connecting = true,
                connected = false,
                isScanning = false,
                deviceMac = activeMac,
                deviceName = activeName,
                statusLine = "$activeName 연결 중..."
            )
        }
        ensureForeground("$activeName 연결 중...")
        bleClient.connect(mac, autoConnect = false)
    }

    private fun observeBleState() {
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
                                statusLine = "안경 연결됨 · AI 버튼 1회로 시작"
                            )
                        }
                        ensureForeground("안경 연결됨 · 대기 중")
                        onBleReady()
                    }
                    BleConnectionState.DISCONNECTED -> {
                        val shouldShutDown = wasEverConnected
                        stopRealtimeInternal(sendBleEnd = false)
                        rtspBinder.disconnect()
                        SessionStateHolder.update {
                            it.copy(
                                connected = false,
                                connecting = false,
                                isActive = false,
                                isLiveVisionOn = false,
                                statusLine = if (shouldShutDown) {
                                    "안경 연결 종료 · 대기 전력 0%"
                                } else {
                                    "안경이 켜지면 자동으로 연결됩니다"
                                }
                            )
                        }
                        if (shouldShutDown && !isScanning) {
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
        bleClient.sendFrame(GlassesCommands.wakeWordQuery())

        if (prefs.manualTicketJson.isNotBlank()) {
            delay(100)
            runAuthHandshake()
        } else {
            SessionStateHolder.update { it.copy(authStatusText = "티켓 미설정 (게이트 개방 시 바로 사용)") }
        }
    }

    private suspend fun runAuthHandshake() {
        val raw = prefs.manualTicketJson.trim()
        if (raw.isEmpty()) {
            SessionStateHolder.update { it.copy(authStatusText = "티켓 미설정") }
            return
        }
        val provider = runCatching { ManualTicketProvider.from(raw) }.getOrElse { e ->
            SessionStateHolder.update { it.copy(authStatusText = "티켓 형식 오류: ${e.message}") }
            return
        }
        SessionStateHolder.update { it.copy(authStatusText = "인증 중...") }
        val offsetSec = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000
        val planner = AuthHandshakePlanner(language = 0x0D, localOffsetSeconds = offsetSec, restoreLocalTime = true)
        val outcome = planner.execute(bleClient, provider) { System.currentTimeMillis() / 1000L }
        val text = when (outcome) {
            AuthOutcome.Passed -> "인증 완료 (Mode 2)"
            AuthOutcome.Rejected -> "인증 거부됨"
            AuthOutcome.NoTicket -> "티켓 없음"
            is AuthOutcome.Expired -> "티켓 만료됨"
            is AuthOutcome.Timeout -> "시간 초과 (${outcome.step.name})"
            is AuthOutcome.ProtocolError -> "프로토콜 오류 (${outcome.detail})"
        }
        Log.i(TAG, "Auth outcome: $outcome")
        SessionStateHolder.update { it.copy(authStatusText = text) }
    }

    private fun observeBleEvents() {
        scope.launch {
            bleClient.events.collect { event ->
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
                        val label = formatMediaCount(event.raw)
                        SessionStateHolder.update { it.copy(glassesMediaCountLabel = label) }
                    }

                    is GlassesEvent.VoiceInvoke -> {
                        if (event.startListening) {
                            dispatchTrigger(TriggerInput.AiButtonSingle)
                        }
                    }

                    GlassesEvent.DeviceVoiceEnded -> {
                        dispatchTrigger(TriggerInput.DeviceVoiceEnded)
                    }

                    is GlassesEvent.AiInterrupted -> {
                        dispatchTrigger(TriggerInput.DeviceInterrupted)
                    }

                    is GlassesEvent.AudioFrame -> {
                        if (sessionState != SessionState.Idle) {
                            resetSilenceTimer()
                            val pcm = opusDecoder.decodeFrame(event.opus)
                            if (pcm != null && pcm.isNotEmpty()) {
                                liveProvider.sendAudioPcm16k(pcm)
                            }
                        }
                    }

                    is GlassesEvent.SnapshotReady -> {
                        handleSnapshotReady(event.fastMode)
                    }

                    is GlassesEvent.ThumbnailChunk -> {
                        handleThumbnailChunk(event)
                    }

                    is GlassesEvent.SoftApStarted -> {
                        SessionStateHolder.update {
                            it.copy(statusLine = "연속 시야 SoftAP 연결 중 (${event.credentials.ssid})...")
                        }
                        scope.launch {
                            val net = rtspBinder.connectSoftAp(event.credentials)
                            SessionStateHolder.update {
                                it.copy(
                                    statusLine = if (net != null) {
                                        "연속 시야 SoftAP 연결됨 (${event.credentials.ssid})"
                                    } else {
                                        "SoftAP 연결 시간 초과 — 단발 스냅샷으로 계속 대화 가능"
                                    }
                                )
                            }
                        }
                    }

                    is GlassesEvent.WifiIp -> {
                        Log.i(TAG, "Glasses Wi-Fi IP ready: ${event.rtspUrl}")
                        SessionStateHolder.update { it.copy(statusLine = "RTSP 준비됨 (${event.rtspUrl})") }
                    }

                    else -> Unit
                }
            }
        }
    }

    private suspend fun handleSnapshotReady(fastMode: Boolean) {
        snapshotAssembler.reset()
        snapshotFastMode = fastMode

        // Physical AI button 2x triggers 0x73 [02] directly without prior app command
        if (pendingSnapshot == null && pendingToolSnapshot == null) {
            dispatchTrigger(TriggerInput.AiButtonDouble, alreadyCaptured = true)
        }

        if (fastMode) {
            bleClient.sendFrame(GlassesCommands.thumbnailStreamRequest())
        } else {
            bleClient.sendFrame(GlassesCommands.thumbnailChunkRequest(0))
        }
    }

    private suspend fun handleThumbnailChunk(chunk: GlassesEvent.ThumbnailChunk) {
        val assembled = snapshotAssembler.offer(chunk)
        if (assembled == null) {
            if (!snapshotFastMode) {
                val nextIdx = snapshotAssembler.missingIndices().firstOrNull() ?: (chunk.index + 1)
                bleClient.sendFrame(GlassesCommands.thumbnailChunkRequest(nextIdx))
            }
            return
        }

        val snapFile = saveSnapshotJpeg(assembled)
        val kb = (assembled.size / 1024).coerceAtLeast(1)
        Log.i(TAG, "BLE snapshot complete: ${assembled.size}B -> ${snapFile.name}")
        cuePlayer.play(SoundCue.SNAPSHOT_CAPTURED)
        refreshLocalStoresInUi()
        SessionStateHolder.update { it.copy(lastSnapshotInfo = "${kb} KB · 방금 촬영") }

        val toolWaiter = pendingToolSnapshot
        if (toolWaiter != null) {
            pendingToolSnapshot = null
            turnSnapshotPath = snapFile.absolutePath
            toolWaiter.complete(assembled)
            return
        }

        val req = pendingSnapshot
        pendingSnapshot = null

        if (req?.saveAsNote == true) {
            timelineDb.insert(
                TimelineEntry(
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
            return
        }

        turnSnapshotPath = snapFile.absolutePath
        liveConnectJob?.join()
        if (liveProvider.isConnected) {
            liveProvider.sendImageJpeg(assembled)
            req?.autoPrompt?.let { prompt ->
                liveProvider.sendTextPrompt(prompt)
            }
        }
    }

    private fun observeLiveEvents() {
        scope.launch {
            liveProvider.events.collect { ev ->
                when (ev) {
                    RealtimeEvent.SetupComplete -> {
                        val label = when (sessionState) {
                            SessionState.Translating -> "동시통역 중 · 상대방 음성을 듣고 있습니다"
                            SessionState.LiveVision -> "연속 시야 · 말씀하세요"
                            else -> "듣는 중 · 말씀하세요"
                        }
                        SessionStateHolder.update { it.copy(statusLine = label) }
                        ensureForeground(label)
                    }

                    is RealtimeEvent.ModelAudio -> {
                        if (sessionState == SessionState.Listening) {
                            dispatchTrigger(TriggerInput.ModelSpeechStarted)
                        }
                        if (!prefs.quietMode) {
                            playbackQueue.trySend(ev.data)
                        }
                    }

                    is RealtimeEvent.InputTranscription -> {
                        if (ev.text.isNotBlank()) {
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
                        drainPlaybackQueue()
                        pcmPlayer.interrupt()
                        dispatchTrigger(TriggerInput.ModelTurnComplete)
                    }

                    RealtimeEvent.TurnComplete -> {
                        flushTurnToTimeline()
                        dispatchTrigger(TriggerInput.ModelTurnComplete)
                    }

                    is RealtimeEvent.ToolCall -> {
                        scope.launch {
                            val responses = ev.calls.map { call ->
                                turnToolBadges.add(toolBadgeLabel(call.name))
                                val res = phoneActions.execute(call.name, call.args)
                                ToolResponse(id = call.id, name = call.name, response = res)
                            }
                            liveProvider.sendToolResponse(responses)
                            refreshLocalStoresInUi()
                        }
                    }

                    is RealtimeEvent.Error -> {
                        Log.w(TAG, "Realtime error: ${ev.message}", ev.cause)
                        cuePlayer.play(SoundCue.ERROR)
                        stopRealtimeInternal(sendBleEnd = true)
                        SessionStateHolder.update {
                            it.copy(
                                isActive = false,
                                statusLine = "AI 연결 오류: ${ev.message.take(60)}"
                            )
                        }
                    }

                    is RealtimeEvent.Closed -> {
                        if (sessionState != SessionState.Idle) {
                            stopRealtimeInternal(sendBleEnd = true)
                            SessionStateHolder.update {
                                it.copy(
                                    isActive = false,
                                    statusLine = "세션 종료 · AI 버튼 1회로 다시 시작"
                                )
                            }
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    private suspend fun dispatchTrigger(input: TriggerInput, alreadyCaptured: Boolean = false) {
        val transition = stateMutex.withLock {
            val cfg = currentRemapConfig()
            val t = SessionStateMachine.reduce(sessionState, input, cfg)
            sessionState = t.newState
            t
        }

        syncSessionUiFlags(transition.newState)

        for (effect in transition.effects) {
            when (effect) {
                is SessionEffect.SendBle -> {
                    bleClient.sendFrame(effect.frame)
                }

                is SessionEffect.StartRealtime -> {
                    startRealtimeInternal(effect.translateMode)
                }

                SessionEffect.StopRealtime -> {
                    stopRealtimeInternal(sendBleEnd = false)
                }

                SessionEffect.InterruptPlayback -> {
                    drainPlaybackQueue()
                    pcmPlayer.interrupt()
                }

                is SessionEffect.PlayCue -> {
                    cuePlayer.play(mapCue(effect.cueName))
                }

                is SessionEffect.CaptureSnapshot -> {
                    pendingSnapshot = PendingSnapshot(effect.autoPrompt, effect.saveAsNote)
                    if (!alreadyCaptured) {
                        bleClient.sendFrame(GlassesCommands.captureSnapshot())
                    }
                }

                SessionEffect.StartLiveVision -> {
                    SessionStateHolder.update {
                        it.copy(isLiveVisionOn = true, statusLine = "연속 시야(SoftAP RTSP) 시작 중...")
                    }
                    bleClient.sendFrame(GlassesCommands.startRtspSoftAp())
                }

                SessionEffect.StopLiveVision -> {
                    bleClient.sendFrame(GlassesCommands.stopWifi())
                    rtspBinder.disconnect()
                    SessionStateHolder.update { it.copy(isLiveVisionOn = false) }
                }

                SessionEffect.TriggerHaWebhook -> {
                    scope.launch {
                        val res = phoneActions.execute("trigger_ha_webhook", JsonObject(emptyMap()))
                        val ok = res["ok"]?.toString() == "true"
                        SessionStateHolder.update {
                            it.copy(statusLine = if (ok) "Home Assistant 웹훅 실행됨" else "HA 웹훅 실패 (설정 확인)")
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
                    it.copy(statusLine = "제어 탭에서 Gemini API 키를 먼저 입력하세요")
                }
            }
            return
        }

        pcmPlayer.quietMode = prefs.quietMode
        cuePlayer.quietMode = prefs.quietMode
        opusDecoder.start()
        pcmPlayer.start()
        startHeartbeatLoop()
        resetSilenceTimer()

        val config = RealtimeConfig(
            apiKey = apiKey,
            modelId = if (translateMode) prefs.translateModelId else prefs.liveModelId,
            systemInstruction = DEFAULT_SYSTEM_INSTRUCTION,
            voiceName = prefs.voiceName,
            translateMode = translateMode,
            translateTargetLang = prefs.translateTargetLang,
            enableTools = !translateMode,
            quietMode = prefs.quietMode,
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
        liveConnectJob = scope.launch {
            runCatching {
                liveProvider.connect(config)
            }.onFailure { err ->
                Log.e(TAG, "Live connect failed", err)
                cuePlayer.play(SoundCue.ERROR)
                stopRealtimeInternal(sendBleEnd = true)
                SessionStateHolder.update {
                    it.copy(
                        isActive = false,
                        statusLine = "연결 실패: ${err.message?.take(60) ?: "네트워크 오류"}"
                    )
                }
            }
        }
    }

    private fun stopRealtimeInternal(sendBleEnd: Boolean) {
        heartbeatJob?.cancel()
        heartbeatJob = null
        silenceTimerJob?.cancel()
        silenceTimerJob = null
        liveConnectJob?.cancel()
        liveConnectJob = null

        flushTurnToTimeline()
        liveProvider.disconnect()
        opusDecoder.stop()
        drainPlaybackQueue()
        pcmPlayer.interrupt()

        if (sendBleEnd) {
            scope.launch {
                stateMutex.withLock { sessionState = SessionState.Idle }
                bleClient.sendFrame(GlassesCommands.voiceState(VoiceState.END))
                syncSessionUiFlags(SessionState.Idle)
            }
        } else {
            syncSessionUiFlags(sessionState)
        }
    }

    private suspend fun handleGlassesTool(toolName: String, args: JsonObject): JsonObject = when (toolName) {
        "capture_snapshot", "take_photo" -> {
            if (bleClient.connectionState.value != BleConnectionState.READY) {
                buildJsonObject {
                    put("ok", JsonPrimitive(false))
                    put("error", JsonPrimitive("안경이 연결되어 있지 않습니다."))
                }
            } else {
                val deferred = CompletableDeferred<ByteArray>()
                pendingToolSnapshot = deferred
                bleClient.sendFrame(GlassesCommands.captureSnapshot())
                val jpeg = withTimeoutOrNull(8_500L) { deferred.await() }
                if (pendingToolSnapshot === deferred) pendingToolSnapshot = null
                if (jpeg != null) {
                    liveProvider.sendImageJpeg(jpeg)
                    buildJsonObject {
                        put("ok", JsonPrimitive(true))
                        put("bytes", JsonPrimitive(jpeg.size))
                        put("message", JsonPrimitive("안경 카메라 스냅샷을 전송했습니다."))
                    }
                } else {
                    buildJsonObject {
                        put("ok", JsonPrimitive(false))
                        put("error", JsonPrimitive("스냅샷 수신 시간 초과"))
                    }
                }
            }
        }

        "start_live_vision" -> {
            if (sessionState != SessionState.LiveVision) {
                dispatchTrigger(TriggerInput.WatchToggleVision)
            }
            buildJsonObject {
                put("ok", JsonPrimitive(true))
                put("message", JsonPrimitive("연속 시야(SoftAP RTSP) 모드를 시작했습니다."))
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

        "start_video" -> buildJsonObject {
            put("ok", JsonPrimitive(false))
            put("message", JsonPrimitive("동영상 녹화는 안경 앞 버튼 2회 누르기로 시작할 수 있습니다."))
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
            SessionStateHolder.update { it.copy(lastSnapshotInfo = "${bytes.size / 1024} KB · 기록 사진 질문") }
        }
    }

    private fun startHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && sessionState != SessionState.Idle) {
                delay(2_200L)
                if (bleClient.connectionState.value == BleConnectionState.READY) {
                    bleClient.sendFrame(GlassesCommands.heartbeat())
                }
            }
        }
    }

    private fun resetSilenceTimer() {
        silenceTimerJob?.cancel()
        silenceTimerJob = scope.launch {
            delay(SILENCE_TIMEOUT_MS)
            if (sessionState == SessionState.Listening) {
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

        val mode = when {
            sessionState == SessionState.Translating -> "translate"
            snap != null -> "snapshot"
            else -> "live"
        }
        timelineDb.insert(
            TimelineEntry(
                timestampMs = System.currentTimeMillis(),
                mode = mode,
                userText = user,
                assistantText = assistant,
                snapshotPath = snap,
                toolBadges = badges,
            )
        )
        refreshLocalStoresInUi()
    }

    private fun saveSnapshotJpeg(bytes: ByteArray): File {
        val dir = getExternalFilesDir("snapshots") ?: filesDir
        if (!dir.exists()) dir.mkdirs()
        val out = File(dir, "snap_${System.currentTimeMillis()}.jpg")
        out.writeBytes(bytes)
        return out
    }

    private fun refreshLocalStoresInUi() {
        val dir = getExternalFilesDir("snapshots") ?: filesDir
        val snaps = dir.listFiles { f -> f.extension.equals("jpg", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        SessionStateHolder.update {
            it.copy(
                timelineEntries = timelineDb.listRecent(),
                snapshotFiles = snaps,
            )
        }
    }

    private fun currentRemapConfig(): ButtonRemapConfig = ButtonRemapConfig(
        aiSingleIdle = parseRemap(prefs.remapAiSingleIdle, RemapAction.START_VOICE_LIVE),
        aiSingleActive = parseRemap(prefs.remapAiSingleActive, RemapAction.STOP_OR_INTERRUPT),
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
                    SessionState.Idle -> if (it.connected) "안경 연결됨 · AI 버튼 1회로 시작" else it.statusLine
                    SessionState.Listening -> "듣는 중 · 말씀하세요"
                    SessionState.Speaking -> "답변 중 · 말하거나 버튼 1회로 끊기"
                    SessionState.Translating -> "동시통역 실행 중"
                    SessionState.LiveVision -> "연속 시야(RTSP) 대화 중"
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
        "start_live_vision", "stop_live_vision" -> "연속 시야"
        "start_navigation" -> "길안내"
        "save_note" -> "메모 저장"
        "add_calendar_event" -> "일정 추가"
        "trigger_ha_webhook" -> "스마트홈"
        else -> name
    }

    private fun formatMediaCount(raw: ByteArray): String {
        if (raw.size >= 7) {
            val photos = (raw[1].toInt() and 0xFF) or ((raw[2].toInt() and 0xFF) shl 8)
            val videos = (raw[3].toInt() and 0xFF) or ((raw[4].toInt() and 0xFF) shl 8)
            val audios = (raw[5].toInt() and 0xFF) or ((raw[6].toInt() and 0xFF) shl 8)
            return "사진 ${photos} · 영상 ${videos} · 녹음 ${audios}"
        }
        return "조회 완료 (${raw.size}B)"
    }

    private fun appendTranscript(buf: StringBuilder, piece: String) {
        if (buf.isNotEmpty() && !buf.endsWith(" ") && !piece.startsWith(" ")) {
            buf.append(' ')
        }
        buf.append(piece.trim())
    }

    private fun disconnectAndStop(status: String) {
        wasEverConnected = false
        stopRealtimeInternal(sendBleEnd = false)
        bleClient.stopScan()
        bleClient.disconnect()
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
        val ch = NotificationChannel(
            CHANNEL_ID,
            "OpenLens 안경 연결",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "안경이 연결되어 있는 동안만 표시됩니다."
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun ensureForeground(contentText: String) {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("OpenLens")
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pi)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
        }.onFailure {
            Log.w(TAG, "startForeground failed: ${it.message}")
        }
    }

    companion object {
        private const val TAG = "GlassSessionService"
        private const val CHANNEL_ID = "openlens_session"
        private const val NOTIF_ID = 1001
        private const val SILENCE_TIMEOUT_MS = 60_000L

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
        const val ACTION_REFRESH_MEDIA = "io.hyeok.openlens.action.REFRESH_MEDIA"
        const val ACTION_SET_WAKEWORD = "io.hyeok.openlens.action.SET_WAKEWORD"
        const val ACTION_REFRESH_CONFIG = "io.hyeok.openlens.action.REFRESH_CONFIG"

        const val EXTRA_MAC = "extra_mac"
        const val EXTRA_BOOL = "extra_bool"
        const val EXTRA_PATH = "extra_path"

        private const val DEFAULT_SYSTEM_INSTRUCTION =
            "You are a concise, natural voice assistant running on open-ear smart glasses. " +
                "Reply in the user's language (default Korean) in 1-2 short spoken sentences without markdown or bullet points. " +
                "If the user asks about what they are looking at and no image was just sent, call capture_snapshot first. " +
                "If the user asks for continuous visual guidance, call start_live_vision."

        fun startForDevice(context: Context, mac: String) {
            val intent = Intent(context, GlassSessionService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_MAC, mac.uppercase())
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopIfDevice(context: Context, mac: String) {
            val intent = Intent(context, GlassSessionService::class.java).apply {
                action = ACTION_STOP_IF_DEVICE
                putExtra(EXTRA_MAC, mac.uppercase())
            }
            runCatching { context.startService(intent) }
        }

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
