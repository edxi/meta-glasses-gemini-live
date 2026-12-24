package com.metagemini.live.gallery

enum class RecordingAudioMode(
    val storageValue: String,
    val label: String,
) {
    OFF("OFF", "Off (Video only)"),
    MIC_ONLY("MIC_ONLY", "Mic & Ambient (Your voice + surroundings)"),
    MIC_AND_AI("MIC_AND_AI", "Full Conversation (Mic + Ambient + AI voice)"),
    ;

    val includesAudio: Boolean
        get() = this != OFF

    val includesAiVoice: Boolean
        get() = this == MIC_AND_AI

    companion object {
        val DEFAULT = MIC_AND_AI

        fun fromStorage(value: String?): RecordingAudioMode {
            return entries.firstOrNull { it.storageValue == value } ?: DEFAULT
        }
    }
}
