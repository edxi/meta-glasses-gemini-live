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
        assertTrue(sysText.startsWith("Be concise."))
        assertTrue(sysText.contains("capture_high_res_photo"))
        assertTrue(sysText.contains("start_video_recording"))
        assertTrue(sysText.contains("set_video_streaming(false)"))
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
        assertEquals(
            listOf(
                GeminiLiveProtocol.TOOL_CAPTURE_HIGH_RES_PHOTO,
                GeminiLiveProtocol.TOOL_SET_VIDEO_STREAMING,
                GeminiLiveProtocol.TOOL_START_VIDEO_RECORDING,
                GeminiLiveProtocol.TOOL_STOP_VIDEO_RECORDING,
                GeminiLiveProtocol.TOOL_STOP_LIVE_SESSION,
            ),
            names,
        )
        assertFalse(names.contains(GeminiLiveProtocol.TOOL_ASK_HERMES))
        assertFalse(names.contains(GeminiLiveProtocol.TOOL_STEER_HERMES))
        assertFalse(names.contains(GeminiLiveProtocol.TOOL_CANCEL_HERMES))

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
        assertEquals("Captured", fnResp.getJSONObject("response").getString("message"))
    }

    @Test
    fun `default model is gemini-live-1 and presets keep legacy ids`() {
        assertEquals("gemini-live-1", GeminiLiveConfig.DEFAULT_MODEL)
        assertEquals("gemini-live-1", GeminiLiveConfig.MODEL_PRESETS[0])
        assertEquals("gemini-4-live", GeminiLiveConfig.MODEL_PRESETS[1])
        assertTrue(GeminiLiveConfig.MODEL_PRESETS.contains("gemini-2.5-flash-native-audio-preview-12-2025"))
        assertTrue(GeminiLiveConfig.MODEL_PRESETS.contains("gemini-3.1-flash-live-preview"))
        assertTrue(GeminiLiveConfig.MODEL_PRESETS.contains("gemini-3.8-live"))
    }

    @Test
    fun `buildSetupMessage declares Hermes tools and delegation guidance only when bridge URL is valid`() {
        val disabled = JSONObject(
            GeminiLiveProtocol.buildSetupMessage(
                GeminiLiveConfig(systemInstruction = "Be concise."),
            ),
        ).getJSONObject("setup")
        val disabledNames = toolNames(disabled)
        assertEquals(
            listOf(
                GeminiLiveProtocol.TOOL_CAPTURE_HIGH_RES_PHOTO,
                GeminiLiveProtocol.TOOL_SET_VIDEO_STREAMING,
                GeminiLiveProtocol.TOOL_START_VIDEO_RECORDING,
                GeminiLiveProtocol.TOOL_STOP_VIDEO_RECORDING,
                GeminiLiveProtocol.TOOL_STOP_LIVE_SESSION,
            ),
            disabledNames,
        )
        val disabledSys = disabled.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(disabledSys.startsWith("Be concise."))
        assertTrue(disabledSys.contains("start_video_recording"))
        assertFalse(disabledSys.contains("ask_hermes"))

        val invalid = JSONObject(
            GeminiLiveProtocol.buildSetupMessage(
                GeminiLiveConfig(
                    systemInstruction = "Be concise.",
                    hermesBridgeUrl = "ftp://bridge.example",
                ),
            ),
        ).getJSONObject("setup")
        assertEquals(disabledNames, toolNames(invalid))

        val enabled = JSONObject(
            GeminiLiveProtocol.buildSetupMessage(
                GeminiLiveConfig(
                    systemInstruction = "Be concise.",
                    hermesBridgeUrl = "https://bridge.example/",
                ),
            ),
        ).getJSONObject("setup")
        val enabledNames = toolNames(enabled)
        assertEquals(
            listOf(
                GeminiLiveProtocol.TOOL_CAPTURE_HIGH_RES_PHOTO,
                GeminiLiveProtocol.TOOL_SET_VIDEO_STREAMING,
                GeminiLiveProtocol.TOOL_START_VIDEO_RECORDING,
                GeminiLiveProtocol.TOOL_STOP_VIDEO_RECORDING,
                GeminiLiveProtocol.TOOL_STOP_LIVE_SESSION,
                GeminiLiveProtocol.TOOL_ASK_HERMES,
                GeminiLiveProtocol.TOOL_STEER_HERMES,
                GeminiLiveProtocol.TOOL_CANCEL_HERMES,
            ),
            enabledNames,
        )

        val declarations = enabled.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        val ask = (0 until declarations.length())
            .map { declarations.getJSONObject(it) }
            .first { it.getString("name") == GeminiLiveProtocol.TOOL_ASK_HERMES }
        assertEquals(
            "Hand the user's question or request to Hermes, the full agent with tools, the user's files, accounts, apps and memory, which answers it.",
            ask.getString("description"),
        )
        assertEquals("OBJECT", ask.getJSONObject("parameters").getString("type"))
        assertEquals(
            "The user's whole request restated completely: every name, number, constraint and correction they gave, not just their last words.",
            ask.getJSONObject("parameters").getJSONObject("properties").getJSONObject("request").getString("description"),
        )
        assertEquals("request", ask.getJSONObject("parameters").getJSONArray("required").getString(0))

        val steer = (0 until declarations.length())
            .map { declarations.getJSONObject(it) }
            .first { it.getString("name") == GeminiLiveProtocol.TOOL_STEER_HERMES }
        assertEquals(
            "Change, extend or redirect the task Hermes is already working on instead of starting a new one.",
            steer.getString("description"),
        )
        assertEquals("message", steer.getJSONObject("parameters").getJSONArray("required").getString(0))

        val cancel = (0 until declarations.length())
            .map { declarations.getJSONObject(it) }
            .first { it.getString("name") == GeminiLiveProtocol.TOOL_CANCEL_HERMES }
        assertEquals(
            "Stop the task Hermes is working on, only when the user wants it stopped with nothing in its place.",
            cancel.getString("description"),
        )
        assertFalse(cancel.has("parameters"))

        val sysText = enabled.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(sysText.startsWith("Be concise."))
        assertTrue(sysText.contains("ask_hermes"))
        assertTrue(sysText.contains("steer_hermes"))
        assertTrue(sysText.contains("cancel_hermes"))
        assertTrue(sysText.contains("live audio and video stream"))
    }

    @Test
    fun `buildSetupMessage declares only Hermes tools when voice tools are disabled`() {
        val setup = JSONObject(
            GeminiLiveProtocol.buildSetupMessage(
                GeminiLiveConfig(
                    enableVoiceTools = false,
                    hermesBridgeUrl = "https://bridge.example",
                    systemInstruction = "Be concise.",
                ),
            ),
        ).getJSONObject("setup")
        assertEquals(
            listOf(
                GeminiLiveProtocol.TOOL_ASK_HERMES,
                GeminiLiveProtocol.TOOL_STEER_HERMES,
                GeminiLiveProtocol.TOOL_CANCEL_HERMES,
            ),
            toolNames(setup),
        )
        val sysText = setup.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(sysText.contains("ask_hermes"))
    }

    @Test
    fun `buildSetupMessage ignores Hermes URLs with query fragment or userinfo`() {
        listOf(
            "https://bridge.example/?token=1",
            "https://bridge.example/#frag",
            "https://user:pass@bridge.example",
        ).forEach { url ->
            val setup = JSONObject(
                GeminiLiveProtocol.buildSetupMessage(
                    GeminiLiveConfig(systemInstruction = "Be concise.", hermesBridgeUrl = url),
                ),
            ).getJSONObject("setup")
            assertEquals(
                listOf(
                    GeminiLiveProtocol.TOOL_CAPTURE_HIGH_RES_PHOTO,
                    GeminiLiveProtocol.TOOL_SET_VIDEO_STREAMING,
                    GeminiLiveProtocol.TOOL_START_VIDEO_RECORDING,
                    GeminiLiveProtocol.TOOL_STOP_VIDEO_RECORDING,
                    GeminiLiveProtocol.TOOL_STOP_LIVE_SESSION,
                ),
                toolNames(setup),
            )
        }
    }

    @Test
    fun `buildToolResponseMessage passes structured Hermes results and errors`() {
        val glasses = JSONObject(
            GeminiLiveProtocol.buildToolResponseMessage(
                callId = "call-1",
                toolName = GeminiLiveProtocol.TOOL_SET_VIDEO_STREAMING,
                status = "ok",
                message = "Camera video stream paused.",
            ),
        )
        val glassesResp = glasses.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("ok", glassesResp.getJSONObject("response").getString("status"))
        assertEquals("Camera video stream paused.", glassesResp.getJSONObject("response").getString("message"))

        val hermesResult = JSONObject()
            .put("task_id", "task-9")
            .put("status", "done")
            .put("result", "Inbox cleared.")
            .put("elapsed_s", 3.5)
        val hermesReply = JSONObject(
            GeminiLiveProtocol.buildToolResponseMessage(
                callId = "call-hermes",
                toolName = GeminiLiveProtocol.TOOL_ASK_HERMES,
                response = hermesResult,
            ),
        )
        val hermesFn = hermesReply.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("call-hermes", hermesFn.getString("id"))
        assertEquals(GeminiLiveProtocol.TOOL_ASK_HERMES, hermesFn.getString("name"))
        val hermesBody = hermesFn.getJSONObject("response")
        assertEquals("task-9", hermesBody.getString("task_id"))
        assertEquals("done", hermesBody.getString("status"))
        assertEquals("Inbox cleared.", hermesBody.getString("result"))
        assertEquals(3.5, hermesBody.getDouble("elapsed_s"), 0.0)

        val busy = JSONObject().put("status", "busy").put("note", "Hermes is already working.")
        val busyReply = JSONObject(
            GeminiLiveProtocol.buildToolResponseMessage("call-busy", GeminiLiveProtocol.TOOL_ASK_HERMES, busy),
        )
        val busyBody = busyReply.getJSONObject("toolResponse").getJSONArray("functionResponses")
            .getJSONObject(0).getJSONObject("response")
        assertEquals("busy", busyBody.getString("status"))
        assertEquals("Hermes is already working.", busyBody.getString("note"))

        val error = JSONObject().put("error", "bridge unavailable")
        val errorReply = JSONObject(
            GeminiLiveProtocol.buildToolResponseMessage("call-err", GeminiLiveProtocol.TOOL_CANCEL_HERMES, error),
        )
        assertEquals(
            "bridge unavailable",
            errorReply.getJSONObject("toolResponse").getJSONArray("functionResponses")
                .getJSONObject(0).getJSONObject("response").getString("error"),
        )
    }

    @Test
    fun `parseServerMessage handles start and stop video recording tool calls`() {
        val incoming = """
            {
              "toolCall": {
                "functionCalls": [
                  { "id": "call-rec-1", "name": "start_video_recording", "args": {} },
                  { "id": "call-rec-2", "name": "stop_video_recording", "args": {} }
                ]
              }
            }
        """.trimIndent()
        val events = GeminiLiveProtocol.parseServerMessage(incoming)
        assertEquals(1, events.size)
        val req = events.first() as GeminiServerEvent.ToolCallRequest
        assertEquals(2, req.calls.size)
        assertEquals(GeminiLiveProtocol.TOOL_START_VIDEO_RECORDING, req.calls[0].name)
        assertEquals("call-rec-1", req.calls[0].id)
        assertEquals(GeminiLiveProtocol.TOOL_STOP_VIDEO_RECORDING, req.calls[1].name)
        assertEquals("call-rec-2", req.calls[1].id)

        val setup = JSONObject(GeminiLiveProtocol.buildSetupMessage(GeminiLiveConfig())).getJSONObject("setup")
        val declarations = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        val start = (0 until declarations.length())
            .map { declarations.getJSONObject(it) }
            .first { it.getString("name") == GeminiLiveProtocol.TOOL_START_VIDEO_RECORDING }
        assertTrue(start.getString("description").contains("MP4"))
        val pause = (0 until declarations.length())
            .map { declarations.getJSONObject(it) }
            .first { it.getString("name") == GeminiLiveProtocol.TOOL_SET_VIDEO_STREAMING }
        assertTrue(pause.getString("description").contains("fully released"))
    }

    private fun toolNames(setup: JSONObject): List<String> {
        val declarations = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        return (0 until declarations.length()).map { declarations.getJSONObject(it).getString("name") }
    }
}
