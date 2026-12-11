// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.realtime

import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Free-tier-compatible web search bridge for Live sessions whose native `googleSearch` tool is
 * rejected with quota error `1011`.
 *
 * Strategy:
 * 1. Call Gemini REST `generateContent` on `gemini-2.5-flash-lite` (fallback `gemini-2.5-flash`)
 *    with `tools: [{"google_search": {}}]`, which includes free Google Search Grounding on the
 *    Gemini API Free Tier (up to 500 RPD) using the user's existing API key.
 * 2. If REST also fails (quota/network), fall back to DuckDuckGo Lite HTML snippets (no key).
 */
class FreeWebSearchBridge(
    private val client: OkHttpClient = OkHttpLiveProvider.defaultClient(),
    private val restBase: String = LiveSelfTest.REST_BASE,
    private val ddgBase: String = DDG_LITE_URL,
) {
    data class SearchResult(
        val ok: Boolean,
        val summary: String,
        val sources: List<String> = emptyList(),
        val provider: String = "",
        val error: String? = null,
    )

    suspend fun search(query: String, apiKey: String): SearchResult = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext SearchResult(ok = false, summary = "", error = "검색어가 비어 있습니다.")

        val key = apiKey.trim()
        val errors = mutableListOf<String>()
        if (key.isNotEmpty()) {
            for (model in FREE_SEARCH_MODELS) {
                val res = searchViaGeminiRest(q, key, model)
                if (res.ok) return@withContext res
                res.error?.let { errors += "$model: $it" }
            }
        }

        val ddg = searchViaDuckDuckGo(q)
        if (ddg.ok) return@withContext ddg
        ddg.error?.let { errors += "ddg: $it" }

        SearchResult(
            ok = false,
            summary = "",
            error = errors.joinToString("; ").ifBlank { "웹 검색에 실패했습니다." },
        )
    }

    internal fun searchViaGeminiRest(query: String, apiKey: String, model: String): SearchResult {
        val bodyJson = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    addJsonObject {
                        put(
                            "text",
                            "Use Google Search to answer with accurate, up-to-date facts in 2-4 concise sentences " +
                                "in the same language as the query. Include specific numbers, dates, or names.",
                        )
                    }
                }
            }
            putJsonArray("contents") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") { addJsonObject { put("text", query) } }
                }
            }
            putJsonArray("tools") {
                addJsonObject { putJsonObject("google_search") {} }
            }
        }.toString()

        val req = Request.Builder()
            .url("$restBase/models/$model:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = LiveSelfTest.explainRestError(resp.code, raw, model)
                    return SearchResult(ok = false, summary = "", provider = model, error = "HTTP ${resp.code}: $detail")
                }
                parseGeminiResponse(raw, model)
            }
        }.getOrElse { e ->
            SearchResult(ok = false, summary = "", provider = model, error = e.message ?: e.javaClass.simpleName)
        }
    }

    internal fun searchViaDuckDuckGo(query: String): SearchResult {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("$ddgBase?q=$encoded")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
            .get()
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                val html = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return SearchResult(ok = false, summary = "", provider = "duckduckgo", error = "HTTP ${resp.code}")
                }
                val snippets = parseDdgSnippets(html)
                if (snippets.isEmpty()) {
                    SearchResult(ok = false, summary = "", provider = "duckduckgo", error = "검색 결과 스니펫 없음")
                } else {
                    SearchResult(
                        ok = true,
                        summary = snippets.take(5).joinToString(" | "),
                        provider = "duckduckgo",
                    )
                }
            }
        }.getOrElse { e ->
            SearchResult(ok = false, summary = "", provider = "duckduckgo", error = e.message ?: e.javaClass.simpleName)
        }
    }

    companion object {
        val FREE_SEARCH_MODELS = listOf("gemini-2.5-flash-lite", "gemini-2.5-flash")
        private const val DDG_LITE_URL = "https://html.duckduckgo.com/html/"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val TAG_REGEX = Regex("<[^>]+>")
        private val SPACE_REGEX = Regex("\\s+")
        private val DDG_SNIPPET_REGEX = Regex(
            """class="result__snippet"[^>]*>(.*?)</(?:a|div|span)>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val DDG_TITLE_REGEX = Regex(
            """class="result__a"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )

        internal fun parseGeminiResponse(raw: String, model: String): SearchResult {
            val root = Json.parseToJsonElement(raw) as? JsonObject
                ?: return SearchResult(ok = false, summary = "", provider = model, error = "Invalid JSON response")
            val candidate = (root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject
                ?: return SearchResult(ok = false, summary = "", provider = model, error = "No candidates")
            val parts = ((candidate["content"] as? JsonObject)?.get("parts") as? JsonArray).orEmpty()
            val text = parts.mapNotNull { p ->
                ((p as? JsonObject)?.get("text") as? JsonPrimitive)?.content
            }.joinToString("\n").trim()

            val chunks = ((candidate["groundingMetadata"] as? JsonObject)?.get("groundingChunks") as? JsonArray).orEmpty()
            val sources = chunks.mapNotNull { ch ->
                val web = (ch as? JsonObject)?.get("web") as? JsonObject ?: return@mapNotNull null
                (web["title"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            }.distinct().take(5)

            return if (text.isNotEmpty()) {
                SearchResult(ok = true, summary = text, sources = sources, provider = model)
            } else {
                SearchResult(ok = false, summary = "", provider = model, error = "Empty search summary")
            }
        }

        internal fun parseDdgSnippets(html: String): List<String> {
            val titles = DDG_TITLE_REGEX.findAll(html).map { cleanHtml(it.groupValues[1]) }.toList()
            val snippets = DDG_SNIPPET_REGEX.findAll(html).map { cleanHtml(it.groupValues[1]) }.toList()
            val count = minOf(titles.size, snippets.size)
            if (count > 0) {
                return (0 until count).mapNotNull { i ->
                    val s = "${titles[i]}: ${snippets[i]}".trim()
                    s.takeIf { it.length > 8 }
                }
            }
            return snippets.filter { it.length > 8 }
        }

        private fun cleanHtml(s: String): String = s
            .replace(TAG_REGEX, " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace(SPACE_REGEX, " ")
            .trim()
    }
}
