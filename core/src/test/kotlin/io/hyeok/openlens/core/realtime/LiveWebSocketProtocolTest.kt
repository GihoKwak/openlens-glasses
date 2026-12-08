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
        assertEquals("models/gemini-4-live", setup.s("model"))
        val gen = setup.o("generationConfig")
        assertEquals(listOf("AUDIO"), gen.getValue("responseModalities").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("VoiceA", gen.o("speechConfig").o("voiceConfig").o("prebuiltVoiceConfig").s("voiceName"))
        assertEquals("LOW", gen.o("thinkingConfig").s("thinkingLevel"))
        assertFalse("translationConfig" in gen)
        assertEquals("You are a helpful assistant.", setup.o("systemInstruction").getValue("parts").jsonArray[0].jsonObject.s("text"))
        assertEquals(JsonObject(emptyMap()), setup.o("inputAudioTranscription"))
        assertEquals(JsonObject(emptyMap()), setup.o("outputAudioTranscription"))

        val tools = setup.getValue("tools").jsonArray.map { it.jsonObject }
        assertEquals(JsonObject(emptyMap()), tools[0].o("googleSearch"))
        val declarations = tools[1].getValue("functionDeclarations").jsonArray.map { it.jsonObject }
        assertEquals(
            listOf(
                "capture_snapshot", "start_live_vision", "stop_live_vision", "start_navigation", "save_note",
                "add_calendar_event", "take_photo", "start_video", "trigger_ha_webhook",
            ),
            declarations.map { it.s("name") },
        )
        val nav = declarations.first { it.s("name") == "start_navigation" }.o("parameters")
        assertEquals("OBJECT", nav.s("type"))
        assertEquals(listOf("destination"), nav.getValue("required").jsonArray.map { it.jsonPrimitive.content })
        assertFalse("parameters" in declarations.first { it.s("name") == "take_photo" })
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
        assertFalse("tools" in setup)
        assertFalse("systemInstruction" in setup)
    }

    @Test
    fun `realtime input media chunks`() {
        val pcm = ByteArray(640) { it.toByte() }
        val audio = json(LiveWebSocketProtocol.audioMessage(pcm)).o("realtimeInput").getValue("mediaChunks").jsonArray.single().jsonObject
        assertEquals("audio/pcm;rate=16000", audio.s("mimeType"))
        assertContentEquals(pcm, Base64Codec.decode(audio.s("data")))

        val jpeg = byteArrayOf(-1, -40, 1, 2, -1, -39)
        val image = json(LiveWebSocketProtocol.imageMessage(jpeg)).o("realtimeInput").getValue("mediaChunks").jsonArray.single().jsonObject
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
    fun `tolerates unknown and malformed messages`() {
        assertTrue(LiveWebSocketProtocol.parseServerMessage("""{"usageMetadata":{"totalTokenCount":5}}""").isEmpty())
        assertIs<RealtimeEvent.Error>(LiveWebSocketProtocol.parseServerMessage("not json").single())
        assertIs<RealtimeEvent.Error>(LiveWebSocketProtocol.parseServerMessage("[1,2]").single())
    }
}
