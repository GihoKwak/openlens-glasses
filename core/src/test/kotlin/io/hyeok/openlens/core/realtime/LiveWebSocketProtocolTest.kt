// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.realtime

import io.hyeok.openlens.core.Base64Codec
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

class LiveWebSocketProtocolTest {
    private val live = RealtimeConfig(
        apiKey = "test-key",
        systemInstruction = "You are a helpful assistant.",
        voiceName = "VoiceA",
    )
    private val translate = RealtimeConfig(apiKey = "test-key", translateMode = true, translateTargetLang = "ko")

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun JsonObject.o(key: String) = getValue(key).jsonObject
    private fun JsonObject.s(key: String) = getValue(key).jsonPrimitive.content

    @Test
    fun `builds exact v1beta url`() {
        assertEquals(
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=test-key",
            LiveWebSocketProtocol.url("test-key"),
        )
        assertTrue(LiveWebSocketProtocol.url("a+b/c=").endsWith("?key=a%2Bb%2Fc%3D"))
        assertFalse("test-key" in live.toString())
    }

    @Test
    fun `standard setup`() {
        val setup = json(LiveWebSocketProtocol.setupMessage(live)).o("setup")
        assertEquals("models/gemini-live-1", setup.s("model"))
        val gen = setup.o("generationConfig")
        assertEquals(listOf("AUDIO"), gen.getValue("responseModalities").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("VoiceA", gen.o("speechConfig").o("voiceConfig").o("prebuiltVoiceConfig").s("voiceName"))
        // Default leaves thinking to the server (MINIMAL): explicit LOW is opted in by the app layer.
        assertFalse("thinkingConfig" in gen)
        val explicit = json(LiveWebSocketProtocol.setupMessage(live.copy(thinkingLevel = "MINIMAL"))).o("setup").o("generationConfig")
        assertEquals("MINIMAL", explicit.o("thinkingConfig").s("thinkingLevel"))
        assertFalse("translationConfig" in gen)
        assertEquals("You are a helpful assistant.", setup.o("systemInstruction").getValue("parts").jsonArray[0].jsonObject.s("text"))
        assertEquals(JsonObject(emptyMap()), setup.o("inputAudioTranscription"))
        assertEquals(JsonObject(emptyMap()), setup.o("outputAudioTranscription"))
        assertEquals(JsonObject(emptyMap()), setup.o("contextWindowCompression").o("slidingWindow"))

        val tools = setup.getValue("tools").jsonArray.map { it.jsonObject }
        assertEquals(JsonObject(emptyMap()), tools[0].o("googleSearch"))
        val declarations = tools[1].getValue("functionDeclarations").jsonArray.map { it.jsonObject }
        assertEquals(
            listOf(
                "capture_snapshot", "start_live_vision", "stop_live_vision", "start_navigation", "save_note",
                "add_calendar_event", "take_photo", "keep_snapshot", "start_video",
                "set_timer", "set_alarm", "control_media", "adjust_volume", "toggle_flashlight",
                "open_app", "make_call", "send_sms", "get_device_status", "end_conversation",
            ),
            declarations.map { it.s("name") },
        )
        val nav = declarations.first { it.s("name") == "start_navigation" }.o("parameters")
        assertEquals("OBJECT", nav.s("type"))
        assertEquals(listOf("destination"), nav.getValue("required").jsonArray.map { it.jsonPrimitive.content })
        assertFalse("parameters" in declarations.first { it.s("name") == "take_photo" })
    }

    @Test
    fun `image can travel as ordered content or inside a function response`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val content = json(LiveWebSocketProtocol.imageContentMessage(jpeg)).o("clientContent")
        assertEquals("false", content.getValue("turnComplete").jsonPrimitive.content)
        val part = content.getValue("turns").jsonArray[0].jsonObject.getValue("parts").jsonArray[0].jsonObject.o("inlineData")
        assertEquals("image/jpeg", part.s("mimeType"))

        val response = json(
            LiveWebSocketProtocol.toolResponseMessage(
                listOf(ToolResponse("call-1", "capture_snapshot", buildJsonObject { put("ok", true) }, imageJpeg = jpeg))
            )
        ).o("toolResponse").getValue("functionResponses").jsonArray[0].jsonObject
        assertEquals("image/jpeg", response.getValue("parts").jsonArray[0].jsonObject.o("inlineData").s("mimeType"))
        val plain = json(
            LiveWebSocketProtocol.toolResponseMessage(listOf(ToolResponse("call-1", "save_note", buildJsonObject { put("ok", true) })))
        ).o("toolResponse").getValue("functionResponses").jsonArray[0].jsonObject
        assertFalse("parts" in plain)
    }

    @Test
    fun `setup options`() {
        val noTools = json(LiveWebSocketProtocol.setupMessage(live.copy(enableTools = false))).o("setup")
        assertFalse("tools" in noTools)

        val quiet = json(LiveWebSocketProtocol.setupMessage(RealtimeConfig(apiKey = "k", quietMode = true))).o("setup")
        val text = quiet.o("systemInstruction").getValue("parts").jsonArray[0].jsonObject.s("text")
        assertEquals(LiveWebSocketProtocol.QUIET_MODE_INSTRUCTION, text)
        assertFalse("speechConfig" in quiet.o("generationConfig"))

        assertEquals("models/custom-live", LiveWebSocketProtocol.resolveModel(live.copy(modelId = "custom-live")))
        assertEquals("models/x", LiveWebSocketProtocol.resolveModel(live.copy(modelId = "models/x")))
        assertTrue(LiveWebSocketProtocol.isLive1Model("gemini-live-1"))
        assertTrue(LiveWebSocketProtocol.isLive1Model("models/gemini-live-1"))
        assertFalse(LiveWebSocketProtocol.isLive1Model("gemini-4-live"))
        assertTrue(LiveWebSocketProtocol.isFourLiveModel("models/gemini-4-live"))

        val noCompression = json(LiveWebSocketProtocol.setupMessage(live.copy(enableContextCompression = false))).o("setup")
        assertFalse("contextWindowCompression" in noCompression)
    }

    @Test
    fun `translate setup has translationConfig and no tools`() {
        val setup = json(LiveWebSocketProtocol.setupMessage(translate.copy(enableTools = true))).o("setup")
        assertEquals("models/gemini-4-live-translate", setup.s("model"))
        val gen = setup.o("generationConfig")
        val tc = gen.o("translationConfig")
        assertEquals("ko", tc.s("targetLanguageCode"))
        assertTrue(tc.getValue("echoTargetLanguage").jsonPrimitive.boolean)
        assertFalse("thinkingConfig" in gen)
        assertFalse("contextWindowCompression" in setup)
        assertFalse("tools" in setup)
        assertFalse("systemInstruction" in setup)
    }

    @Test
    fun `proactivity is sent only when proactive video is on and never for translate`() {
        val on = json(LiveWebSocketProtocol.setupMessage(RealtimeConfig(apiKey = "k", proactiveVideo = true))).o("setup")
        val p = on.o("proactivity")
        assertTrue(p.getValue("proactiveAudio").jsonPrimitive.boolean)
        assertTrue(p.getValue("proactiveVideo").jsonPrimitive.boolean)
        assertFalse("proactivity" in json(LiveWebSocketProtocol.setupMessage(RealtimeConfig(apiKey = "k"))).o("setup"))
        val tr = RealtimeConfig(apiKey = "k", translateMode = true, proactiveVideo = true)
        assertFalse("proactivity" in json(LiveWebSocketProtocol.setupMessage(tr)).o("setup"))
        val vad = json(LiveWebSocketProtocol.setupMessage(RealtimeConfig(apiKey = "k", startOfSpeechSensitivity = "START_SENSITIVITY_LOW"))).o("setup")
        assertEquals("START_SENSITIVITY_LOW", vad.o("realtimeInputConfig").o("automaticActivityDetection").s("startOfSpeechSensitivity"))
        val noSearch = json(LiveWebSocketProtocol.setupMessage(RealtimeConfig(apiKey = "k", enableGoogleSearch = false))).o("setup")
        assertFalse("googleSearch" in noSearch.toString())
        assertFalse("web_search" in noSearch.toString())

        val bridged = json(
            LiveWebSocketProtocol.setupMessage(
                RealtimeConfig(apiKey = "k", enableGoogleSearch = false, enableWebSearchTool = true),
            ),
        ).o("setup")
        assertFalse("googleSearch" in bridged.toString())
        assertTrue("web_search" in bridged.toString())
    }

    @Test
    fun `realtime input audio and video blobs`() {
        val pcm = ByteArray(640) { it.toByte() }
        val audio = json(LiveWebSocketProtocol.audioMessage(pcm)).o("realtimeInput").o("audio")
        assertEquals("audio/pcm;rate=16000", audio.s("mimeType"))
        assertContentEquals(pcm, Base64Codec.decode(audio.s("data")))

        val jpeg = byteArrayOf(-1, -40, 1, 2, -1, -39)
        val image = json(LiveWebSocketProtocol.imageMessage(jpeg)).o("realtimeInput").o("video")
        assertEquals("image/jpeg", image.s("mimeType"))
        assertContentEquals(jpeg, Base64Codec.decode(image.s("data")))
    }

    @Test
    fun `tool response and text prompt`() {
        val msg = json(
            LiveWebSocketProtocol.toolResponseMessage(
                listOf(ToolResponse("call-1", "save_note", buildJsonObject { put("ok", true) })),
            ),
        )
        val r = msg.o("toolResponse").getValue("functionResponses").jsonArray.single().jsonObject
        assertEquals("call-1", r.s("id"))
        assertEquals("save_note", r.s("name"))
        assertTrue(r.o("response").getValue("ok").jsonPrimitive.boolean)

        val text = json(LiveWebSocketProtocol.textMessage("What is this?")).o("clientContent")
        val turn = text.getValue("turns").jsonArray.single().jsonObject
        assertEquals("user", turn.s("role"))
        assertEquals("What is this?", turn.getValue("parts").jsonArray.single().jsonObject.s("text"))
        assertTrue(text.getValue("turnComplete").jsonPrimitive.boolean)
    }

    @Test
    fun `parses setupComplete and server content in order`() {
        assertEquals(listOf(RealtimeEvent.SetupComplete), LiveWebSocketProtocol.parseServerMessage("""{"setupComplete":{}}"""))

        val pcm = ByteArray(48) { it.toByte() }
        val events = LiveWebSocketProtocol.parseServerMessage(
            """{"serverContent":{
                "modelTurn":{"parts":[
                    {"thought":true,"text":"internal"},
                    {"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"${Base64Codec.encode(pcm)}"}},
                    {"text":"hello"}]},
                "inputTranscription":{"text":"what is that"},
                "outputTranscription":{"text":"hello"},
                "turnComplete":true}}""",
        )
        assertEquals(5, events.size)
        assertEquals(RealtimeEvent.TurnComplete, events[4])
        val audio = assertIs<RealtimeEvent.ModelAudio>(events[0])
        assertContentEquals(pcm, audio.data)
        assertEquals(24000, audio.sampleRate)
        assertEquals(RealtimeEvent.ModelText("hello"), events[1])
        assertEquals(RealtimeEvent.InputTranscription("what is that"), events[2])
        assertEquals(RealtimeEvent.OutputTranscription("hello"), events[3])
    }

    @Test
    fun `combined message keeps content before turnComplete`() {
        val events = LiveWebSocketProtocol.parseServerMessage(
            """{"serverContent":{"modelTurn":{"parts":[{"text":"a"}]},"turnComplete":true}}""",
        )
        assertEquals(listOf(RealtimeEvent.ModelText("a"), RealtimeEvent.TurnComplete), events)
    }

    @Test
    fun `parses interruption, transcription-only and turnComplete`() {
        assertEquals(
            listOf(RealtimeEvent.Interrupted),
            LiveWebSocketProtocol.parseServerMessage("""{"serverContent":{"interrupted":true}}"""),
        )
        assertEquals(
            listOf(RealtimeEvent.OutputTranscription("안녕하세요"), RealtimeEvent.TurnComplete),
            LiveWebSocketProtocol.parseServerMessage("""{"serverContent":{"outputTranscription":{"text":"안녕하세요"},"turnComplete":true}}"""),
        )
        assertEquals(
            listOf(RealtimeEvent.InputTranscription("hi")),
            LiveWebSocketProtocol.parseServerMessage("""{"serverContent":{"inputTranscription":{"text":"hi"}}}"""),
        )
    }

    @Test
    fun `parses tool calls and cancellations`() {
        val events = LiveWebSocketProtocol.parseServerMessage(
            """{"toolCall":{"functionCalls":[
                {"id":"fc-1","name":"capture_snapshot","args":{"prompt":"read the sign"}},
                {"id":"fc-2","name":"start_video","args":{"durationSeconds":15}},
                {"name":"stop_live_vision"}]}}""",
        )
        val calls = assertIs<RealtimeEvent.ToolCall>(events.single()).calls
        assertEquals(listOf("capture_snapshot", "start_video", "stop_live_vision"), calls.map { it.name })
        assertEquals("fc-1", calls[0].id)
        assertEquals("read the sign", calls[0].args.getValue("prompt").jsonPrimitive.content)
        assertEquals(15, calls[1].args.getValue("durationSeconds").jsonPrimitive.int)
        assertNull(calls[2].id)
        assertEquals(JsonObject(emptyMap()), calls[2].args)

        assertEquals(
            listOf(RealtimeEvent.ToolCallCancellation(listOf("fc-1"))),
            LiveWebSocketProtocol.parseServerMessage("""{"toolCallCancellation":{"ids":["fc-1"]}}"""),
        )
        assertEquals(
            listOf(RealtimeEvent.GoAway("10s")),
            LiveWebSocketProtocol.parseServerMessage("""{"goAway":{"timeLeft":"10s"}}"""),
        )
    }

    @Test
    fun `parses function calls embedded in model turn parts without duplicating top-level ones`() {
        val embedded = LiveWebSocketProtocol.parseServerMessage(
            """{"serverContent":{"modelTurn":{"parts":[{"functionCall":{"id":"fc-9","name":"take_photo","args":{}}}]}}}""",
        )
        assertEquals(listOf("take_photo"), assertIs<RealtimeEvent.ToolCall>(embedded.single()).calls.map { it.name })

        val both = LiveWebSocketProtocol.parseServerMessage(
            """{"serverContent":{"modelTurn":{"parts":[{"functionCall":{"id":"fc-9","name":"take_photo"}}]}},
                "toolCall":{"functionCalls":[{"id":"fc-9","name":"take_photo"},{"id":"fc-10","name":"save_note"}]}}""",
        )
        assertEquals(listOf("fc-9", "fc-10"), assertIs<RealtimeEvent.ToolCall>(both.single()).calls.map { it.id })
    }

    @Test
    fun `reports interaction status before turn complete`() {
        val events = LiveWebSocketProtocol.parseServerMessage(
            """{"serverContent":{"turnComplete":true,"interactionStatus":"IN_PROGRESS"}}""",
        )
        assertEquals(listOf(RealtimeEvent.InteractionStatus("IN_PROGRESS"), RealtimeEvent.TurnComplete), events)
        assertTrue(assertIs<RealtimeEvent.InteractionStatus>(events.first()).inProgress)
        assertFalse(RealtimeEvent.InteractionStatus("IDLE").inProgress)
    }

    @Test
    fun `function behavior is stamped on every declaration only when configured`() {
        fun decls(config: RealtimeConfig) = LiveWebSocketProtocol.setupJson(config).o("setup")
            .getValue("tools").jsonArray.map { it.jsonObject }
            .first { "functionDeclarations" in it }.getValue("functionDeclarations").jsonArray.map { it.jsonObject }

        val plain = decls(live.copy(enableGoogleSearch = false))
        assertTrue(plain.isNotEmpty() && plain.none { "behavior" in it })

        val stamped = decls(live.copy(enableGoogleSearch = false, enableWebSearchTool = true, functionBehavior = "NON_BLOCKING"))
        assertEquals(plain.size + 1, stamped.size)
        assertTrue(stamped.all { it.s("behavior") == "NON_BLOCKING" })
        assertEquals(plain.map { it.s("name") }, stamped.map { it.s("name") }.dropLast(1))
    }

    @Test
    fun `wire log line masks media and drops pure audio messages`() {
        val audio = Base64Codec.encode(ByteArray(120) { 7 })
        assertNull(
            LiveWebSocketProtocol.wireLogLine(
                """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$audio"}}]}}}""",
            ),
        )
        val mixed = LiveWebSocketProtocol.wireLogLine(
            """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm","data":"$audio"}}]},"turnComplete":true}}""",
        )!!
        assertFalse(audio in mixed)
        assertTrue("<${audio.length} b64 chars>" in mixed && "turnComplete" in mixed)
        val call = """{"toolCall":{"functionCalls":[{"id":"fc-1","name":"take_photo"}]}}"""
        assertEquals(call, LiveWebSocketProtocol.wireLogLine(call))
        assertEquals("not json", LiveWebSocketProtocol.wireLogLine("not json"))
        assertEquals(
            """{"realtimeInput":{"text":"hi"}}""",
            LiveWebSocketProtocol.realtimeTextMessage("hi"),
        )
    }

    @Test
    fun `tolerates unknown and malformed messages`() {
        assertTrue(LiveWebSocketProtocol.parseServerMessage("""{"usageMetadata":{"totalTokenCount":5}}""").isEmpty())
        assertIs<RealtimeEvent.Error>(LiveWebSocketProtocol.parseServerMessage("not json").single())
        assertIs<RealtimeEvent.Error>(LiveWebSocketProtocol.parseServerMessage("[1,2]").single())
    }
}
