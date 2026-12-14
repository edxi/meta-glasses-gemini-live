package com.metagemini.live.gemini

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveProtocolTest {

    @Test
    fun `buildWebSocketUrl encodes api key onto v1beta BidiGenerateContent endpoint`() {
        val url = GeminiLiveProtocol.buildWebSocketUrl("AIzaSyTest+Key=123 ")
        assertTrue(
            url.startsWith(
                "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=",
            ),
        )
        assertTrue(url.endsWith("key=AIzaSyTest%2BKey%3D123"))
    }

    @Test
    fun `buildSetupMessage formats model resource voice and audio transcriptions`() {
        val config = GeminiLiveConfig(
            apiKey = "test-key",
            model = "gemini-2.5-flash-native-audio-preview-12-2025",
            voiceName = "Puck",
            systemInstruction = "Be concise.",
        )

        val json = JSONObject(GeminiLiveProtocol.buildSetupMessage(config))
        val setup = json.getJSONObject("setup")

        assertEquals("models/gemini-2.5-flash-native-audio-preview-12-2025", setup.getString("model"))
        assertTrue(setup.has("inputAudioTranscription"))
        assertTrue(setup.has("outputAudioTranscription"))

        val genConfig = setup.getJSONObject("generationConfig")
        assertEquals("AUDIO", genConfig.getJSONArray("responseModalities").getString(0))
        assertEquals("MEDIA_RESOLUTION_HIGH", genConfig.getString("mediaResolution"))
        assertTrue(setup.getJSONObject("contextWindowCompression").has("slidingWindow"))
        assertEquals(92, config.jpegQuality)
        assertEquals(1280, config.maxVideoDimension)
        val voiceName = genConfig
            .getJSONObject("speechConfig")
            .getJSONObject("voiceConfig")
            .getJSONObject("prebuiltVoiceConfig")
            .getString("voiceName")
        assertEquals("Puck", voiceName)

        val sysText = setup
            .getJSONObject("systemInstruction")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertEquals("Be concise.", sysText)
    }

    @Test
    fun `buildSetupMessage does not double prefix models slash`() {
        val config = GeminiLiveConfig(model = "models/gemini-3.8-live")
        val setup = JSONObject(GeminiLiveProtocol.buildSetupMessage(config)).getJSONObject("setup")
        assertEquals("models/gemini-3.8-live", setup.getString("model"))
    }

    @Test
    fun `buildAudioVideoAndTextMessages use modern realtimeInput schema`() {
        val audioJson = JSONObject(GeminiLiveProtocol.buildAudioInputMessage("AAAA"))
        val audio = audioJson.getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", audio.getString("mimeType"))
        assertEquals("AAAA", audio.getString("data"))

        val videoJson = JSONObject(GeminiLiveProtocol.buildVideoFrameMessage("BBBB"))
        val video = videoJson.getJSONObject("realtimeInput").getJSONObject("video")
        assertEquals("image/jpeg", video.getString("mimeType"))
        assertEquals("BBBB", video.getString("data"))

        val textJson = JSONObject(GeminiLiveProtocol.buildTextInputMessage("What is this?"))
        assertEquals("What is this?", textJson.getJSONObject("realtimeInput").getString("text"))

        val endJson = JSONObject(GeminiLiveProtocol.buildAudioStreamEndMessage())
        assertTrue(endJson.getJSONObject("realtimeInput").getBoolean("audioStreamEnd"))
    }

    @Test
    fun `parseServerMessage handles setupComplete audio transcripts interruption and turnComplete`() {
        val setupEvents = GeminiLiveProtocol.parseServerMessage("""{"setupComplete":{}}""")
        assertEquals(listOf(GeminiServerEvent.SetupComplete), setupEvents)

        val payload = """
            {
              "serverContent": {
                "interrupted": true,
                "inputTranscription": { "text": "What am I holding?", "finished": true },
                "outputTranscription": { "text": "That looks like a coffee mug.", "finished": false },
                "modelTurn": {
                  "parts": [
                    {
                      "inlineData": {
                        "mimeType": "audio/pcm;rate=24000",
                        "data": "AQIDBA=="
                      }
                    }
                  ]
                },
                "turnComplete": true
              }
            }
        """.trimIndent()

        val events = GeminiLiveProtocol.parseServerMessage(payload)
        assertTrue(events.contains(GeminiServerEvent.Interrupted))
        assertTrue(events.contains(GeminiServerEvent.InputTranscript("What am I holding?", true)))
        assertTrue(events.contains(GeminiServerEvent.OutputTranscript("That looks like a coffee mug.", false)))
        assertTrue(events.contains(GeminiServerEvent.AudioOutput("AQIDBA==", "audio/pcm;rate=24000")))
        assertTrue(events.contains(GeminiServerEvent.TurnComplete))
    }

    @Test
    fun `parseServerMessage handles goAway notice`() {
        val events = GeminiLiveProtocol.parseServerMessage("""{"goAway":{"timeLeft":"45s"}}""")
        assertEquals(1, events.size)
        assertEquals(GeminiServerEvent.GoAway("45s"), events.first())
    }

    @Test
    fun `minFrameIntervalMs respects configured videoFps`() {
        assertEquals(1000L, GeminiLiveConfig(videoFps = 1.0f).minFrameIntervalMs)
        assertEquals(500L, GeminiLiveConfig(videoFps = 2.0f).minFrameIntervalMs)
        assertEquals(2000L, GeminiLiveConfig(videoFps = 0.5f).minFrameIntervalMs)
        assertFalse(GeminiLiveConfig(videoFps = 1.0f).minFrameIntervalMs <= 0L)
    }

    @Test
    fun `buildSetupMessage declares voice-triggered glasses tools and parses toolCall plus toolResponse`() {
        val setup = JSONObject(GeminiLiveProtocol.buildSetupMessage(GeminiLiveConfig()))
            .getJSONObject("setup")
        val declarations = setup
            .getJSONArray("tools")
            .getJSONObject(0)
            .getJSONArray("functionDeclarations")

        val names = (0 until declarations.length()).map { declarations.getJSONObject(it).getString("name") }
        assertTrue(names.contains(GeminiLiveProtocol.TOOL_CAPTURE_HIGH_RES_PHOTO))
        assertTrue(names.contains(GeminiLiveProtocol.TOOL_SET_VIDEO_STREAMING))
        assertTrue(names.contains(GeminiLiveProtocol.TOOL_STOP_LIVE_SESSION))

        val incoming = """
            {
              "toolCall": {
                "functionCalls": [
                  { "id": "call-42", "name": "capture_high_res_photo", "args": {} }
                ]
              }
            }
        """.trimIndent()
        val events = GeminiLiveProtocol.parseServerMessage(incoming)
        assertEquals(1, events.size)
        val req = events.first() as GeminiServerEvent.ToolCallRequest
        assertEquals("call-42", req.calls.first().id)
        assertEquals(GeminiLiveProtocol.TOOL_CAPTURE_HIGH_RES_PHOTO, req.calls.first().name)

        val reply = JSONObject(
            GeminiLiveProtocol.buildToolResponseMessage(
                callId = "call-42",
                toolName = GeminiLiveProtocol.TOOL_CAPTURE_HIGH_RES_PHOTO,
                status = "ok",
                message = "Captured",
            ),
        )
        val fnResp = reply
            .getJSONObject("toolResponse")
            .getJSONArray("functionResponses")
            .getJSONObject(0)
        assertEquals("call-42", fnResp.getString("id"))
        assertEquals("ok", fnResp.getJSONObject("response").getString("status"))
    }
}
