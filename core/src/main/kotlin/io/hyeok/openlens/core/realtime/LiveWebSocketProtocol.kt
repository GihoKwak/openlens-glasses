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
    const val LIVE_MODEL = "models/gemini-live-1"
    const val FALLBACK_LIVE_MODEL = "models/gemini-4-live"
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
        const val KEEP_SNAPSHOT = "keep_snapshot"
        const val START_VIDEO = "start_video"
        const val SET_TIMER = "set_timer"
        const val SET_ALARM = "set_alarm"
        const val CONTROL_MEDIA = "control_media"
        const val ADJUST_VOLUME = "adjust_volume"
        const val TOGGLE_FLASHLIGHT = "toggle_flashlight"
        const val OPEN_APP = "open_app"
        const val MAKE_CALL = "make_call"
        const val SEND_SMS = "send_sms"
        const val GET_DEVICE_STATUS = "get_device_status"
        const val END_CONVERSATION = "end_conversation"
        const val WEB_SEARCH = "web_search"
    }

    private class Param(val name: String, val type: String, val description: String, val enum: List<String>? = null)

    val functionDeclarations: JsonArray = buildFunctionDeclarations(includeWebSearch = false)

    /** [behavior] non-null stamps `behavior` on every declaration (see [RealtimeConfig.functionBehavior]). */
    fun buildFunctionDeclarations(includeWebSearch: Boolean, behavior: String? = null): JsonArray {
        val plain = buildPlainFunctionDeclarations(includeWebSearch)
        if (behavior.isNullOrBlank()) return plain
        return JsonArray(plain.map { decl -> JsonObject((decl as JsonObject) + ("behavior" to JsonPrimitive(behavior))) })
    }

    private fun buildPlainFunctionDeclarations(includeWebSearch: Boolean): JsonArray = buildJsonArray {
        fn(
            Tools.CAPTURE_SNAPSHOT,
            "Takes ONE fresh first-person photo (960x720) with the smart glasses camera and delivers it to you. Call it once for each user request that needs eyes on the current scene (what is this, read/translate this, what is in front of me, how does it look) while continuous video is off. A photo is a single past instant and goes stale as soon as the user moves, so take a new one for every new visual question instead of answering from an older photo. Never call it twice for the same request, never call it again after answering, and never claim to look or see without calling it.",
            Param("prompt", "STRING", "What to look for or inspect in the captured glasses view.")
        )
        fn(
            Tools.START_LIVE_VISION,
            "MUST call this to turn ON continuous real-time camera streaming (Wi-Fi Direct RTSP 1fps HD) from the smart glasses whenever the user asks to turn on the camera, watch continuously, see live video/scenery, or guide them in real time."
        )
        fn(
            Tools.STOP_LIVE_VISION,
            "Turn OFF continuous real-time camera streaming on the smart glasses to save battery."
        )
        fn(
            Tools.START_NAVIGATION,
            "Start turn-by-turn navigation on the paired phone/tablet (Naver Map or Google Maps).",
            Param("destination", "STRING", "Place name or address."),
            Param("mode", "STRING", "Travel mode.", listOf("walking", "driving", "transit", "cycling")),
            required = listOf("destination")
        )
        fn(
            Tools.SAVE_NOTE,
            "Save a text note or memo to the user's local OpenLens log.",
            Param("text", "STRING", "Note content."),
            required = listOf("text")
        )
        fn(
            Tools.ADD_CALENDAR_EVENT,
            "Add an event to the user's calendar app.",
            Param("title", "STRING", "Event title."),
            Param("start", "STRING", "Start time, ISO-8601 with offset."),
            Param("end", "STRING", "End time, ISO-8601 with offset."),
            Param("location", "STRING", "Optional location."),
            required = listOf("title", "start")
        )
        fn(
            Tools.TAKE_PHOTO,
            "Take a full-resolution 8MP photo and save it directly to the smart glasses internal storage (when the user explicitly asks to take/save a photo, not just look)."
        )
        fn(
            Tools.KEEP_SNAPSHOT,
            "Keeps the most recent snapshot permanently by copying it to the phone gallery (album OpenLens). Snapshots are otherwise deleted automatically after the retention period. Call when the user asks to keep, save or not delete the picture you just looked at (\"이 사진 보관해 줘\", \"방금 거 저장해 둬\")."
        )
        fn(
            Tools.START_VIDEO,
            "Start or stop recording a video saved to the smart glasses internal storage.",
            Param("durationSeconds", "INTEGER", "Optional recording length in seconds.")
        )
        fn(
            Tools.SET_TIMER,
            "Start a countdown timer on the paired phone/tablet (e.g., \"3분 타이머 맞춰줘\").",
            Param("seconds", "INTEGER", "Duration in seconds (e.g., 180 for 3 minutes)."),
            Param("label", "STRING", "Optional timer label."),
            required = listOf("seconds")
        )
        fn(
            Tools.SET_ALARM,
            "Set an alarm on the paired phone/tablet (e.g., \"내일 아침 7시 알람 맞춰줘\").",
            Param("hour", "INTEGER", "Hour in 24-hour format (0-23)."),
            Param("minute", "INTEGER", "Minute (0-59)."),
            Param("label", "STRING", "Optional alarm label."),
            required = listOf("hour", "minute")
        )
        fn(
            Tools.CONTROL_MEDIA,
            "Control music or media playback on the paired phone/tablet (play, pause, next track, previous track, stop).",
            Param("action", "STRING", "Playback action.", listOf("play", "pause", "toggle", "next", "previous", "stop")),
            required = listOf("action")
        )
        fn(
            Tools.ADJUST_VOLUME,
            "Adjust media volume on the paired phone/tablet (up, down, mute, or set specific percent 0-100).",
            Param("action", "STRING", "Volume action.", listOf("up", "down", "mute", "set")),
            Param("percent", "INTEGER", "Target volume 0-100 when action is 'set'."),
            required = listOf("action")
        )
        fn(
            Tools.TOGGLE_FLASHLIGHT,
            "Turn the paired phone/tablet rear camera flashlight ON or OFF.",
            Param("enabled", "BOOLEAN", "true to turn on, false to turn off."),
            required = listOf("enabled")
        )
        fn(
            Tools.OPEN_APP,
            "Launch an installed app on the paired phone/tablet by its common name (e.g., YouTube, KakaoTalk, Naver, Spotify, Camera, Settings, Notes).",
            Param("appName", "STRING", "App name in Korean or English."),
            required = listOf("appName")
        )
        fn(
            Tools.MAKE_CALL,
            "Open the phone dialer with a phone number ready to call.",
            Param("phoneNumber", "STRING", "Phone number digits to dial."),
            required = listOf("phoneNumber")
        )
        fn(
            Tools.SEND_SMS,
            "Open the SMS composer prefilled with recipient number and message body.",
            Param("phoneNumber", "STRING", "Recipient phone number."),
            Param("message", "STRING", "Text message body."),
            required = listOf("phoneNumber", "message")
        )
        fn(
            Tools.GET_DEVICE_STATUS,
            "Check current phone battery level, charging state, glasses battery level, and current media volume."
        )
        fn(
            Tools.END_CONVERSATION,
            "End and close the current AI voice conversation when the user clearly says they are done (e.g., \"대화 끝\", \"그만\", \"종료해 줘\", \"이제 꺼 줘\", \"고마워 잘 있어\")."
        )
        if (includeWebSearch) {
            fn(
                Tools.WEB_SEARCH,
                "Search Google for up-to-date real-time information (weather, news, prices, sports scores, schedules, current facts).",
                Param("query", "STRING", "Search query in the user's language."),
                required = listOf("query"),
            )
        }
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

    fun isLive1Model(modelId: String?): Boolean =
        modelId?.removePrefix("models/")?.equals("gemini-live-1", ignoreCase = true) == true

    fun isFourLiveModel(modelId: String?): Boolean =
        modelId?.removePrefix("models/")?.equals("gemini-4-live", ignoreCase = true) == true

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
                    config.thinkingLevel?.takeIf { it.isNotBlank() }?.let { level ->
                        putJsonObject("thinkingConfig") { put("thinkingLevel", level) }
                    }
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
            config.startOfSpeechSensitivity?.takeIf { it.isNotBlank() }?.let { sens ->
                putJsonObject("realtimeInputConfig") {
                    putJsonObject("automaticActivityDetection") { put("startOfSpeechSensitivity", sens) }
                }
            }
            if (!config.translateMode && config.proactiveVideo) {
                // proactiveVideo requires proactiveAudio; never send proactiveAudio=false (gemini-4-live rejects it).
                putJsonObject("proactivity") {
                    put("proactiveAudio", true)
                    put("proactiveVideo", true)
                }
            }
            putJsonObject("inputAudioTranscription") {}
            putJsonObject("outputAudioTranscription") {}
            if (!config.translateMode && config.enableContextCompression) {
                putJsonObject("contextWindowCompression") {
                    putJsonObject("slidingWindow") {}
                }
            }
            if (!config.translateMode && config.enableTools) {
                putJsonArray("tools") {
                    if (config.enableGoogleSearch) addJsonObject { putJsonObject("googleSearch") {} }
                    if (!config.functionDeclarationsOff) {
                        val decls = buildFunctionDeclarations(
                            includeWebSearch = config.enableWebSearchTool && !config.enableGoogleSearch,
                            behavior = config.functionBehavior,
                        )
                        addJsonObject { put("functionDeclarations", decls) }
                    }
                }
            }
        }
    }

    fun setupMessage(config: RealtimeConfig): String = setupJson(config).toString()

    /** `realtimeInput.audio` (the older `mediaChunks` array is deprecated). */
    fun audioMessage(pcm16k: ByteArray): String = realtimeBlob("audio", AUDIO_MIME, pcm16k)

    /** `realtimeInput.video`: still images go through the video channel, at most ~1 per second. */
    fun imageMessage(jpeg: ByteArray): String = realtimeBlob("video", JPEG_MIME, jpeg)

    private fun realtimeBlob(field: String, mimeType: String, data: ByteArray): String = buildJsonObject {
        putJsonObject("realtimeInput") {
            putJsonObject(field) {
                put("mimeType", mimeType)
                put("data", Base64Codec.encode(data))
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
                        r.imageJpeg?.let { jpeg ->
                            putJsonArray("parts") {
                                addJsonObject {
                                    putJsonObject("inlineData") {
                                        put("mimeType", JPEG_MIME)
                                        put("data", Base64Codec.encode(jpeg))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }.toString()

    /** `clientContent` user turn carrying a JPEG (and optionally text) as ordered conversation content. */
    fun imageContentMessage(jpeg: ByteArray, text: String? = null, turnComplete: Boolean = false): String = buildJsonObject {
        putJsonObject("clientContent") {
            putJsonArray("turns") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        addJsonObject {
                            putJsonObject("inlineData") {
                                put("mimeType", JPEG_MIME)
                                put("data", Base64Codec.encode(jpeg))
                            }
                        }
                        text?.takeIf { it.isNotBlank() }?.let { t -> addJsonObject { put("text", t) } }
                    }
                }
            }
            put("turnComplete", turnComplete)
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
        // The reference documents function calls as a top-level `toolCall`; calls embedded in
        // `modelTurn.parts[].functionCall` are accepted too so neither shape is silently dropped.
        val calls = mutableListOf<FunctionCall>()
        root.obj("serverContent")?.let { sc ->
            sc.obj("modelTurn")?.arr("parts")?.forEach { element ->
                val part = element as? JsonObject ?: return@forEach
                if (part.bool("thought") == true) return@forEach
                part.obj("inlineData")?.let { d ->
                    d.str("data")?.let { add(RealtimeEvent.ModelAudio(Base64Codec.decode(it), d.str("mimeType").orEmpty())) }
                }
                part.str("text")?.let { add(RealtimeEvent.ModelText(it)) }
                part.obj("functionCall")?.toFunctionCall()?.let { calls += it }
            }
            sc.obj("inputTranscription")?.str("text")?.let { add(RealtimeEvent.InputTranscription(it)) }
            sc.obj("outputTranscription")?.str("text")?.let { add(RealtimeEvent.OutputTranscription(it)) }
            if (sc.bool("interrupted") == true) add(RealtimeEvent.Interrupted)
            sc.str("interactionStatus")?.let { add(RealtimeEvent.InteractionStatus(it)) }
            if (sc.bool("turnComplete") == true) add(RealtimeEvent.TurnComplete)
        }
        root.obj("toolCall")?.arr("functionCalls")?.forEach { e ->
            val call = (e as? JsonObject)?.toFunctionCall() ?: return@forEach
            if (call.id == null || calls.none { it.id == call.id }) calls += call
        }
        if (calls.isNotEmpty()) add(RealtimeEvent.ToolCall(calls))
        root.obj("toolCallCancellation")?.arr("ids")
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            ?.let { add(RealtimeEvent.ToolCallCancellation(it)) }
        root.obj("goAway")?.let { add(RealtimeEvent.GoAway(it.str("timeLeft"))) }
    }

    private fun JsonObject.toFunctionCall(): FunctionCall? {
        val name = str("name") ?: return null
        return FunctionCall(str("id"), name, obj("args") ?: JsonObject(emptyMap()))
    }

    /**
     * Diagnostics: one wire message with base64 media payloads replaced by their length. Returns
     * null for server messages that carry nothing but model audio, so a log is not flooded.
     */
    fun wireLogLine(text: String): String? {
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return text.take(WIRE_LOG_MAX)
        val sc = root.obj("serverContent")
        if (root.size == 1 && sc != null && sc.size == 1) {
            val parts = sc.obj("modelTurn")?.arr("parts")
            if (parts != null && parts.all { p -> (p as? JsonObject)?.let { it.size == 1 && "inlineData" in it } == true }) {
                return null
            }
        }
        return BASE64_DATA.replace(text) { m -> "\"data\":\"<${m.groupValues[1].length} b64 chars>\"" }.take(WIRE_LOG_MAX)
    }

    private const val WIRE_LOG_MAX = 12_000
    private val BASE64_DATA = Regex("\"data\"\\s*:\\s*\"([A-Za-z0-9+/=_-]{48,})\"")

    /** `realtimeInput.text`: text typed/injected into the realtime stream (same path as live audio). */
    fun realtimeTextMessage(text: String): String = buildJsonObject {
        putJsonObject("realtimeInput") { put("text", text) }
    }.toString()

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
