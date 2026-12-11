// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.realtime

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class LiveSelfTestTest {
    private val server = MockWebServer()
    private val client = OkHttpLiveProvider.defaultClient()

    @AfterEach
    fun tearDown() {
        runCatching { client.dispatcher.executorService.shutdownNow() }
        runCatching { server.shutdown() }
    }

    private fun liveServer(answer: Boolean) = MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            if ("\"setup\"" in text) webSocket.send("""{"setupComplete":{}}""")
            if (answer && "clientContent" in text) {
                webSocket.send("""{"serverContent":{"outputTranscription":{"text":"연결 확인"}}}""")
                webSocket.send("""{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AAAA"}}]}}}""")
                webSocket.send("""{"serverContent":{"turnComplete":true}}""")
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
        }
    })

    private fun selfTest(): LiveSelfTest {
        server.start()
        val http = server.url("/v1beta").toString().trimEnd('/')
        val ws = server.url("/ws").toString().replaceFirst("http://", "ws://")
        return LiveSelfTest(client = client, restBase = http, liveEndpoint = ws)
    }

    @Test
    fun `all steps pass against a healthy server`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"name":"models/gemini-4-live"}"""))
        server.enqueue(liveServer(answer = true))
        server.enqueue(liveServer(answer = false))
        val report = selfTest().run("k", "gemini-4-live", "gemini-4-live-translate")

        assertTrue(report.ok, report.format())
        assertEquals(3, report.steps.size)
        assertTrue("연결 확인" in report.steps[1].detail)
        val rest = server.takeRequest()
        assertEquals("/v1beta/models/gemini-4-live", rest.path)
        assertEquals("k", rest.getHeader("x-goog-api-key"))
    }

    @Test
    fun `invalid key stops after the REST step with a readable hint`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(400)
                .setBody("""{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}"""),
        )
        val report = selfTest().run("bad", "gemini-4-live", "gemini-4-live-translate")

        assertFalse(report.ok)
        assertEquals(1, report.steps.size)
        assertTrue("API 키가 올바르지 않습니다" in report.steps[0].detail, report.format())
    }

    @Test
    fun `blank key fails immediately`() = runBlocking {
        val report = LiveSelfTest(client = client).run("  ", "gemini-4-live", "gemini-4-live-translate")
        assertFalse(report.ok)
    }
}
