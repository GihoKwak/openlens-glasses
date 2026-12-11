package io.hyeok.openlens.android.network

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class P2pConnectionResult(
    val isGroupOwner: Boolean,
    val groupOwnerIp: String?,
)

/**
 * Connects to the glasses' Wi-Fi Direct (P2P) interface (`0x41 [02,01,14,01]`) on Android.
 * Unlike SoftAP (`WifiNetworkSpecifier`), Wi-Fi Direct runs on a parallel `p2p-wlan0-0` subnet
 * (`192.168.49.x`) without showing a system Wi-Fi connect prompt and without disconnecting the
 * tablet/phone's existing internet Wi-Fi (`wlan0`), so Gemini Live WebSocket stays online even
 * on Wi-Fi-only tablets.
 */
class RtspP2pConnector(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val manager: WifiP2pManager? =
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var receiver: BroadcastReceiver? = null
    private var discoveryRetryJob: Job? = null
    @Volatile private var connectingPeer: Boolean = false
    @Volatile private var activeDeferred: CompletableDeferred<P2pConnectionResult?>? = null

    @SuppressLint("MissingPermission")
    suspend fun connectToGlasses(
        deviceName: String,
        deviceMac: String,
        timeoutMs: Long = 18_000L,
    ): P2pConnectionResult? {
        val mgr = manager ?: run {
            Log.w(TAG, "WifiP2pManager unavailable on this device")
            return null
        }
        disconnect()

        val ch = mgr.initialize(appContext, Looper.getMainLooper()) {
            Log.w(TAG, "Wi-Fi P2P channel disconnected")
        }
        channel = ch
        connectingPeer = false

        val macCompact = deviceMac.replace(":", "").uppercase()
        val deferred = CompletableDeferred<P2pConnectionResult?>()
        activeDeferred = deferred

        val rx = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                        if (connectingPeer || deferred.isCompleted) return
                        runCatching {
                            mgr.requestPeers(ch) { peers ->
                                if (connectingPeer || deferred.isCompleted) return@requestPeers
                                val list = peers?.deviceList.orEmpty()
                                val match = list.firstOrNull { peer ->
                                    isGlassesPeer(peer, deviceName, macCompact)
                                }
                                if (match != null) {
                                    connectPeer(mgr, ch, match)
                                } else if (list.isNotEmpty()) {
                                    Log.d(TAG, "P2P peers seen (${list.size}): ${list.joinToString { it.deviceName }}")
                                }
                            }
                        }
                    }

                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                        if (deferred.isCompleted) return
                        runCatching {
                            mgr.requestConnectionInfo(ch) { info ->
                                if (info != null && info.groupFormed) {
                                    val goIp = info.groupOwnerAddress?.hostAddress
                                    Log.i(TAG, "Wi-Fi P2P connected! isGroupOwner=${info.isGroupOwner} goIp=$goIp")
                                    discoveryRetryJob?.cancel()
                                    deferred.complete(P2pConnectionResult(info.isGroupOwner, goIp))
                                }
                            }
                        }
                    }
                }
            }
        }
        receiver = rx

        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(appContext, rx, filter, ContextCompat.RECEIVER_EXPORTED)

        // Start peer discovery immediately and re-kick every 4s until the glasses finish booting P2P.
        discoveryRetryJob = scope.launch {
            var attempt = 0
            while (isActive && !deferred.isCompleted && !connectingPeer) {
                attempt++
                runCatching {
                    mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            Log.i(TAG, "Wi-Fi P2P discoverPeers started (attempt $attempt)")
                        }
                        override fun onFailure(reason: Int) {
                            Log.w(TAG, "Wi-Fi P2P discoverPeers failed (reason=$reason, attempt=$attempt)")
                        }
                    })
                }
                delay(4_000L)
            }
        }

        val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
        discoveryRetryJob?.cancel()
        discoveryRetryJob = null
        if (result == null) {
            Log.w(TAG, "Wi-Fi P2P connect timed out after ${timeoutMs}ms")
            disconnect()
        }
        return result
    }

    @SuppressLint("MissingPermission")
    private fun connectPeer(
        mgr: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        peer: WifiP2pDevice,
    ) {
        connectingPeer = true
        discoveryRetryJob?.cancel()
        Log.i(TAG, "Matching P2P glasses peer found: '${peer.deviceName}' (${peer.deviceAddress}) — connecting via PBC")
        val cfg = WifiP2pConfig().apply {
            deviceAddress = peer.deviceAddress
            wps.setup = WpsInfo.PBC
        }
        mgr.connect(ch, cfg, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                Log.i(TAG, "Wi-Fi P2P connect() invitation accepted")
            }

            override fun onFailure(reason: Int) {
                Log.w(TAG, "Wi-Fi P2P connect() failed (reason=$reason) — will retry discovery")
                connectingPeer = false
                if (activeDeferred?.isCompleted == false) {
                    scope.launch {
                        delay(1_000L)
                        runCatching { mgr.discoverPeers(ch, null) }
                    }
                }
            }
        })
    }

    private fun isGlassesPeer(peer: WifiP2pDevice, deviceName: String, macCompact: String): Boolean {
        val name = peer.deviceName.orEmpty()
        if (name.isBlank()) return false
        if (macCompact.length >= 6 && name.contains(macCompact, ignoreCase = true)) return true
        if (macCompact.length >= 6 && name.contains(macCompact.takeLast(6), ignoreCase = true)) return true
        if (deviceName.isNotBlank() && name.contains(deviceName, ignoreCase = true)) return true
        return false
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        discoveryRetryJob?.cancel()
        discoveryRetryJob = null
        connectingPeer = false
        activeDeferred?.cancel()
        activeDeferred = null

        val rx = receiver
        receiver = null
        if (rx != null) {
            runCatching { appContext.unregisterReceiver(rx) }
        }

        val mgr = manager
        val ch = channel
        channel = null
        if (mgr != null && ch != null) {
            runCatching { mgr.stopPeerDiscovery(ch, null) }
            runCatching { mgr.cancelConnect(ch, null) }
            runCatching { mgr.removeGroup(ch, null) }
            runCatching { ch.close() }
        }
    }

    companion object {
        private const val TAG = "RtspP2pConnector"
    }
}
