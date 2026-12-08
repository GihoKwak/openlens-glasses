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
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import io.hyeok.openlens.core.auth.AuthLink
import io.hyeok.openlens.core.protocol.BleFrame
import io.hyeok.openlens.core.protocol.BleFrameCodec
import io.hyeok.openlens.core.protocol.BleUuids
import io.hyeok.openlens.core.protocol.FrameReassembler
import io.hyeok.openlens.core.protocol.GlassesEvent
import io.hyeok.openlens.core.protocol.GlassesEvents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

    private val reassembler = FrameReassembler(verifyCrc = true)
    private val txMutex = Mutex()

    @Volatile private var gatt: BluetoothGatt? = null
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
                found[mac] = ScannedGlass(name = name, mac = mac, rssi = result.rssi)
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
                val name = result.scanRecord?.deviceName ?: dev.name ?: return
                if (name.isBlank()) return
                found[dev.address] = ScannedGlass(name = name, mac = dev.address, rssi = result.rssi)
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

    fun connect(mac: String, autoConnect: Boolean = false) {
        val dev = adapter?.getRemoteDevice(mac.uppercase()) ?: return
        disconnect()
        _connectionState.value = BleConnectionState.CONNECTING
        reassembler.reset()
        negotiatedMtu = 23

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                Log.i(TAG, "GATT state=$newState status=$status")
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    gatt = g
                    if (!g.requestMtu(517)) {
                        g.discoverServices()
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    writeChr = null
                    reassembler.reset()
                    _connectionState.value = BleConnectionState.DISCONNECTED
                    runCatching { g.close() }
                    if (gatt === g) gatt = null
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                Log.i(TAG, "MTU negotiated=$mtu status=$status")
                negotiatedMtu = if (status == BluetoothGatt.GATT_SUCCESS) mtu else 23
                g.discoverServices()
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    Log.w(TAG, "Service discovery failed: $status")
                    return
                }
                val svc = g.getService(SVC_UUID)
                if (svc == null) {
                    Log.e(TAG, "Control service not found on device")
                    return
                }
                val notifyChr = svc.getCharacteristic(NOTIFY_UUID)
                val wChr = svc.getCharacteristic(WRITE_UUID)
                if (notifyChr == null || wChr == null) {
                    Log.e(TAG, "Missing notify/write characteristics")
                    return
                }
                writeChr = wChr
                g.setCharacteristicNotification(notifyChr, true)
                val cccd = notifyChr.getDescriptor(CCCD_UUID)
                if (cccd != null) {
                    writeDescriptorCompat(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    _connectionState.value = BleConnectionState.READY
                }
            }

            override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                if (descriptor.uuid == CCCD_UUID && status == BluetoothGatt.GATT_SUCCESS) {
                    Log.i(TAG, "CCCD enabled — BLE transport READY (mtu=$negotiatedMtu)")
                    _connectionState.value = BleConnectionState.READY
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

    fun disconnect() {
        val g = gatt
        gatt = null
        writeChr = null
        reassembler.reset()
        _connectionState.value = BleConnectionState.DISCONNECTED
        if (g != null) {
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
    }

    private fun handleIncomingBytes(chunk: ByteArray) {
        val decoded = reassembler.feed(chunk)
        for (frame in decoded) {
            _frames.tryEmit(frame)
            _events.tryEmit(GlassesEvents.parse(frame))
        }
    }

    suspend fun sendFrame(frame: BleFrame): Boolean = txMutex.withLock {
        val g = gatt ?: return false
        val chr = writeChr ?: return false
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

    override suspend fun exchange(frame: BleFrame, expectCmd: Int): BleFrame? {
        val ch = Channel<BleFrame>(Channel.BUFFERED)
        val collector = scope.launch(Dispatchers.Default) {
            frames.collect { f ->
                if (f.cmd == expectCmd) ch.trySend(f)
            }
        }
        return try {
            if (!sendFrame(frame)) return null
            withTimeoutOrNull(4_000L) { ch.receive() }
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
        private val SVC_UUID = UUID.fromString(BleUuids.CONTROL_SERVICE)
        private val NOTIFY_UUID = UUID.fromString(BleUuids.NOTIFY_CHARACTERISTIC)
        private val WRITE_UUID = UUID.fromString(BleUuids.WRITE_CHARACTERISTIC)
        private val CCCD_UUID = UUID.fromString(BleUuids.CCCD_DESCRIPTOR)
    }
}
