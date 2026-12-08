package io.hyeok.openlens.android.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.util.Log
import io.hyeok.openlens.core.protocol.SoftApCredentials
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Connects to the glasses' local Wi-Fi SoftAP (without internet) using WifiNetworkSpecifier
 * while keeping the process default network on cellular for the Gemini Live WebSocket.
 * Callers bind ONLY RTSP/HTTP sockets to the returned [Network.getSocketFactory].
 */
class RtspNetworkBinder(context: Context) {

    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var activeCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile var localNetwork: Network? = null
        private set

    suspend fun connectSoftAp(creds: SoftApCredentials, timeoutMs: Long = 15_000L): Network? {
        disconnect()
        val deferred = CompletableDeferred<Network?>()

        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(creds.ssid)
            .setWpa2Passphrase(creds.password)
            .build()

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                Log.i(TAG, "SoftAP Wi-Fi available (isolated from cellular)")
                localNetwork = network
                deferred.complete(network)
            }

            override fun onUnavailable() {
                Log.w(TAG, "SoftAP Wi-Fi unavailable")
                deferred.complete(null)
            }

            override fun onLost(network: Network) {
                if (localNetwork == network) localNetwork = null
            }
        }
        activeCallback = callback
        cm.requestNetwork(request, callback)

        return withTimeoutOrNull(timeoutMs) { deferred.await() } ?: run {
            disconnect()
            null
        }
    }

    fun disconnect() {
        val cb = activeCallback
        activeCallback = null
        localNetwork = null
        if (cb != null) {
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
    }

    companion object {
        private const val TAG = "RtspNetworkBinder"
    }
}
