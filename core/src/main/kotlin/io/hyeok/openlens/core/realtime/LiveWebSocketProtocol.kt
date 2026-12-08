// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.realtime

import io.hyeok.openlens.core.Base64Codec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Wire format of the v1beta `BidiGenerateContent` Live WebSocket (pure functions, no I/O). */
object LiveWebSocketProtocol {
    const val ENDPOINT =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val LIVE_MODEL = "models/gemini-4-live"
    const val TRANSLATE_MODEL = "models/gemini-4-live-translate"
    const val AUDIO_MIME = "audio/pcm;rate=16000"
    const val JPEG_MIME = "image/jpeg"
    const val QUIET_MODE_INSTRUCTION =
        "Quiet mode: answer in one short sentence and stay silent unless directly addressed."

    object Tools {
        const val CAPTURE_SNAPSHOT = "capture_snapshot"
        const val START_LIVE_VISION = "start_live_vision"
        const val STOP_LIVE_VISION = "stop_live_vision"
        const val START_NAVIGATION = "start_navigation"
        const val SAVE_NOTE = "save_note"
        const val ADD_CALENDAR_EVENT = "add_calendar_event"
        const val TAKE_PHOTO = "take_photo"
        const val START_VIDEO = "start_video"
        const val TRIGGER_HA_WEBHOOK = "trigger_ha_webhook"
    }

    private class Param(val name: String, val type: String, val description: String, val enum: List<String>? = null)

    val functionDeclarations: JsonArray = buildJsonArray {
        fn(Tools.CAPTURE_SNAPSHOT, "Capture a still image from the glasses camera to answer a question about what the user sees.",
            Param("prompt", "STRING", "What to look for in the image."))
        fn(Tools.START_LIVE_VISION, "Start continuous camera streaming for ongoing visual assistance.")
        fn(Tools.STOP_LIVE_VISION, "Stop continuous camera streaming.")
        fn(Tools.START_NAVIGATION, "Start turn-by-turn navigation on the phone.",
            Param("destination", "STRING", "Place name or address."),
            Param("mode", "STRING", "Travel mode.", listOf("walking", "driving", "transit", "cycling")),
            required = listOf("destination"))
        fn(Tools.SAVE_NOTE, "Save a text note to the user's local conversation log.",
            Param("text", "STRING", "Note content."), required = listOf("text"))
        fn(Tools.ADD_CALENDAR_EVENT, "Add an event to the user's calendar.",
            Param("title", "STRING", "Event title."),
            Param("start", "STRING", "Start time, ISO-8601 with offset."),
            Param("end", "STRING", "End time, ISO-8601 with offset."),
            Param("location", "STRING", "Optional location."),
            required = listOf("title", "start"))
        fn(Tools.TAKE_PHOTO, "Take a full-resolution photo saved to the glasses storage.")
        fn(Tools.START_VIDEO, "Start recording a video on the glasses.",
            Param("durationSeconds", "INTEGER", "Optional recording length in seconds."))
        fn(Tools.TRIGGER_HA_WEBHOOK, "Trigger a user-configured home automation webhook.",
            Param("name", "STRING", "Configured webhook name; omit for the default."))
    }

    private fun JsonArrayBuilder.fn(name: String, description: String, vararg params: Param, required: List<String> = emptyList()) =
        addJsonObject {
            put("name", name)
            put("description", description)
            if (params.isNotEmpty()) putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    params.forEach { p ->
                        putJsonObject(p.name) {
                            put("type", p.type)
                            put("description", p.description)
                            p.enum?.let { values -> putJsonArray("enum") { values.forEach { add(it) } } }
                        }
                    }
                }
                if (required.isNotEmpty()) putJsonArray("required") { required.forEach { add(it) } }
            }
        }

    fun url(apiKey: String, endpoint: String = ENDPOINT): String = "$endpoint?key=${percentEncode(apiKey)}"

    fun resolveModel(config: RealtimeConfig): String {
        val id = config.modelId?.takeIf { it.isNotBlank() } ?: return if (config.translateMode) TRANSLATE_MODEL else LIVE_MODEL
        return if (id.startsWith("models/")) id else "models/$id"
    }

    /** Standard mode: audio + voice + LOW thinking + transcripts + tools. Translate mode: translationConfig, no tools. */
    fun setupJson(config: RealtimeConfig): JsonObject = buildJsonObject {
        putJsonObject("setup") {
            put("model", resolveModel(config))
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") { add("AUDIO") }
                if (config.translateMode) {
                    putJsonObject("translationConfig") {
                        put("targetLanguageCode", config.translateTargetLang)
                        put("echoTargetLanguage", true)
                    }
                } else {
                    config.voiceName?.takeIf { it.isNotBlank() }?.let { voice ->
                        putJsonObject("speechConfig") {
                            putJsonObject("voiceConfig") { putJsonObject("prebuiltVoiceConfig") { put("voiceName", voice) } }
                        }
                    }
                    putJsonObject("thinkingConfig") { put("thinkingLevel", "LOW") }
                }
            }
            if (!config.translateMode) {
                val instruction = listOfNotNull(
                    config.systemInstruction?.takeIf { it.isNotBlank() },
                    QUIET_MODE_INSTRUCTION.takeIf { config.quietMode },
                ).joinToString("\n\n")
                if (instruction.isNotEmpty()) {
                    putJsonObject("systemInstruction") { putJsonArray("parts") { addJsonObject { put("text", instruction) } } }
                }
            }
            putJsonObject("inputAudioTranscription") {}
            putJsonObject("outputAudioTranscription") {}
            if (!config.translateMode && config.enableTools) {
                putJsonArray("tools") {
                    addJsonObject { putJsonObject("googleSearch") {} }
                    addJsonObject { put("functionDeclarations", functionDeclarations) }
                }
            }
        }
    }

    fun setupMessage(config: RealtimeConfig): String = setupJson(config).toString()

    fun audioMessage(pcm16k: ByteArray): String = mediaChunk(AUDIO_MIME, pcm16k)

    fun imageMessage(jpeg: ByteArray): String = mediaChunk(JPEG_MIME, jpeg)

    private fun mediaChunk(mimeType: String, data: ByteArray): String = buildJsonObject {
        putJsonObject("realtimeInput") {
            putJsonArray("mediaChunks") {
                addJsonObject {
                    put("mimeType", mimeType)
                    put("data", Base64Codec.encode(data))
                }
            }
        }
    }.toString()

    fun toolResponseMessage(responses: List<ToolResponse>): String = buildJsonObject {
        putJsonObject("toolResponse") {
            putJsonArray("functionResponses") {
                responses.forEach { r ->
                    addJsonObject {
                        r.id?.let { put("id", it) }
                        put("name", r.name)
                        put("response", r.response)
                    }
                }
            }
        }
    }.toString()

    fun textMessage(text: String, turnComplete: Boolean = true): String = buildJsonObject {
        putJsonObject("clientContent") {
            putJsonArray("turns") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") { addJsonObject { put("text", text) } }
                }
            }
            put("turnComplete", turnComplete)
        }
    }.toString()

    /** Maps one server message to events in wire order. Never throws; unknown messages yield an empty list. */
    fun parseServerMessage(text: String): List<RealtimeEvent> = try {
        parse(Json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("not a JSON object"))
    } catch (e: Exception) {
        listOf(RealtimeEvent.Error("Unparseable server message: ${e.message}", e))
    }

    private fun parse(root: JsonObject): List<RealtimeEvent> = buildList {
        if ("setupComplete" in root) add(RealtimeEvent.SetupComplete)
        root.obj("serverContent")?.let { sc ->
            sc.obj("modelTurn")?.arr("parts")?.forEach { element ->
                val part = element as? JsonObject ?: return@forEach
                if (part.bool("thought") == true) return@forEach
                part.obj("inlineData")?.let { d ->
                    d.str("data")?.let { add(RealtimeEvent.ModelAudio(Base64Codec.decode(it), d.str("mimeType").orEmpty())) }
                }
                part.str("text")?.let { add(RealtimeEvent.ModelText(it)) }
            }
            sc.obj("inputTranscription")?.str("text")?.let { add(RealtimeEvent.InputTranscription(it)) }
            sc.obj("outputTranscription")?.str("text")?.let { add(RealtimeEvent.OutputTranscription(it)) }
            if (sc.bool("interrupted") == true) add(RealtimeEvent.Interrupted)
            if (sc.bool("turnComplete") == true) add(RealtimeEvent.TurnComplete)
        }
        root.obj("toolCall")?.arr("functionCalls")
            ?.mapNotNull { e ->
                val f = e as? JsonObject ?: return@mapNotNull null
                val name = f.str("name") ?: return@mapNotNull null
                FunctionCall(f.str("id"), name, f.obj("args") ?: JsonObject(emptyMap()))
            }
            ?.takeIf { it.isNotEmpty() }
            ?.let { add(RealtimeEvent.ToolCall(it)) }
        root.obj("toolCallCancellation")?.arr("ids")
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            ?.let { add(RealtimeEvent.ToolCallCancellation(it)) }
        root.obj("goAway")?.let { add(RealtimeEvent.GoAway(it.str("timeLeft"))) }
    }

    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.arr(key: String) = this[key] as? JsonArray
    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun percentEncode(s: String): String = buildString {
        for (b in s.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            val ch = Char(c)
            if (c < 0x80 && (ch.isLetterOrDigit() || ch in "-._~")) append(ch)
            else append('%').append(c.toString(16).uppercase().padStart(2, '0'))
        }
    }
}
