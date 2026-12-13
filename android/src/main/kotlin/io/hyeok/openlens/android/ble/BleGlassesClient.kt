package io.hyeok.openlens.android.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import io.hyeok.openlens.BuildConfig
import io.hyeok.openlens.core.auth.AuthLink
import io.hyeok.openlens.core.protocol.BleFrame
import io.hyeok.openlens.core.protocol.BleFrameCodec
import io.hyeok.openlens.core.protocol.BleUuids
import io.hyeok.openlens.core.protocol.Cmd
import io.hyeok.openlens.core.protocol.FrameReassembler
import io.hyeok.openlens.core.protocol.GlassesEvent
import io.hyeok.openlens.core.protocol.GlassesEvents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

data class ScannedGlass(
    val name: String,
    val mac: String,
    val rssi: Int,
    /** True when the advertisement carried the OpenLens control service UUID. */
    val advertisesService: Boolean = false,
)

enum class BleConnectionState {
    DISCONNECTED,
    CONNECTING,
    READY,
}

/**
 * Clean-room Android BLE GATT transport for the OpenLens control channel.
 * Handles MTU negotiation (up to 517), 244B chunked WRITE_TYPE_NO_RESPONSE TX,
 * FrameReassembler RX, and AuthLink request/response exchanges.
 */
@SuppressLint("MissingPermission")
class BleGlassesClient(
    private val context: Context,
    private val scope: CoroutineScope,
) : AuthLink {

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager.adapter

    private val _connectionState = MutableStateFlow(BleConnectionState.DISCONNECTED)
    val connectionState: StateFlow<BleConnectionState> = _connectionState.asStateFlow()

    private val _events = MutableSharedFlow<GlassesEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<GlassesEvent> = _events.asSharedFlow()

    private val _frames = MutableSharedFlow<BleFrame>(extraBufferCapacity = 256)
    val frames: SharedFlow<BleFrame> = _frames.asSharedFlow()

    private val _scanned = MutableStateFlow<List<ScannedGlass>>(emptyList())
    val scannedDevices: StateFlow<List<ScannedGlass>> = _scanned.asStateFlow()

    private val reassemblerLock = Any()
    private val reassembler = FrameReassembler(verifyCrc = true)
    private val txMutex = Mutex()
    val reassemblerCrcErrors: Int get() = synchronized(reassemblerLock) { reassembler.crcErrors }

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var highThroughput = false
    @Volatile private var writeChr: BluetoothGattCharacteristic? = null
    @Volatile private var negotiatedMtu: Int = 23
    @Volatile private var pendingWriteAck: CompletableDeferred<Int>? = null
    @Volatile private var scanCallback: ScanCallback? = null

    fun startScan() {
        val scanner = adapter?.bluetoothLeScanner ?: return
        stopScan()
        _scanned.value = emptyList()

        val found = LinkedHashMap<String, ScannedGlass>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device ?: return
                val mac = dev.address ?: return
                val name = result.scanRecord?.deviceName ?: dev.name ?: "Smart Glasses"
                val ours = result.scanRecord?.serviceUuids?.any { it.uuid == SVC_UUID } == true
                found[mac] = ScannedGlass(name = name, mac = mac, rssi = result.rssi, advertisesService = ours)
                _scanned.value = found.values.sortedByDescending { it.rssi }
            }
        }
        scanCallback = cb

        // Scan for devices advertising the OpenLens control service OR general named BLE glasses
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(SVC_UUID))
            .build()
        runCatching { scanner.startScan(listOf(filter), settings, cb) }
            .onFailure {
                // Fallback to unfiltered scan if ROM restricts UUID filtering
                runCatching { scanner.startScan(null, settings, cb) }
            }
    }

    fun startBroadScan() {
        val scanner = adapter?.bluetoothLeScanner ?: return
        stopScan()
        _scanned.value = emptyList()
        val found = LinkedHashMap<String, ScannedGlass>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device ?: return
                val mac = dev.address ?: return
                val ours = result.scanRecord?.serviceUuids?.any { it.uuid == SVC_UUID } == true
                val name = result.scanRecord?.deviceName ?: dev.name
                // Nameless adverts are noise, unless they carry our service UUID.
                if (name.isNullOrBlank() && !ours) return
                found[mac] = ScannedGlass(
                    name = name.orEmpty(),
                    mac = mac,
                    rssi = result.rssi,
                    advertisesService = ours,
                )
                _scanned.value = found.values.sortedByDescending { it.rssi }
            }
        }
        scanCallback = cb
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        runCatching { scanner.startScan(null, settings, cb) }
    }

    fun stopScan() {
        val cb = scanCallback ?: return
        scanCallback = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(cb) }
    }

    /** Returns already bonded Bluetooth devices so paired glasses can be selected without scanning. */
    fun bondedDevices(): List<ScannedGlass> {
        val bonded = adapter?.bondedDevices ?: return emptyList()
        return bonded.mapNotNull { dev ->
            val mac = dev.address ?: return@mapNotNull null
            ScannedGlass(name = dev.name ?: mac, mac = mac, rssi = 0)
        }
    }

    /** MAC of the device this client is connecting/connected to, or null. */
    @Volatile var targetMac: String? = null
        private set

    /**
     * Asks for a short connection interval (and the 2M PHY) while bulk data such as a snapshot is
     * moving, and returns to the balanced, battery-friendly interval otherwise.
     */
    @SuppressLint("MissingPermission")
    fun setHighThroughput(enabled: Boolean) {
        val g = gatt ?: run {
            highThroughput = false
            return
        }
        // Every call is a connection-parameter update on air; never repeat one that is in effect.
        if (highThroughput == enabled) return
        // (The glasses refuse the 2M PHY with GATT_REQUEST_NOT_SUPPORTED, so it is not requested.)
        runCatching {
            val accepted = g.requestConnectionPriority(
                if (enabled) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_BALANCED
            )
            if (accepted) highThroughput = enabled
            Log.i(TAG, "Connection priority ${if (enabled) "HIGH" else "BALANCED"} requested (accepted=$accepted)")
        }.onFailure { Log.w(TAG, "setHighThroughput($enabled) failed: ${it.message}") }
    }

    /** Current Android Bluetooth bond state for [mac] (or the active device), or [BluetoothDevice.BOND_NONE]. */
    fun currentBondState(mac: String? = null): Int {
        val addr = mac ?: targetMac
        val dev = gatt?.device ?: addr?.let { adapter?.getRemoteDevice(it) } ?: return BluetoothDevice.BOND_NONE
        return runCatching { dev.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
    }

    /**
     * Requests a BLE LE-transport bond (`createBond(TRANSPORT_LE)`) on the target device.
     * On dual-mode glasses, LE-first bonding derives keys for both LE and Classic (CTKD).
     */
    fun requestLeBond(mac: String? = null): Boolean {
        val addr = mac ?: targetMac
        val dev = gatt?.device ?: addr?.let { adapter?.getRemoteDevice(it) } ?: return false
        return runCatching {
            val m = dev.javaClass.getDeclaredMethod("createBond", Int::class.javaPrimitiveType)
            m.isAccessible = true
            (m.invoke(dev, BluetoothDevice.TRANSPORT_LE) as? Boolean) == true
        }.getOrElse {
            Log.w(TAG, "createBond(TRANSPORT_LE) unavailable (${it.message}), falling back to createBond()")
            runCatching { dev.createBond() }.getOrDefault(false)
        }
    }

    /**
     * Removes an existing Android Bluetooth bond (e.g. a Classic BR/EDR-only bond that lacks
     * a BLE LE LTK so the glasses stay at `0x73 [26, 00]` and reject `0x41` with `0x03`).
     */
    fun removeBond(mac: String? = null): Boolean {
        val addr = mac ?: targetMac
        val dev = gatt?.device ?: addr?.let { adapter?.getRemoteDevice(it) } ?: return false
        return runCatching {
            val m = dev.javaClass.getMethod("removeBond")
            (m.invoke(dev) as? Boolean) == true
        }.onFailure {
            Log.w(TAG, "removeBond() failed: ${it.message}")
        }.getOrDefault(false)
    }

    /** Waits until [mac] reaches [targetState] (`BOND_NONE` / `BOND_BONDED`), or times out. */
    suspend fun waitForBondState(mac: String, targetState: Int, timeoutMs: Long): Boolean {
        if (currentBondState(mac) == targetState) return true
        val done = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                @Suppress("DEPRECATION")
                val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                if (dev == null || !dev.address.equals(mac, ignoreCase = true)) return
                val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                Log.i(TAG, "Bond state changed for $mac: $state (waiting for $targetState)")
                if (state == targetState) done.complete(true)
            }
        }
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        return try {
            if (currentBondState(mac) == targetState) return true
            withTimeoutOrNull(timeoutMs) { done.await() } == true || currentBondState(mac) == targetState
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    private val _lastError = MutableStateFlow<String?>(null)
    /** Human-readable reason for the last failed connection attempt (null when healthy). */
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile private var connectGeneration = 0
    @Volatile private var attempt = 0
    private var watchdogJob: Job? = null
    private var mtuJob: Job? = null
    private var cccdJob: Job? = null

    /**
     * Connects (or keeps the existing link) to [mac].
     *
     * A second request for the same device while a connection is in progress or ready is ignored:
     * tearing down a half-open link and immediately reopening it is what used to leave the stack
     * waiting forever for an MTU reply, which only re-pairing cleared.
     */
    fun connect(mac: String, autoConnect: Boolean = false) {
        val target = mac.uppercase()
        if (target == targetMac && _connectionState.value != BleConnectionState.DISCONNECTED) {
            Log.i(TAG, "connect($target) ignored: already ${_connectionState.value}")
            return
        }
        attempt = 0
        _lastError.value = null
        openGatt(target, autoConnect)
    }

    private fun openGatt(mac: String, autoConnect: Boolean) {
        val dev = adapter?.getRemoteDevice(mac) ?: run {
            _lastError.value = "블루투스 어댑터를 사용할 수 없습니다"
            return
        }
        closeGattOnly()
        targetMac = mac
        val gen = ++connectGeneration
        attempt++
        _connectionState.value = BleConnectionState.CONNECTING
        synchronized(reassemblerLock) { reassembler.reset() }
        negotiatedMtu = 23
        Log.i(TAG, "Opening GATT to $mac (attempt $attempt/$MAX_ATTEMPTS)")

        // If the link is not READY within the deadline, tear it down and retry from scratch.
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            delay(READY_DEADLINE_MS)
            if (gen == connectGeneration && _connectionState.value == BleConnectionState.CONNECTING) {
                Log.w(TAG, "GATT not ready after ${READY_DEADLINE_MS}ms — recovering")
                recover(gen, "연결 준비 시간 초과")
            }
        }

        val callback = object : BluetoothGattCallback() {
            private fun stale() = gen != connectGeneration

            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                Log.i(TAG, "GATT state=$newState status=$status gen=$gen")
                highThroughput = false
                if (stale()) {
                    if (newState == BluetoothProfile.STATE_DISCONNECTED) runCatching { g.close() }
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    gatt = g
                    // Discover first. Requesting the MTU first could stall: on a link whose MTU was
                    // already exchanged (dual-mode glasses, reconnects) the reply sometimes never comes.
                    scope.launch {
                        delay(POST_CONNECT_DELAY_MS)
                        if (!stale() && !g.discoverServices()) {
                            recover(gen, "서비스 탐색 시작 실패")
                        }
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    val wasReady = _connectionState.value == BleConnectionState.READY
                    writeChr = null
                    synchronized(reassemblerLock) { reassembler.reset() }
                    runCatching { g.close() }
                    if (gatt === g) gatt = null
                    if (!wasReady && status != BluetoothGatt.GATT_SUCCESS && attempt < MAX_ATTEMPTS) {
                        // 133/147/8 etc. during setup: retry instead of giving up.
                        scope.launch {
                            delay(RETRY_DELAY_MS * attempt)
                            if (!stale()) openGatt(mac, autoConnect)
                        }
                        return
                    }
                    if (!wasReady && status != BluetoothGatt.GATT_SUCCESS) {
                        _lastError.value = "GATT 연결 실패 (status $status)"
                    }
                    watchdogJob?.cancel()
                    _connectionState.value = BleConnectionState.DISCONNECTED
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (stale()) return
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    Log.w(TAG, "Service discovery failed: $status")
                    recover(gen, "서비스 탐색 실패 ($status)", refreshCache = true)
                    return
                }
                val svc = g.getService(SVC_UUID)
                val notifyChr = svc?.getCharacteristic(NOTIFY_UUID)
                val wChr = svc?.getCharacteristic(WRITE_UUID)
                if (svc == null || notifyChr == null || wChr == null) {
                    // Usually a stale GATT cache: refresh it and reconnect.
                    Log.e(TAG, "Control service/characteristics missing (svc=${svc != null}) — refreshing cache")
                    recover(gen, "안경 제어 서비스를 찾지 못함", refreshCache = true)
                    return
                }
                writeChr = wChr
                g.setCharacteristicNotification(notifyChr, true)

                mtuJob?.cancel()
                if (g.requestMtu(517)) {
                    mtuJob = scope.launch {
                        delay(MTU_TIMEOUT_MS)
                        if (!stale() && _connectionState.value == BleConnectionState.CONNECTING) {
                            Log.w(TAG, "No MTU reply in ${MTU_TIMEOUT_MS}ms — continuing with mtu=$negotiatedMtu")
                            enableNotifications(g, notifyChr, gen)
                        }
                    }
                } else {
                    enableNotifications(g, notifyChr, gen)
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                Log.i(TAG, "MTU negotiated=$mtu status=$status")
                if (stale()) return
                negotiatedMtu = if (status == BluetoothGatt.GATT_SUCCESS) mtu else 23
                if (mtuJob?.isActive == true) {
                    mtuJob?.cancel()
                    val notifyChr = writeChr?.service?.getCharacteristic(NOTIFY_UUID) ?: return
                    enableNotifications(g, notifyChr, gen)
                }
            }

            override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                if (stale()) return
                if (descriptor.uuid == CCCD_UUID) {
                    cccdJob?.cancel()
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        markReady()
                    } else {
                        recover(gen, "알림 구독 실패 ($status)")
                    }
                }
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                pendingWriteAck?.complete(status)
            }

            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
            ) {
                if (characteristic.uuid == NOTIFY_UUID) {
                    handleIncomingBytes(value)
                }
            }

            @Deprecated("Pre-API 33 callback")
            override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && characteristic.uuid == NOTIFY_UUID) {
                    @Suppress("DEPRECATION")
                    val value = characteristic.value ?: return
                    handleIncomingBytes(value)
                }
            }
        }

        gatt = dev.connectGatt(context.applicationContext, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun enableNotifications(g: BluetoothGatt, notifyChr: BluetoothGattCharacteristic, gen: Int) {
        val cccd = notifyChr.getDescriptor(CCCD_UUID)
        if (cccd == null) {
            markReady()
            return
        }
        writeDescriptorCompat(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        cccdJob?.cancel()
        cccdJob = scope.launch {
            delay(CCCD_TIMEOUT_MS)
            if (gen == connectGeneration && _connectionState.value == BleConnectionState.CONNECTING) {
                Log.w(TAG, "No CCCD write ack — retrying once")
                writeDescriptorCompat(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            }
        }
    }

    private fun markReady() {
        watchdogJob?.cancel()
        mtuJob?.cancel()
        cccdJob?.cancel()
        attempt = 0
        _lastError.value = null
        Log.i(TAG, "BLE transport READY (mtu=$negotiatedMtu)")
        _connectionState.value = BleConnectionState.READY
    }

    /** Tears the current attempt down and retries; gives up after [MAX_ATTEMPTS]. */
    private fun recover(gen: Int, reason: String, refreshCache: Boolean = false) {
        if (gen != connectGeneration) return
        val mac = targetMac ?: return
        Log.w(TAG, "Recovering BLE link: $reason (attempt $attempt/$MAX_ATTEMPTS, refresh=$refreshCache)")
        val g = gatt
        if (g != null && refreshCache) refreshGattCache(g)
        if (attempt >= MAX_ATTEMPTS) {
            _lastError.value = "$reason — 블루투스를 껐다 켜거나 안경 전원을 다시 켜 주세요"
            closeGattOnly()
            _connectionState.value = BleConnectionState.DISCONNECTED
            return
        }
        closeGattOnly()
        val nextGen = ++connectGeneration // invalidates callbacks of the closed client
        scope.launch {
            delay(RETRY_DELAY_MS * attempt)
            if (nextGen == connectGeneration) openGatt(mac, autoConnect = false)
        }
    }

    /** Hidden but long-stable API that drops the cached service table for this device. */
    private fun refreshGattCache(g: BluetoothGatt) {
        runCatching {
            val m = g.javaClass.getMethod("refresh")
            val ok = m.invoke(g) as? Boolean
            Log.i(TAG, "GATT cache refresh: $ok")
        }.onFailure { Log.w(TAG, "GATT cache refresh unavailable: ${it.message}") }
    }

    private fun closeGattOnly() {
        mtuJob?.cancel()
        cccdJob?.cancel()
        val g = gatt
        gatt = null
        writeChr = null
        synchronized(reassemblerLock) { reassembler.reset() }
        if (g != null) {
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
    }

    fun disconnect() {
        connectGeneration++
        watchdogJob?.cancel()
        closeGattOnly()
        targetMac = null
        _connectionState.value = BleConnectionState.DISCONNECTED
    }

    private fun handleIncomingBytes(chunk: ByteArray) {
        val prevCrc: Int
        val nowCrc: Int
        val decoded = synchronized(reassemblerLock) {
            prevCrc = reassembler.crcErrors
            val frames = reassembler.feed(chunk)
            nowCrc = reassembler.crcErrors
            frames
        }
        if (nowCrc > prevCrc) {
            Log.w(TAG, "BLE RX FrameReassembler CRC error (+${nowCrc - prevCrc}, total=$nowCrc, chunkLen=${chunk.size})")
        }
        for (frame in decoded) {
            if (BuildConfig.DEBUG && frame.cmd != Cmd.AUDIO && frame.cmd != Cmd.THUMBNAIL) {
                Log.d(TAG, "BLE RX cmd=0x%02x (%dB): %s".format(
                    frame.cmd,
                    frame.payload.size,
                    frame.payload.joinToString("") { "%02x".format(it) },
                ))
            }
            _frames.tryEmit(frame)
            _events.tryEmit(GlassesEvents.parse(frame))
        }
    }

    suspend fun sendFrame(frame: BleFrame): Boolean = txMutex.withLock {
        val g = gatt ?: return false
        val chr = writeChr ?: return false
        if (BuildConfig.DEBUG && frame.cmd != Cmd.AUDIO && frame.cmd != Cmd.THUMBNAIL) {
            val preview = if (frame.payload.size > 24) {
                frame.payload.take(12).joinToString("") { "%02x".format(it) } + "...(${frame.payload.size}B)"
            } else {
                frame.payload.joinToString("") { "%02x".format(it) }
            }
            Log.d(TAG, "BLE TX cmd=0x%02x: %s".format(frame.cmd, preview))
        }
        val chunks = BleFrameCodec.encodeChunked(frame, negotiatedMtu)
        for (part in chunks) {
            val ack = CompletableDeferred<Int>()
            pendingWriteAck = ack
            val ok = writeCharacteristicCompat(g, chr, part, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
            if (!ok) {
                pendingWriteAck = null
                return false
            }
            withTimeoutOrNull(2_000L) { ack.await() }
            pendingWriteAck = null
            if (chunks.size > 1) delay(25L)
        }
        true
    }

    override suspend fun exchange(frame: BleFrame, expectCmd: Int): BleFrame? =
        exchange(frame, expectCmd, timeoutMs = 4_000L)

    suspend fun exchange(frame: BleFrame, expectCmd: Int, timeoutMs: Long): BleFrame? {
        val ch = Channel<BleFrame>(Channel.BUFFERED)
        val collector = scope.launch(Dispatchers.Default) {
            frames.collect { f ->
                if (f.cmd == expectCmd) ch.trySend(f)
            }
        }
        return try {
            if (!sendFrame(frame)) return null
            withTimeoutOrNull(timeoutMs) { ch.receive() }
        } finally {
            collector.cancel()
            ch.close()
        }
    }

    private fun writeCharacteristicCompat(
        g: BluetoothGatt,
        chr: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: Int,
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(chr, value, writeType) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            chr.writeType = writeType
            @Suppress("DEPRECATION")
            chr.value = value
            @Suppress("DEPRECATION")
            g.writeCharacteristic(chr)
        }
    }

    private fun writeDescriptorCompat(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(d, value)
        } else {
            @Suppress("DEPRECATION")
            d.value = value
            @Suppress("DEPRECATION")
            g.writeDescriptor(d)
        }
    }

    companion object {
        private const val TAG = "BleGlassesClient"
        private const val MAX_ATTEMPTS = 4
        private const val READY_DEADLINE_MS = 12_000L
        private const val POST_CONNECT_DELAY_MS = 300L
        private const val MTU_TIMEOUT_MS = 1_500L
        private const val CCCD_TIMEOUT_MS = 2_000L
        private const val RETRY_DELAY_MS = 800L
        private val SVC_UUID = UUID.fromString(BleUuids.CONTROL_SERVICE)
        private val NOTIFY_UUID = UUID.fromString(BleUuids.NOTIFY_CHARACTERISTIC)
        private val WRITE_UUID = UUID.fromString(BleUuids.WRITE_CHARACTERISTIC)
        private val CCCD_UUID = UUID.fromString(BleUuids.CCCD_DESCRIPTOR)
    }
}
