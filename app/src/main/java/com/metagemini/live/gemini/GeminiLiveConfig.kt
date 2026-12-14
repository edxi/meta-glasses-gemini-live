package com.metagemini.live.gemini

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
) {
    val normalizedModelResource: String
        get() = if (model.startsWith("models/")) model else "models/$model"

    val minFrameIntervalMs: Long
        get() = if (videoFps <= 0f) Long.MAX_VALUE else (1000f / videoFps).toLong().coerceAtLeast(250L)

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash-native-audio-preview-12-2025"
        const val DEFAULT_VOICE = "Aoede"
        const val DEFAULT_JPEG_QUALITY = 92
        const val DEFAULT_MAX_VIDEO_DIMENSION = 1280

        val MODEL_PRESETS = listOf(
            "gemini-2.5-flash-native-audio-preview-12-2025",
            "gemini-3.1-flash-live-preview",
            "gemini-3.8-live",
        )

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
    }
}
