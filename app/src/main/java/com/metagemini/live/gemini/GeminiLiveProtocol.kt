package com.metagemini.live.gemini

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
    const val TOOL_STOP_LIVE_SESSION = "stop_live_session"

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

        if (config.enableVoiceTools) {
            setup.put("tools", buildGlassesToolsArray())
        }

        if (config.systemInstruction.isNotBlank()) {
            val parts = JSONArray().put(JSONObject().put("text", config.systemInstruction.trim()))
            setup.put("systemInstruction", JSONObject().put("parts", parts))
        }

        return JSONObject().put("setup", setup).toString()
    }

    private fun buildGlassesToolsArray(): JSONArray {
        val capturePhotoDecl = JSONObject()
            .put("name", TOOL_CAPTURE_HIGH_RES_PHOTO)
            .put(
                "description",
                "Captures a full-resolution still photo from the user's Meta glasses camera and immediately sends it into the live conversation. Call this when the user asks for a closer look, asks to read tiny print, or says to take a high-res photo.",
            )

        val setVideoDecl = JSONObject()
            .put("name", TOOL_SET_VIDEO_STREAMING)
            .put(
                "description",
                "Pauses or resumes sending live camera frames from the Meta glasses to Gemini while keeping voice conversation active.",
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
                                .put("description", "True to resume camera video frames, false to pause them."),
                        ),
                    )
                    .put("required", JSONArray().put("enabled")),
            )

        val stopSessionDecl = JSONObject()
            .put("name", TOOL_STOP_LIVE_SESSION)
            .put(
                "description",
                "Ends the live glasses camera and voice session when the user asks to stop live capture or end the session.",
            )

        val declarations = JSONArray()
            .put(capturePhotoDecl)
            .put(setVideoDecl)
            .put(stopSessionDecl)

        return JSONArray().put(JSONObject().put("functionDeclarations", declarations))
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

        val fnResponse = JSONObject()
            .put("id", callId)
            .put("name", toolName)
            .put("response", responseObj)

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
