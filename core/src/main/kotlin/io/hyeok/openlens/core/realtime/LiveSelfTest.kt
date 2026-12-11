// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.realtime

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Glasses-free check of the user's Gemini setup: key + model lookup over REST, then a real Live
 * session with the same setup message the app uses, one text question, and the translate model setup.
 * Never logs or returns the API key.
 */
class LiveSelfTest(
    private val client: OkHttpClient = OkHttpLiveProvider.defaultClient(),
    private val restBase: String = REST_BASE,
    private val liveEndpoint: String = LiveWebSocketProtocol.ENDPOINT,
    /** Optional raw wire log sink for [toolCallProbe] sessions (see [OkHttpLiveProvider]). */
    private val wireLogger: ((direction: String, message: String) -> Unit)? = null,
) {
    data class Step(val name: String, val ok: Boolean, val detail: String, val millis: Long? = null)

    data class Report(val steps: List<Step>) {
        val ok: Boolean get() = steps.isNotEmpty() && steps.all { it.ok }

        fun format(): String = steps.joinToString("\n") { s ->
            val mark = if (s.ok) "OK" else "실패"
            val ms = s.millis?.let { " (${it}ms)" }.orEmpty()
            "[$mark] ${s.name}$ms\n    ${s.detail}"
        }
    }

    suspend fun run(
        apiKey: String,
        liveModelId: String,
        translateModelId: String,
        translateTargetLang: String = "ko",
        voiceName: String? = null,
        systemInstruction: String? = null,
        enableGoogleSearch: Boolean = true,
        proactiveVideo: Boolean = false,
        startOfSpeechSensitivity: String? = null,
    ): Report {
        val steps = mutableListOf<Step>()
        val key = apiKey.trim()
        if (key.isEmpty()) return Report(listOf(Step("API 키", false, "저장된 키가 없습니다. 제어 탭에서 입력하세요.")))

        val live = bare(liveModelId.ifBlank { LiveWebSocketProtocol.LIVE_MODEL })
        val translate = bare(translateModelId.ifBlank { LiveWebSocketProtocol.TRANSLATE_MODEL })

        steps += restModelCheck(key, live)
        if (!steps.last().ok) return Report(steps)

        val full = RealtimeConfig(
            apiKey = key,
            modelId = live,
            systemInstruction = systemInstruction,
            voiceName = voiceName,
            enableTools = true,
            enableGoogleSearch = enableGoogleSearch,
            proactiveVideo = proactiveVideo,
            startOfSpeechSensitivity = startOfSpeechSensitivity,
        )
        val conversation = liveConversation(full)
        steps += conversation
        if (!conversation.ok) {
            val (diag, working) = bisectSetup(full)
            steps += diag
            if (working != null) steps += liveConversation(working, label = "Live 대화 재시도 (진단에서 통과한 setup)")
        }

        steps += setupOnly(
            "통역 모델 Live setup ($translate)",
            RealtimeConfig(
                apiKey = key,
                modelId = translate,
                translateMode = true,
                translateTargetLang = translateTargetLang,
                enableTools = false,
            ),
        )
        return Report(steps)
    }

    private fun bare(id: String) = id.removePrefix("models/")

    private suspend fun restModelCheck(key: String, model: String): Step = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val req = Request.Builder()
            .url("$restBase/models/$model")
            .header("x-goog-api-key", key)
            .get()
            .build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                val ms = System.currentTimeMillis() - started
                val body = resp.body?.string().orEmpty()
                val name = "API 키 · 모델 확인 (REST)"
                when {
                    resp.isSuccessful -> Step(name, true, "키 유효, 모델 $model 존재 (HTTP ${resp.code})", ms)
                    else -> Step(name, false, "HTTP ${resp.code}: ${explainRestError(resp.code, body, model)}", ms)
                }
            }
        }.getOrElse { e ->
            Step("API 키 · 모델 확인 (REST)", false, "네트워크 오류: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun liveConversation(
        config: RealtimeConfig,
        label: String = "Live 대화 (${config.modelId}, 실제 앱과 같은 setup)",
    ): Step = coroutineScope {
        val name = label
        val provider = OkHttpLiveProvider(client = client, endpoint = liveEndpoint)
        val started = System.currentTimeMillis()
        try {
            provider.connect(config)
            val setupMs = System.currentTimeMillis() - started

            val firstReply = async(start = CoroutineStart.UNDISPATCHED) {
                provider.events.first {
                    it is RealtimeEvent.ModelAudio || it is RealtimeEvent.OutputTranscription ||
                        it is RealtimeEvent.ModelText || it is RealtimeEvent.Error || it is RealtimeEvent.Closed
                }
            }
            val turn = async(start = CoroutineStart.UNDISPATCHED) {
                provider.events.takeWhile {
                    it !is RealtimeEvent.TurnComplete && it !is RealtimeEvent.Closed && it !is RealtimeEvent.Error
                }.toList()
            }
            val asked = System.currentTimeMillis()
            provider.sendTextPrompt(TEST_PROMPT)

            val first = withTimeoutOrNull(REPLY_TIMEOUT_MS) { firstReply.await() }
            val firstMs = System.currentTimeMillis() - asked
            when (first) {
                null -> {
                    turn.cancel()
                    Step(name, false, "setup ${setupMs}ms 성공, 그러나 ${REPLY_TIMEOUT_MS / 1000}초 안에 응답 없음")
                }
                is RealtimeEvent.Error -> {
                    turn.cancel()
                    Step(name, false, "응답 중 오류: ${first.message}", setupMs)
                }
                is RealtimeEvent.Closed -> {
                    turn.cancel()
                    Step(name, false, "응답 전에 서버가 닫음 (${first.code}): ${first.reason}", setupMs)
                }
                else -> {
                    val events = withTimeoutOrNull(TURN_TIMEOUT_MS) { turn.await() } ?: run { turn.cancel(); emptyList() }
                    val audioBytes = events.filterIsInstance<RealtimeEvent.ModelAudio>().sumOf { it.data.size }
                    val said = events.filterIsInstance<RealtimeEvent.OutputTranscription>().joinToString("") { it.text }
                        .ifBlank { events.filterIsInstance<RealtimeEvent.ModelText>().joinToString("") { it.text } }
                        .trim()
                    val audioSec = audioBytes / 48_000.0 // 24 kHz * 2 bytes
                    Step(
                        name,
                        true,
                        "setup ${setupMs}ms, 첫 응답 ${firstMs}ms, 음성 %.1f초".format(audioSec) +
                            (if (said.isNotEmpty()) ", 답변: \"${said.take(60)}\"" else ""),
                        setupMs + firstMs,
                    )
                }
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Step(name, false, explainLiveError(e.message.orEmpty()), System.currentTimeMillis() - started)
        } finally {
            provider.disconnect()
        }
    }

    /**
     * The full setup was refused: retry with one feature removed at a time so the report says which
     * part of the setup the server objects to (e.g. a quota that only applies to search grounding).
     */
    private suspend fun bisectSetup(full: RealtimeConfig): Pair<List<Step>, RealtimeConfig?> {
        val variants = listOf(
            "proactivity 제외" to full.copy(proactiveVideo = false),
            "음성 감지 민감도 설정 제외" to full.copy(startOfSpeechSensitivity = null),
            "Google 검색 도구 제외" to full.copy(enableGoogleSearch = false),
            "모든 도구 제외" to full.copy(enableTools = false),
            "도구·thinking 제외" to full.copy(enableTools = false, thinkingLevel = null),
            "최소 setup(모델만)" to full.copy(
                enableTools = false, thinkingLevel = null, systemInstruction = null, voiceName = null,
            ),
        )
        val out = mutableListOf<Step>()
        for ((label, cfg) in variants) {
            if (cfg == full) continue
            val step = setupOnly("진단: $label", cfg)
            out += step
            if (step.ok) {
                if (full.enableGoogleSearch && !cfg.enableGoogleSearch) {
                    // Is it search itself, or search combined with function calling?
                    out += setupOnly(
                        "진단: Google 검색만 (함수 도구 제외)",
                        full.copy(functionDeclarationsOff = true),
                    ).let { s ->
                        if (s.ok) s.copy(detail = "검색 단독은 통과 → 검색+함수 도구 조합이 문제")
                        else s.copy(detail = "검색 단독도 거절 → 무료 티어의 gemini-4-live 네이티브 검색 할당량 0 (${s.detail.take(80)})")
                    }
                    // Verify free-tier REST Google Search bridge (gemini-2.5-flash-lite, 500 RPD free).
                    val startedBridge = System.currentTimeMillis()
                    val bridgeRes = FreeWebSearchBridge(client = client, restBase = restBase)
                        .search("오늘 대한민국 서울 날짜", full.apiKey)
                    val bridgeMs = System.currentTimeMillis() - startedBridge
                    out += Step(
                        "진단: 무료 Google 검색 브리지 (web_search)",
                        bridgeRes.ok,
                        if (bridgeRes.ok) {
                            "${bridgeRes.provider} 검색 성공 → Live 세션에서 web_search 도구로 자동 연결됩니다 (${bridgeRes.summary.take(60)})"
                        } else {
                            "브리지 실패: ${bridgeRes.error.orEmpty().take(120)}"
                        },
                        bridgeMs,
                    )
                }
                out += Step(
                    "진단 결론",
                    true,
                    "'$label' 상태에서는 setup이 통과합니다. 빠진 기능이 실패 원인입니다." +
                        if (!cfg.enableGoogleSearch && cfg.enableTools) " 앱은 자동으로 무료 web_search 도구(Google 검색 브리지)를 붙여 재연결합니다." else "",
                )
                return out to cfg.copy(enableWebSearchTool = full.enableGoogleSearch && !cfg.enableGoogleSearch)
            }
        }
        out += Step(
            "진단 결론",
            false,
            "모델만 넣은 최소 setup도 거절됩니다. 기능 문제가 아니라 이 키(프로젝트)의 ${full.modelId} 할당량·결제 상태 문제입니다.",
        )
        return out to null
    }

    /**
     * Does the model actually emit a function call for a plainly visual request? Runs each prompt
     * against [base] (the setup the app really uses) and against one-change variants, so a missing
     * call can be pinned on a setting rather than guessed at. A step is OK when a call arrived.
     * No tool response is sent back; the session is closed as soon as the outcome is known.
     */
    suspend fun toolCallProbe(
        base: RealtimeConfig,
        prompts: List<String> = DEFAULT_TOOL_PROMPTS,
        onStep: (Step) -> Unit = {},
    ): Report {
        // Measured 2026-12-10 on a free-tier key: every LOW variant (behavior omitted or NON_BLOCKING,
        // long or short instruction, clientContent or realtimeInput.text) produced no toolCall within
        // 25 s, while omitted/MINIMAL thinking called within ~0.7 s. The LOW rows stay as a regression
        // reference, one prompt each because each costs the full timeout when it fails.
        val variants = listOf(
            ToolProbeVariant("thinking 생략(MINIMAL) · behavior 생략", base.copy(thinkingLevel = null, functionBehavior = null)),
            ToolProbeVariant("MINIMAL · BLOCKING 명시", base.copy(thinkingLevel = "MINIMAL", functionBehavior = "BLOCKING")),
            ToolProbeVariant(
                "LOW · NON_BLOCKING 명시",
                base.copy(thinkingLevel = "LOW", functionBehavior = "NON_BLOCKING"),
                maxPrompts = 1,
            ),
            ToolProbeVariant(
                "LOW · NON_BLOCKING · proactivity 끔",
                base.copy(thinkingLevel = "LOW", functionBehavior = "NON_BLOCKING", proactiveVideo = false),
                maxPrompts = 1,
            ),
            ToolProbeVariant(
                "LOW · NON_BLOCKING · 최소 setup",
                base.copy(
                    thinkingLevel = "LOW", functionBehavior = "NON_BLOCKING", proactiveVideo = false,
                    startOfSpeechSensitivity = null, systemInstruction = SHORT_TOOL_INSTRUCTION,
                    voiceName = null, enableWebSearchTool = false,
                ),
                maxPrompts = 1,
            ),
        )
        val steps = mutableListOf<Step>()
        for (variant in variants) {
            for (prompt in prompts.take(variant.maxPrompts)) {
                val step = toolCallAttempt(variant, prompt)
                steps += step
                onStep(step)
            }
        }
        return Report(steps)
    }

    private class ToolProbeVariant(
        val label: String,
        val config: RealtimeConfig,
        val realtimeText: Boolean = false,
        val maxPrompts: Int = Int.MAX_VALUE,
    )

    private suspend fun toolCallAttempt(variant: ToolProbeVariant, prompt: String): Step = coroutineScope {
        val name = "도구 호출: ${variant.label} · \"$prompt\""
        val provider = OkHttpLiveProvider(client = client, endpoint = liveEndpoint, wireLogger = wireLogger)
        val started = System.currentTimeMillis()
        try {
            provider.connect(variant.config)
            // With thinking enabled a spoken filler can complete a turn before the tool call arrives,
            // so a turnComplete alone does not end the attempt: keep listening while the server
            // reports IN_PROGRESS, and for a grace period after an idle turnComplete.
            val seen = java.util.concurrent.CopyOnWriteArrayList<RealtimeEvent>()
            var turnCompleteAt = 0L
            var inProgress = false
            val collector = async(start = CoroutineStart.UNDISPATCHED) {
                provider.events.collect { ev ->
                    seen += ev
                    when (ev) {
                        is RealtimeEvent.InteractionStatus -> inProgress = ev.inProgress
                        RealtimeEvent.TurnComplete -> turnCompleteAt = System.currentTimeMillis()
                        else -> Unit
                    }
                }
            }
            val asked = System.currentTimeMillis()
            if (variant.realtimeText) provider.sendRealtimeText(prompt) else provider.sendTextPrompt(prompt)
            var callMs: Long? = null
            while (System.currentTimeMillis() - asked < TOOL_PROBE_TIMEOUT_MS) {
                kotlinx.coroutines.delay(100)
                if (seen.any { it is RealtimeEvent.ToolCall }) {
                    callMs = System.currentTimeMillis() - asked
                    break
                }
                if (seen.any { it is RealtimeEvent.Closed || it is RealtimeEvent.Error }) break
                val idleSince = turnCompleteAt
                if (idleSince > 0 && !inProgress && System.currentTimeMillis() - idleSince > TOOL_PROBE_GRACE_MS) break
            }
            val ms = callMs ?: (System.currentTimeMillis() - asked)
            val calls = seen.filterIsInstance<RealtimeEvent.ToolCall>().flatMap { it.calls }
            val said = seen.filterIsInstance<RealtimeEvent.OutputTranscription>().joinToString("") { it.text }.trim()
            // Round trip: answer the call with a stub result and check the model speaks about it.
            var followUp = ""
            if (calls.isNotEmpty()) {
                val before = seen.size
                turnCompleteAt = 0L
                provider.sendToolResponse(
                    calls.map { call ->
                        ToolResponse(
                            call.id,
                            call.name,
                            JsonObject(mapOf("ok" to JsonPrimitive(true), "message" to JsonPrimitive(STUB_TOOL_RESULT))),
                        )
                    },
                )
                val sent = System.currentTimeMillis()
                while (System.currentTimeMillis() - sent < TOOL_FOLLOW_UP_TIMEOUT_MS) {
                    kotlinx.coroutines.delay(100)
                    // The call's own turnComplete can still be in flight; only a turn that carried
                    // speech after the response counts as the follow-up.
                    val spokeSince = seen.drop(before).any { it is RealtimeEvent.OutputTranscription }
                    if (spokeSince && turnCompleteAt > 0 && !inProgress) break
                    if (seen.any { it is RealtimeEvent.Closed || it is RealtimeEvent.Error }) break
                }
                val spoken = seen.drop(before).filterIsInstance<RealtimeEvent.OutputTranscription>().joinToString("") { it.text }.trim()
                followUp = if (spoken.isNotEmpty()) {
                    " · 결과 전달 ${System.currentTimeMillis() - sent}ms 뒤 답: \"${spoken.take(80)}\""
                } else {
                    " · 결과 전달 후 ${TOOL_FOLLOW_UP_TIMEOUT_MS / 1000}초간 답 없음"
                }
            }
            collector.cancel()
            val statuses = seen.filterIsInstance<RealtimeEvent.InteractionStatus>().map { it.status }.distinct()
            val tail = (if (said.isNotEmpty()) " · 호출 전 말: \"${said.take(80)}\"" else "") + followUp +
                (if (statuses.isNotEmpty()) " · interactionStatus=$statuses" else "")
            val closed = seen.filterIsInstance<RealtimeEvent.Closed>().firstOrNull()
            val error = seen.filterIsInstance<RealtimeEvent.Error>().firstOrNull()
            when {
                calls.isNotEmpty() -> Step(name, true, "호출됨: " + calls.joinToString { "${it.name}(${it.args})" }.take(200) + tail, ms)
                closed != null -> Step(name, false, "서버가 닫음 (${closed.code}): ${closed.reason.take(120)}$tail", ms)
                error != null -> Step(name, false, "오류: ${error.message.take(160)}$tail", ms)
                turnCompleteAt == 0L -> Step(name, false, "${TOOL_PROBE_TIMEOUT_MS / 1000}초 안에 도구 호출도 턴 종료도 없음$tail", ms)
                else -> Step(name, false, "도구 호출 없음$tail", ms)
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Step(name, false, explainLiveError(e.message.orEmpty()), System.currentTimeMillis() - started)
        } finally {
            provider.disconnect()
        }
    }

    private suspend fun setupOnly(name: String, config: RealtimeConfig): Step {
        val provider = OkHttpLiveProvider(client = client, endpoint = liveEndpoint)
        val started = System.currentTimeMillis()
        return try {
            provider.connect(config)
            Step(name, true, "setupComplete 수신", System.currentTimeMillis() - started)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Step(name, false, explainLiveError(e.message.orEmpty()), System.currentTimeMillis() - started)
        } finally {
            provider.disconnect()
        }
    }

    companion object {
        const val REST_BASE = "https://generativelanguage.googleapis.com/v1beta"
        private const val TEST_PROMPT = "연결 테스트야. '연결 확인'이라고만 짧게 말해줘."
        private const val REPLY_TIMEOUT_MS = 12_000L
        private const val TURN_TIMEOUT_MS = 10_000L
        private const val TOOL_PROBE_TIMEOUT_MS = 25_000L
        private const val TOOL_PROBE_GRACE_MS = 6_000L
        private const val TOOL_FOLLOW_UP_TIMEOUT_MS = 12_000L
        private const val STUB_TOOL_RESULT = "연결 테스트용 가상 결과입니다. 요청한 동작이 정상적으로 완료됐습니다."
        val DEFAULT_TOOL_PROMPTS = listOf("사진 찍어 봐.", "지금 내 앞에 뭐가 보여?")
        private const val SHORT_TOOL_INSTRUCTION =
            "You are a voice assistant on smart glasses. The camera is off until you call a camera tool. " +
                "Call capture_snapshot whenever the user asks about what is in front of them, and take_photo when they ask to take a photo."

        internal fun explainRestError(code: Int, body: String, model: String): String {
            val message = runCatching {
                val err = Json.parseToJsonElement(body) as? JsonObject
                ((err?.get("error") as? JsonObject)?.get("message") as? JsonPrimitive)?.content
            }.getOrNull().orEmpty()
            val hint = when {
                "API key not valid" in message || "API_KEY_INVALID" in body -> "API 키가 올바르지 않습니다. 다시 복사해 넣어 보세요."
                code == 403 && "SERVICE_DISABLED" in body -> "이 키의 프로젝트에서 Generative Language API가 꺼져 있습니다."
                code == 403 -> "권한 없음(키 제한·지역 제한 확인)."
                code == 404 -> "모델 '$model'을 찾을 수 없습니다. 모델 ID를 확인하세요."
                code == 429 -> "할당량 초과 또는 요청 제한."
                else -> ""
            }
            return listOf(hint, message.take(160)).filter { it.isNotBlank() }.joinToString(" / ").ifBlank { body.take(160) }
        }

        internal fun explainLiveError(message: String): String = when {
            "API key not valid" in message -> "API 키가 올바르지 않습니다: $message"
            "timed out" in message -> "setup 응답 시간 초과(네트워크 또는 서버 지연): $message"
            message.isBlank() -> "알 수 없는 오류"
            else -> message.take(200)
        }
    }
}
