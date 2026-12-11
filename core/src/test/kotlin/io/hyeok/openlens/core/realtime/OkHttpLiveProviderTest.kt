// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.realtime

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/** End-to-end against a local fake server (real wall clock: uses runBlocking, not runTest). */
class OkHttpLiveProviderTest {
    private val server = MockWebServer()
    private val client = OkHttpLiveProvider.defaultClient()
    private val received = LinkedBlockingQueue<String>()

    @Volatile
    private var serverSocket: WebSocket? = null

    @AfterEach
    fun tearDown() {
        runCatching { serverSocket?.close(1000, "test done") }
        runCatching { client.dispatcher.executorService.shutdownNow() }
        runCatching { client.connectionPool.evictAll() }
        runCatching { server.shutdown() }
    }

    private fun startServer(replySetup: Boolean = true): String {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                serverSocket = webSocket
                received += text
                if (replySetup && "\"setup\"" in text) webSocket.send("""{"setupComplete":{}}""")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }
        }))
        server.start()
        return server.url("/ws").toString().replaceFirst("http://", "ws://")
    }

    private fun next(): String = received.poll(5, TimeUnit.SECONDS) ?: error("no client message")

    @Test
    fun `connects, streams audio and receives tool calls`() = runBlocking {
        val provider = OkHttpLiveProvider(client = client, endpoint = startServer())
        val toolCall = async(start = CoroutineStart.UNDISPATCHED) {
            provider.events.filterIsInstance<RealtimeEvent.ToolCall>().first()
        }

        provider.connect(RealtimeConfig(apiKey = "test-key"))
        assertTrue(provider.isConnected)
        assertEquals("test-key", server.takeRequest().requestUrl!!.queryParameter("key"))
        val setup = Json.parseToJsonElement(next()).jsonObject.getValue("setup").jsonObject
        assertEquals(LiveWebSocketProtocol.LIVE_MODEL, setup.getValue("model").jsonPrimitive.content)

        assertTrue(provider.sendAudioPcm16k(ByteArray(320)))
        assertTrue("audio/pcm;rate=16000" in next())

        serverSocket!!.send("""{"toolCall":{"functionCalls":[{"id":"1","name":"take_photo","args":{}}]}}""")
        assertEquals("take_photo", withTimeout(5_000) { toolCall.await() }.calls.single().name)

        val closed = async(start = CoroutineStart.UNDISPATCHED) {
            provider.events.filterIsInstance<RealtimeEvent.Closed>().first()
        }
        provider.disconnect()
        assertEquals(1000, withTimeout(5_000) { closed.await() }.code)
        assertFalse(provider.isConnected)
        assertFalse(provider.sendTextPrompt("ignored"))
    }

    @Test
    fun `media sent before setupComplete is queued behind the setup message`() = runBlocking {
        val provider = OkHttpLiveProvider(client = client, endpoint = startServer())
        // Simulates the glasses mic streaming while the socket is still opening.
        val connecting = async { provider.connect(RealtimeConfig(apiKey = "test-key")) }
        while (!provider.isOpenOrOpening) kotlinx.coroutines.delay(1)
        assertTrue(provider.sendAudioPcm16k(ByteArray(320) { 1 }))
        assertTrue(provider.sendAudioPcm16k(ByteArray(320) { 2 }))
        withTimeout(5_000) { connecting.await() }

        assertTrue("\"setup\"" in next(), "first frame on the wire must be setup")
        assertTrue("audio/pcm;rate=16000" in next())
        assertTrue("audio/pcm;rate=16000" in next())
        provider.disconnect()
    }

    @Test
    fun `connect fails when setup is never confirmed`() = runBlocking {
        val provider = OkHttpLiveProvider(client = client, endpoint = startServer(replySetup = false), setupTimeoutMs = 300)
        val error = runCatching { provider.connect(RealtimeConfig(apiKey = "test-key")) }.exceptionOrNull()
        assertIs<java.io.IOException>(error)
        assertFalse(provider.isConnected)
    }

    @Test
    fun `pre-setup 1011 rejection does not emit Closed event that kills fallback retry`() = runBlocking {
        // First connection rejects setup with 1011 quota error; second succeeds.
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if ("\"setup\"" in text) webSocket.close(1011, "You exceeded your current quota")
            }
        }))
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                serverSocket = webSocket
                received += text
                if ("\"setup\"" in text) webSocket.send("""{"setupComplete":{}}""")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }
        }))
        server.start()
        val wsUrl = server.url("/ws").toString().replaceFirst("http://", "ws://")
        val provider = OkHttpLiveProvider(client = client, endpoint = wsUrl)

        val closedEvents = mutableListOf<RealtimeEvent.Closed>()
        val collector = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).run {
            async {
                provider.events.collect { if (it is RealtimeEvent.Closed) closedEvents += it }
            }
        }

        val err = runCatching { provider.connect(RealtimeConfig(apiKey = "k", enableGoogleSearch = true)) }.exceptionOrNull()
        assertIs<java.io.IOException>(err)
        assertTrue("1011" in err.message.orEmpty())

        // Retry with web_search bridge — must succeed cleanly with zero stray Closed events.
        provider.connect(RealtimeConfig(apiKey = "k", enableGoogleSearch = false, enableWebSearchTool = true))
        kotlinx.coroutines.delay(150)
        assertTrue(provider.isConnected)
        assertTrue(closedEvents.isEmpty(), "stray Closed events: $closedEvents")
        collector.cancel()
        provider.disconnect()
    }
}
