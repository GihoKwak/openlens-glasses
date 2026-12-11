// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.realtime

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class FreeWebSearchBridgeTest {
    private val server = MockWebServer()
    private val client = OkHttpLiveProvider.defaultClient()

    @AfterEach
    fun tearDown() {
        runCatching { client.dispatcher.executorService.shutdownNow() }
        runCatching { server.shutdown() }
    }

    @Test
    fun `uses gemini-2_5-flash-lite with google_search grounding first`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"candidates":[{"content":{"parts":[{"text":"서울은 현재 맑고 12도입니다."}]},"groundingMetadata":{"groundingChunks":[{"web":{"title":"기상청 날씨"}}]}}]}""",
            ),
        )
        server.start()
        val base = server.url("/v1beta").toString().trimEnd('/')
        val bridge = FreeWebSearchBridge(client = client, restBase = base, ddgBase = server.url("/ddg").toString())

        val res = bridge.search("서울 날씨", "test-key")
        assertTrue(res.ok, res.error)
        assertEquals("gemini-2.5-flash-lite", res.provider)
        assertTrue("12도" in res.summary)
        assertEquals(listOf("기상청 날씨"), res.sources)

        val req = server.takeRequest()
        assertEquals("/v1beta/models/gemini-2.5-flash-lite:generateContent", req.path)
        assertEquals("test-key", req.getHeader("x-goog-api-key"))
        assertTrue("\"google_search\"" in req.body.readUtf8())
    }

    @Test
    fun `falls back to DuckDuckGo HTML when Gemini REST fails`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"quota"}}"""))
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"quota"}}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """<html><body><a class="result__a">Seoul Weather</a><a class="result__snippet">Clear sky, 12C today in Seoul.</a></body></html>""",
            ),
        )
        server.start()
        val base = server.url("/v1beta").toString().trimEnd('/')
        val bridge = FreeWebSearchBridge(client = client, restBase = base, ddgBase = server.url("/ddg").toString())

        val res = bridge.search("Seoul weather", "test-key")
        assertTrue(res.ok, res.error)
        assertEquals("duckduckgo", res.provider)
        assertTrue("Seoul Weather: Clear sky, 12C today in Seoul." in res.summary)
    }

    @Test
    fun `rejects blank query`() = runBlocking {
        val res = FreeWebSearchBridge(client = client).search("   ", "k")
        assertFalse(res.ok)
    }
}
