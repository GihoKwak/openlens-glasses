// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.realtime

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.serialization.json.JsonObject

/** Session parameters for a bring-your-own-key realtime model. [modelId] null = provider default per mode. */
data class RealtimeConfig(
    val apiKey: String,
    val modelId: String? = null,
    val systemInstruction: String? = null,
    val voiceName: String? = null,
    val translateMode: Boolean = false,
    val translateTargetLang: String = "en",
    val enableTools: Boolean = true,
    val quietMode: Boolean = false,
    /** Adds the built-in `googleSearch` tool (only when [enableTools]). */
    val enableGoogleSearch: Boolean = true,
    /**
     * Adds a client-executed `web_search` function declaration when [enableGoogleSearch] is false
     * (e.g. free-tier fallback via REST Google Search grounding).
     */
    val enableWebSearchTool: Boolean = false,
    /**
     * `thinkingConfig.thinkingLevel`; null omits thinkingConfig (server default, MINIMAL).
     * Keep it null/MINIMAL when tools matter: measured on gemini-4-live (2026-12-10, free tier), every
     * LOW session spoke a filler, stayed `IN_PROGRESS` and never delivered a `toolCall`, with or
     * without `behavior: NON_BLOCKING`, while MINIMAL called tools within ~0.7 s.
     */
    val thinkingLevel: String? = null,
    /**
     * Sends `proactivity {proactiveAudio: true, proactiveVideo: true}` so the model may speak up about
     * what the camera shows. gemini-4-live only; proactive audio is always on there, video is opt-in.
     */
    val proactiveVideo: Boolean = false,
    /**
     * `realtimeInputConfig.automaticActivityDetection.startOfSpeechSensitivity`, e.g.
     * `START_SENSITIVITY_LOW` so the glasses speaker's own echo is less likely to count as a barge-in
     * while a real interruption still is. null = server default.
     */
    val startOfSpeechSensitivity: String? = null,
    /** Diagnostics only: keep built-in tools but omit our function declarations. */
    val functionDeclarationsOff: Boolean = false,
    /**
     * `behavior` written on every function declaration (`NON_BLOCKING` / `BLOCKING`); null omits the
     * field. With [thinkingLevel] LOW or higher the server only accepts `NON_BLOCKING` declarations.
     */
    val functionBehavior: String? = null,
    /**
     * Sends `contextWindowCompression: { slidingWindow: {} }` on standard Live sessions so long
     * conversations and snapshots don't hit the context/TPM wall and force a reconnect (which burns
     * an extra daily RPD slot on `gemini-live-1` free tier).
     */
    val enableContextCompression: Boolean = true,
) {
    init {
        require(apiKey.isNotBlank()) { "apiKey must not be blank" }
    }

    override fun toString(): String =
        "RealtimeConfig(apiKey=***, modelId=$modelId, voiceName=$voiceName, translateMode=$translateMode, " +
            "translateTargetLang=$translateTargetLang, enableTools=$enableTools, quietMode=$quietMode, " +
            "enableGoogleSearch=$enableGoogleSearch, thinkingLevel=$thinkingLevel, proactiveVideo=$proactiveVideo, " +
            "enableContextCompression=$enableContextCompression)"
}

data class FunctionCall(val id: String?, val name: String, val args: JsonObject)

/**
 * [imageJpeg], when set, travels inside the function response itself (`functionResponse.parts`), so the
 * model has the picture in the same message that makes it answer.
 */
class ToolResponse(val id: String?, val name: String, val response: JsonObject, val imageJpeg: ByteArray? = null)

sealed interface RealtimeEvent {
    data object SetupComplete : RealtimeEvent

    /** Model audio (typically `audio/pcm;rate=24000`, 16-bit LE mono). */
    class ModelAudio(val data: ByteArray, val mimeType: String) : RealtimeEvent {
        val sampleRate: Int? get() = Regex("""rate=(\d+)""").find(mimeType)?.groupValues?.get(1)?.toIntOrNull()
        override fun toString(): String = "ModelAudio(${data.size}B, $mimeType)"
    }

    data class ModelText(val text: String) : RealtimeEvent
    data class InputTranscription(val text: String) : RealtimeEvent
    data class OutputTranscription(val text: String) : RealtimeEvent
    data object Interrupted : RealtimeEvent
    data object TurnComplete : RealtimeEvent

    /**
     * `serverContent.interactionStatus` (`IN_PROGRESS` / `IDLE`). With thinking enabled a turn can
     * complete (a spoken filler) while reasoning or a tool call is still underway; only `IDLE` means
     * the model is done. Emitted before the [TurnComplete] of the same message.
     */
    data class InteractionStatus(val status: String) : RealtimeEvent {
        val inProgress: Boolean get() = status == "IN_PROGRESS"
    }

    data class ToolCall(val calls: List<FunctionCall>) : RealtimeEvent
    data class ToolCallCancellation(val ids: List<String>) : RealtimeEvent
    data class GoAway(val timeLeft: String?) : RealtimeEvent
    data class Closed(val code: Int, val reason: String) : RealtimeEvent
    data class Error(val message: String, val cause: Throwable? = null) : RealtimeEvent
}

/** Model-agnostic full-duplex realtime session. `send*` return false when no socket is open. */
interface RealtimeProvider {
    val events: SharedFlow<RealtimeEvent>

    /** Opens the session and suspends until the server confirms setup; throws on failure/timeout. */
    suspend fun connect(config: RealtimeConfig)

    /** 16 kHz, 16-bit LE, mono PCM. */
    fun sendAudioPcm16k(pcm: ByteArray): Boolean
    fun sendImageJpeg(jpeg: ByteArray): Boolean

    /**
     * An image as ordered conversation content (`clientContent`), unlike [sendImageJpeg] whose
     * realtime frame is taken into the context asynchronously. [turnComplete] true asks for an answer.
     */
    fun sendImageContent(jpeg: ByteArray, text: String? = null, turnComplete: Boolean = false): Boolean
    fun sendToolResponse(responses: List<ToolResponse>): Boolean
    fun sendTextPrompt(text: String): Boolean
    fun disconnect()
}
