// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.realtime

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * [RealtimeProvider] over an OkHttp WebSocket speaking [LiveWebSocketProtocol]. One session at a time;
 * [connect] replaces any previous session. Events from superseded sockets are dropped.
 *
 * The server rejects a stream whose first message is not `setup` (close 1007). Media sent while the
 * socket is still opening is therefore held in a bounded queue and flushed, in order, right after
 * `setupComplete` arrives, so audio captured during the handshake is not lost.
 */
class OkHttpLiveProvider(
    private val client: OkHttpClient = defaultClient(),
    private val endpoint: String = LiveWebSocketProtocol.ENDPOINT,
    private val setupTimeoutMs: Long = 15_000,
    /**
     * Diagnostics only: receives ("tx"|"rx", message) for the setup message and every server message
     * that is not pure model audio, with base64 media replaced by its length. Never sees the API key
     * (that travels in the URL, not in a message).
     */
    private val wireLogger: ((direction: String, message: String) -> Unit)? = null,
) : RealtimeProvider {
    private val _events = MutableSharedFlow<RealtimeEvent>(extraBufferCapacity = 512)
    override val events: SharedFlow<RealtimeEvent> = _events.asSharedFlow()

    private val lock = Any()
    private var socket: WebSocket? = null
    private var generation = 0
    /** True once the current socket received `setupComplete`; until then sends are queued. */
    private var setupDone = false
    private val pending = ArrayDeque<String>()

    /** True only when the session is set up and messages go straight to the server. */
    val isConnected: Boolean get() = synchronized(lock) { socket != null && setupDone }

    /** True while a socket exists, including the setup handshake. */
    val isOpenOrOpening: Boolean get() = synchronized(lock) { socket != null }

    override suspend fun connect(config: RealtimeConfig) {
        // Silently replace any prior socket so a retry/reconnect never emits a stale Closed(1000)
        // that could tear down the newly opening session.
        disconnectInternal(emitClosed = false)
        val ready = CompletableDeferred<Unit>()
        val request = Request.Builder().url(LiveWebSocketProtocol.url(config.apiKey, endpoint)).build()
        val ws = synchronized(lock) {
            setupDone = false
            pending.clear()
            client.newWebSocket(request, Listener(++generation, config, ready)).also { socket = it }
        }
        try {
            withTimeoutOrNull(setupTimeoutMs) { ready.await() } ?: throw IOException("Live setup timed out after ${setupTimeoutMs}ms")
        } catch (t: Throwable) {
            synchronized(lock) {
                if (socket === ws) {
                    socket = null
                    generation++
                    setupDone = false
                    pending.clear()
                }
            }
            ws.cancel()
            throw t
        }
    }

    override fun sendAudioPcm16k(pcm: ByteArray) = send(LiveWebSocketProtocol.audioMessage(pcm))
    override fun sendImageJpeg(jpeg: ByteArray) = send(LiveWebSocketProtocol.imageMessage(jpeg))
    override fun sendImageContent(jpeg: ByteArray, text: String?, turnComplete: Boolean) =
        send(LiveWebSocketProtocol.imageContentMessage(jpeg, text, turnComplete))
    override fun sendToolResponse(responses: List<ToolResponse>) = send(LiveWebSocketProtocol.toolResponseMessage(responses))
    override fun sendTextPrompt(text: String) = send(LiveWebSocketProtocol.textMessage(text))

    /** Text injected into the realtime stream (`realtimeInput.text`), the same path live audio takes. */
    fun sendRealtimeText(text: String) = send(LiveWebSocketProtocol.realtimeTextMessage(text))

    override fun disconnect() {
        disconnectInternal(emitClosed = true)
    }

    private fun disconnectInternal(emitClosed: Boolean) {
        val ws = synchronized(lock) {
            generation++
            setupDone = false
            pending.clear()
            socket.also { socket = null }
        } ?: return
        ws.close(NORMAL_CLOSURE, "client disconnect")
        if (emitClosed) {
            _events.tryEmit(RealtimeEvent.Closed(NORMAL_CLOSURE, "client disconnect"))
        }
    }

    private fun send(text: String): Boolean = synchronized(lock) {
        val ws = socket ?: return false
        if (setupDone) return ws.send(text)
        pending.addLast(text)
        while (pending.size > MAX_PENDING) pending.removeFirst()
        true
    }

    private inner class Listener(
        private val gen: Int,
        private val config: RealtimeConfig,
        private val ready: CompletableDeferred<Unit>,
    ) : WebSocketListener() {
        private val current: Boolean get() = synchronized(lock) { gen == generation }

        /** Called on OkHttp's reader thread: blocking here applies backpressure to the socket. */
        private fun emit(event: RealtimeEvent) {
            if (!_events.tryEmit(event)) runBlocking { _events.emit(event) }
        }

        /** Releases [ws] if it is still the active socket. Returns true only if it had completed setup. */
        private fun releaseAfterSetup(ws: WebSocket): Boolean = synchronized(lock) {
            if (socket === ws) {
                val wasReady = setupDone
                socket = null
                generation++
                setupDone = false
                pending.clear()
                wasReady
            } else {
                false
            }
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            val setup = LiveWebSocketProtocol.setupMessage(config)
            wireLogger?.let { log -> runCatching { log("tx", setup) } }
            webSocket.send(setup)
        }

        override fun onMessage(webSocket: WebSocket, text: String) = handle(webSocket, text)

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(webSocket, bytes.utf8())

        private fun handle(webSocket: WebSocket, text: String) {
            wireLogger?.let { log ->
                runCatching { LiveWebSocketProtocol.wireLogLine(text)?.let { log("rx", it) } }
            }
            val parsed = LiveWebSocketProtocol.parseServerMessage(text)
            if (parsed.any { it is RealtimeEvent.SetupComplete }) {
                synchronized(lock) {
                    if (socket === webSocket && gen == generation) {
                        setupDone = true
                        while (pending.isNotEmpty()) webSocket.send(pending.removeFirst())
                    }
                }
                ready.complete(Unit)
            }
            if (current) parsed.forEach(::emit)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(NORMAL_CLOSURE, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            ready.completeExceptionally(IOException("Live socket closed before setup: $code $reason"))
            // Pre-setup closure is delivered directly via connect() throwing IOException; emitting
            // Closed on the shared flow as well raced with fallback retries and killed them.
            if (releaseAfterSetup(webSocket)) emit(RealtimeEvent.Closed(code, reason))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            ready.completeExceptionally(t)
            if (releaseAfterSetup(webSocket)) emit(RealtimeEvent.Error(t.message ?: t.toString(), t))
        }
    }

    companion object {
        private const val NORMAL_CLOSURE = 1000
        /** ~5 s of 20 ms audio frames; older queued frames are dropped first. */
        private const val MAX_PENDING = 250

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
}
