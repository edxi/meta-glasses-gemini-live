package com.metagemini.live.gemini

import com.metagemini.live.hermes.HermesBridgeUrls

enum class GeminiMediaResolution(val wireValue: String, val label: String) {
    HIGH("MEDIA_RESOLUTION_HIGH", "High (Max Detail)"),
    MEDIUM("MEDIA_RESOLUTION_MEDIUM", "Medium (Balanced)"),
    LOW("MEDIA_RESOLUTION_LOW", "Low (Fastest)"),
    ;

    companion object {
        fun fromWireValue(value: String?): GeminiMediaResolution {
            return entries.firstOrNull { it.wireValue == value } ?: HIGH
        }
    }
}

data class GeminiLiveConfig(
    val apiKey: String = "",
    val model: String = DEFAULT_MODEL,
    val voiceName: String = DEFAULT_VOICE,
    val videoFps: Float = 1.0f,
    val jpegQuality: Int = DEFAULT_JPEG_QUALITY,
    val maxVideoDimension: Int = DEFAULT_MAX_VIDEO_DIMENSION,
    val mediaResolution: GeminiMediaResolution = GeminiMediaResolution.HIGH,
    val enableContextCompression: Boolean = true,
    val enableVoiceTools: Boolean = true,
    val customWakePhrase: String = "",
    val systemInstruction: String = DEFAULT_SYSTEM_INSTRUCTION,
    val hermesBridgeUrl: String = "",
    val hermesBridgeToken: String = "",
) {
    val isHermesBridgeEnabled: Boolean
        get() = HermesBridgeUrls.isEnabled(hermesBridgeUrl)

    val normalizedModelResource: String
        get() = if (model.startsWith("models/")) model else "models/$model"

    val minFrameIntervalMs: Long
        get() = if (videoFps <= 0f) Long.MAX_VALUE else (1000f / videoFps).toLong().coerceAtLeast(250L)

    companion object {
        const val DEFAULT_MODEL = "gemini-live-1"
        const val DEFAULT_VOICE = "Aoede"
        const val DEFAULT_JPEG_QUALITY = 92
        const val DEFAULT_MAX_VIDEO_DIMENSION = 1280

        val MODEL_PRESETS = listOf(
            "gemini-live-1",
            "gemini-4-live",
            "gemini-2.5-flash-native-audio-preview-12-2025",
            "gemini-3.1-flash-live-preview",
            "gemini-3.8-live",
        )

        const val SYNC_TOOL_CALL_MODEL = "gemini-3.1-flash-live-preview"

        val VOICE_PRESETS = listOf(
            "Aoede",
            "Puck",
            "Charon",
            "Kore",
            "Fenrir",
            "Zephyr",
        )

        const val DEFAULT_SYSTEM_INSTRUCTION =
            "You are a helpful real-time hands-free AI assistant connected to the user's Meta smart glasses. " +
                "You receive a high-resolution live first-person camera feed from their glasses and hear their voice. " +
                "Pay close attention to fine visual details, small text, labels, and objects in the frame. " +
                "Keep your spoken replies concise, natural, and conversational (1 to 3 sentences unless they ask for more detail), " +
                "and avoid markdown, bullet points, or code formatting since your response is spoken aloud."

        const val HERMES_DELEGATION_GUIDANCE =
            "Hermes Tool Bridge is available. Answer direct conversational, visual, and continuous-motion questions " +
                "yourself from the live audio and video stream. Delegate computer, server, file, command, or complex " +
                "agent tasks to ask_hermes. If Hermes is already working on a task, use steer_hermes to change, extend, " +
                "or redirect it, and use cancel_hermes only when the user wants that task stopped with nothing in its place."

        const val GLASSES_TOOL_GUIDANCE =
            "Glasses tools: capture_high_res_photo takes a still, sends it into the conversation, and saves it to the phone Gallery. " +
                "start_video_recording and stop_video_recording save an MP4 of the live glasses camera to the phone Gallery. " +
                "set_video_streaming(false) pauses video and fully releases the glasses camera so the user can use the native shutter; " +
                "voice conversation continues. set_video_streaming(true) re-acquires the camera. If the camera is paused, ask to resume it before capturing or recording."
    }
}
