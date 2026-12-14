package com.metagemini.live.ui

enum class SpeakerRole {
    USER,
    GEMINI,
    SYSTEM,
}

data class TranscriptEntry(
    val id: Long,
    val role: SpeakerRole,
    val text: String,
    val isPartial: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
)
