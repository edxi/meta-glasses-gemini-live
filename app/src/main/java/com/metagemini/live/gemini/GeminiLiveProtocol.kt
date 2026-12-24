package com.metagemini.live.gemini

import com.metagemini.live.hermes.HermesBridgeClient
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class GeminiToolCall(
    val id: String,
    val name: String,
    val argsJson: String,
)

sealed interface GeminiServerEvent {
    data object SetupComplete : GeminiServerEvent
    data class AudioOutput(val pcm24kBase64: String, val mimeType: String) : GeminiServerEvent
    data class InputTranscript(val text: String, val finished: Boolean) : GeminiServerEvent
    data class OutputTranscript(val text: String, val finished: Boolean) : GeminiServerEvent
    data class ModelText(val text: String) : GeminiServerEvent
    data class ToolCallRequest(val calls: List<GeminiToolCall>) : GeminiServerEvent
    data object Interrupted : GeminiServerEvent
    data object TurnComplete : GeminiServerEvent
    data class GoAway(val timeLeft: String?) : GeminiServerEvent
}

/**
 * Pure JSON protocol encoder/decoder for the Gemini Live API (v1beta BidiGenerateContent WebSocket).
 * Kept free of Android framework dependencies so it can be thoroughly unit-tested on the JVM.
 */
object GeminiLiveProtocol {

    const val TOOL_CAPTURE_HIGH_RES_PHOTO = "capture_high_res_photo"
    const val TOOL_SET_VIDEO_STREAMING = "set_video_streaming"
    const val TOOL_START_VIDEO_RECORDING = "start_video_recording"
    const val TOOL_STOP_VIDEO_RECORDING = "stop_video_recording"
    const val TOOL_STOP_LIVE_SESSION = "stop_live_session"
    const val TOOL_ASK_HERMES = HermesBridgeClient.TOOL_ASK_HERMES
    const val TOOL_STEER_HERMES = HermesBridgeClient.TOOL_STEER_HERMES
    const val TOOL_CANCEL_HERMES = HermesBridgeClient.TOOL_CANCEL_HERMES

    private const val BASE_WS_ENDPOINT =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    fun buildWebSocketUrl(apiKey: String): String {
        val encodedKey = URLEncoder.encode(apiKey.trim(), StandardCharsets.UTF_8.name())
        return "$BASE_WS_ENDPOINT?key=$encodedKey"
    }

    fun buildSetupMessage(config: GeminiLiveConfig): String {
        val prebuiltVoice = JSONObject().put("voiceName", config.voiceName)
        val voiceConfig = JSONObject().put("prebuiltVoiceConfig", prebuiltVoice)
        val speechConfig = JSONObject().put("voiceConfig", voiceConfig)

        val generationConfig = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put("mediaResolution", config.mediaResolution.wireValue)
            .put("speechConfig", speechConfig)

        val setup = JSONObject()
            .put("model", config.normalizedModelResource)
            .put("generationConfig", generationConfig)
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())

        if (config.enableContextCompression) {
            setup.put(
                "contextWindowCompression",
                JSONObject().put("slidingWindow", JSONObject()),
            )
        }

        val tools = buildToolsArray(config)
        if (tools != null) {
            setup.put("tools", tools)
        }

        val systemInstruction = effectiveSystemInstruction(config)
        if (systemInstruction.isNotBlank()) {
            val parts = JSONArray().put(JSONObject().put("text", systemInstruction))
            setup.put("systemInstruction", JSONObject().put("parts", parts))
        }

        return JSONObject().put("setup", setup).toString()
    }

    fun effectiveSystemInstruction(config: GeminiLiveConfig): String {
        var text = config.systemInstruction.trim()
        if (config.enableVoiceTools) {
            text = appendGuidance(text, GeminiLiveConfig.GLASSES_TOOL_GUIDANCE)
        }
        if (config.isHermesBridgeEnabled) {
            text = appendGuidance(text, GeminiLiveConfig.HERMES_DELEGATION_GUIDANCE)
        }
        return text
    }

    private fun appendGuidance(base: String, guidance: String): String {
        return if (base.isBlank()) guidance else "$base $guidance"
    }

    private fun buildToolsArray(config: GeminiLiveConfig): JSONArray? {
        val declarations = JSONArray()
        if (config.enableVoiceTools) {
            appendGlassesTools(declarations)
        }
        if (config.isHermesBridgeEnabled) {
            appendHermesTools(declarations)
        }
        if (declarations.length() == 0) return null
        return JSONArray().put(JSONObject().put("functionDeclarations", declarations))
    }

    private fun appendGlassesTools(declarations: JSONArray) {
        val capturePhotoDecl = JSONObject()
            .put("name", TOOL_CAPTURE_HIGH_RES_PHOTO)
            .put(
                "description",
                "Captures a full-resolution still photo from the user's Meta glasses camera, sends it into the live conversation, and also saves it to the phone Gallery. Call this when the user asks for a closer look, asks to read tiny print, or says to take a high-res photo.",
            )

        val setVideoDecl = JSONObject()
            .put("name", TOOL_SET_VIDEO_STREAMING)
            .put(
                "description",
                "Pauses or resumes the Meta glasses camera during Go Live. When enabled is false, live frames stop and the DAT camera is fully released so the user can take native glasses photos or videos with the physical shutter, while voice conversation stays active. When enabled is true, the glasses camera is re-acquired and frames resume.",
            )
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put(
                        "properties",
                        JSONObject().put(
                            "enabled",
                            JSONObject()
                                .put("type", "BOOLEAN")
                                .put(
                                    "description",
                                    "True to re-acquire the glasses camera and resume video frames, false to release the camera hardware while keeping voice conversation alive.",
                                ),
                        ),
                    )
                    .put("required", JSONArray().put("enabled")),
            )

        val startRecordingDecl = JSONObject()
            .put("name", TOOL_START_VIDEO_RECORDING)
            .put(
                "description",
                "Starts recording the live Meta glasses video stream to an MP4 file in the phone Gallery. Call this when the user asks to record video, start filming, or save a clip.",
            )

        val stopRecordingDecl = JSONObject()
            .put("name", TOOL_STOP_VIDEO_RECORDING)
            .put(
                "description",
                "Stops the in-progress glasses video recording, finalizes the MP4, and publishes it to the phone Gallery. Returns the saved duration and status.",
            )

        val stopSessionDecl = JSONObject()
            .put("name", TOOL_STOP_LIVE_SESSION)
            .put(
                "description",
                "Ends the live glasses camera and voice session when the user asks to stop live capture or end the session.",
            )

        declarations
            .put(capturePhotoDecl)
            .put(setVideoDecl)
            .put(startRecordingDecl)
            .put(stopRecordingDecl)
            .put(stopSessionDecl)
    }

    private fun appendHermesTools(declarations: JSONArray) {
        val askDecl = JSONObject()
            .put("name", TOOL_ASK_HERMES)
            .put(
                "description",
                "Hand the user's question or request to Hermes, the full agent with tools, the user's files, accounts, apps and memory, which answers it.",
            )
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put(
                        "properties",
                        JSONObject().put(
                            "request",
                            JSONObject()
                                .put("type", "STRING")
                                .put(
                                    "description",
                                    "The user's whole request restated completely: every name, number, constraint and correction they gave, not just their last words.",
                                ),
                        ),
                    )
                    .put("required", JSONArray().put("request")),
            )

        val steerDecl = JSONObject()
            .put("name", TOOL_STEER_HERMES)
            .put(
                "description",
                "Change, extend or redirect the task Hermes is already working on instead of starting a new one.",
            )
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put(
                        "properties",
                        JSONObject().put(
                            "message",
                            JSONObject()
                                .put("type", "STRING")
                                .put("description", "The user's change, restated completely."),
                        ),
                    )
                    .put("required", JSONArray().put("message")),
            )

        val cancelDecl = JSONObject()
            .put("name", TOOL_CANCEL_HERMES)
            .put(
                "description",
                "Stop the task Hermes is working on, only when the user wants it stopped with nothing in its place.",
            )

        declarations
            .put(askDecl)
            .put(steerDecl)
            .put(cancelDecl)
    }

    fun buildToolResponseMessage(
        callId: String,
        toolName: String,
        status: String,
        message: String,
    ): String {
        val responseObj = JSONObject()
            .put("status", status)
            .put("message", message)
        return buildToolResponseMessage(callId, toolName, responseObj)
    }

    fun buildToolResponseMessage(
        callId: String,
        toolName: String,
        response: JSONObject,
    ): String {
        val fnResponse = JSONObject()
            .put("id", callId)
            .put("name", toolName)
            .put("response", response)

        val toolResponse = JSONObject()
            .put("functionResponses", JSONArray().put(fnResponse))

        return JSONObject().put("toolResponse", toolResponse).toString()
    }

    fun buildAudioInputMessage(pcmBase64: String, sampleRateHz: Int = 16000): String {
        val audio = JSONObject()
            .put("mimeType", "audio/pcm;rate=$sampleRateHz")
            .put("data", pcmBase64)
        val realtimeInput = JSONObject().put("audio", audio)
        return JSONObject().put("realtimeInput", realtimeInput).toString()
    }

    fun buildVideoFrameMessage(jpegBase64: String, mimeType: String = "image/jpeg"): String {
        val video = JSONObject()
            .put("mimeType", mimeType)
            .put("data", jpegBase64)
        val realtimeInput = JSONObject().put("video", video)
        return JSONObject().put("realtimeInput", realtimeInput).toString()
    }

    fun buildTextInputMessage(text: String): String {
        val realtimeInput = JSONObject().put("text", text)
        return JSONObject().put("realtimeInput", realtimeInput).toString()
    }

    fun buildAudioStreamEndMessage(): String {
        val realtimeInput = JSONObject().put("audioStreamEnd", true)
        return JSONObject().put("realtimeInput", realtimeInput).toString()
    }

    fun parseServerMessage(rawJson: String): List<GeminiServerEvent> {
        val events = mutableListOf<GeminiServerEvent>()
        val root = JSONObject(rawJson)

        if (root.has("setupComplete")) {
            events += GeminiServerEvent.SetupComplete
        }

        root.optJSONObject("goAway")?.let { goAway ->
            events += GeminiServerEvent.GoAway(
                timeLeft = goAway.optString("timeLeft").ifBlank { null },
            )
        }

        root.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { fnCalls ->
            val parsedCalls = mutableListOf<GeminiToolCall>()
            for (i in 0 until fnCalls.length()) {
                val fc = fnCalls.optJSONObject(i) ?: continue
                val id = fc.optString("id", "")
                val name = fc.optString("name", "")
                val argsObj = fc.optJSONObject("args") ?: JSONObject()
                if (id.isNotEmpty() && name.isNotEmpty()) {
                    parsedCalls += GeminiToolCall(
                        id = id,
                        name = name,
                        argsJson = argsObj.toString(),
                    )
                }
            }
            if (parsedCalls.isNotEmpty()) {
                events += GeminiServerEvent.ToolCallRequest(parsedCalls)
            }
        }

        root.optJSONObject("serverContent")?.let { content ->
            if (content.optBoolean("interrupted", false)) {
                events += GeminiServerEvent.Interrupted
            }

            content.optJSONObject("inputTranscription")?.let { inputTx ->
                val text = inputTx.optString("text", "")
                val finished = inputTx.optBoolean("finished", false)
                if (text.isNotEmpty() || finished) {
                    events += GeminiServerEvent.InputTranscript(text = text, finished = finished)
                }
            }

            content.optJSONObject("outputTranscription")?.let { outputTx ->
                val text = outputTx.optString("text", "")
                val finished = outputTx.optBoolean("finished", false)
                if (text.isNotEmpty() || finished) {
                    events += GeminiServerEvent.OutputTranscript(text = text, finished = finished)
                }
            }

            content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    part.optJSONObject("inlineData")?.let { inline ->
                        val mimeType = inline.optString("mimeType", "")
                        val data = inline.optString("data", "")
                        if (data.isNotEmpty() && mimeType.startsWith("audio/")) {
                            events += GeminiServerEvent.AudioOutput(
                                pcm24kBase64 = data,
                                mimeType = mimeType,
                            )
                        }
                    }
                    val text = part.optString("text", "")
                    if (text.isNotEmpty()) {
                        events += GeminiServerEvent.ModelText(text)
                    }
                }
            }

            if (content.optBoolean("turnComplete", false)) {
                events += GeminiServerEvent.TurnComplete
            }
        }

        return events
    }
}
