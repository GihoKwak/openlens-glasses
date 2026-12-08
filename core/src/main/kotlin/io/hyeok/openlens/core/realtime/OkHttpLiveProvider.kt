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
 */
class OkHttpLiveProvider(
    private val client: OkHttpClient = defaultClient(),
    private val endpoint: String = LiveWebSocketProtocol.ENDPOINT,
    private val setupTimeoutMs: Long = 15_000,
) : RealtimeProvider {
    private val _events = MutableSharedFlow<RealtimeEvent>(extraBufferCapacity = 512)
    override val events: SharedFlow<RealtimeEvent> = _events.asSharedFlow()

    private val lock = Any()
    private var socket: WebSocket? = null
    private var generation = 0

    val isConnected: Boolean get() = synchronized(lock) { socket != null }

    override suspend fun connect(config: RealtimeConfig) {
        disconnect()
        val ready = CompletableDeferred<Unit>()
        val request = Request.Builder().url(LiveWebSocketProtocol.url(config.apiKey, endpoint)).build()
        val ws = synchronized(lock) {
            client.newWebSocket(request, Listener(++generation, config, ready)).also { socket = it }
        }
        try {
            withTimeoutOrNull(setupTimeoutMs) { ready.await() } ?: throw IOException("Live setup timed out after ${setupTimeoutMs}ms")
        } catch (t: Throwable) {
            synchronized(lock) {
                if (socket === ws) {
                    socket = null
                    generation++
                }
            }
            ws.cancel()
            throw t
        }
    }

    override fun sendAudioPcm16k(pcm: ByteArray) = send(LiveWebSocketProtocol.audioMessage(pcm))
    override fun sendImageJpeg(jpeg: ByteArray) = send(LiveWebSocketProtocol.imageMessage(jpeg))
    override fun sendToolResponse(responses: List<ToolResponse>) = send(LiveWebSocketProtocol.toolResponseMessage(responses))
    override fun sendTextPrompt(text: String) = send(LiveWebSocketProtocol.textMessage(text))

    override fun disconnect() {
        val ws = synchronized(lock) {
            generation++
            socket.also { socket = null }
        } ?: return
        ws.close(NORMAL_CLOSURE, "client disconnect")
        _events.tryEmit(RealtimeEvent.Closed(NORMAL_CLOSURE, "client disconnect"))
    }

    private fun send(text: String): Boolean = synchronized(lock) { socket }?.send(text) ?: false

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

        private fun release(ws: WebSocket) = synchronized(lock) {
            if (socket === ws) {
                socket = null
                generation++
                true
            } else {
                false
            }
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(LiveWebSocketProtocol.setupMessage(config))
        }

        override fun onMessage(webSocket: WebSocket, text: String) = handle(text)

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())

        private fun handle(text: String) {
            val parsed = LiveWebSocketProtocol.parseServerMessage(text)
            if (parsed.any { it is RealtimeEvent.SetupComplete }) ready.complete(Unit)
            if (current) parsed.forEach(::emit)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(NORMAL_CLOSURE, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            ready.completeExceptionally(IOException("Live socket closed before setup: $code $reason"))
            if (release(webSocket)) emit(RealtimeEvent.Closed(code, reason))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            ready.completeExceptionally(t)
            if (release(webSocket)) emit(RealtimeEvent.Error(t.message ?: t.toString(), t))
        }
    }

    companion object {
        private const val NORMAL_CLOSURE = 1000

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
}
