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
) {
    init {
        require(apiKey.isNotBlank()) { "apiKey must not be blank" }
    }

    override fun toString(): String =
        "RealtimeConfig(apiKey=***, modelId=$modelId, voiceName=$voiceName, translateMode=$translateMode, " +
            "translateTargetLang=$translateTargetLang, enableTools=$enableTools, quietMode=$quietMode)"
}

data class FunctionCall(val id: String?, val name: String, val args: JsonObject)

data class ToolResponse(val id: String?, val name: String, val response: JsonObject)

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
    fun sendToolResponse(responses: List<ToolResponse>): Boolean
    fun sendTextPrompt(text: String): Boolean
    fun disconnect()
}
