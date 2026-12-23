package com.metagemini.live.adapter

enum class AdapterConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONFIGURING,
    READY,
    RECONNECTING,
    ERROR,
}

enum class TranscriptRole {
    USER,
    ASSISTANT,
}

/**
 * Unified backend output. UI and session orchestration consume this stream and
 * never talk to a vendor WebSocket client directly.
 */
sealed interface AdapterEvent {
    data class AudioChunk(
        val pcm: ByteArray,
        val sampleRateHz: Int,
    ) : AdapterEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AudioChunk) return false
            return sampleRateHz == other.sampleRateHz && pcm.contentEquals(other.pcm)
        }

        override fun hashCode(): Int = 31 * pcm.contentHashCode() + sampleRateHz
    }

    data class Transcript(
        val role: TranscriptRole,
        val text: String,
        val finished: Boolean,
    ) : AdapterEvent

    data class ModelText(val text: String) : AdapterEvent

    data class ToolCall(
        val id: String,
        val name: String,
        val argsJson: String,
    ) : AdapterEvent

    data object Interrupted : AdapterEvent

    data object TurnComplete : AdapterEvent

    data class GoAway(val timeLeft: String?) : AdapterEvent

    data class Error(val message: String) : AdapterEvent

    data class StateChanged(val state: AdapterConnectionState) : AdapterEvent
}

data class AdapterStreamStats(
    val audioChunksSent: Long = 0,
    val videoFramesSent: Long = 0,
    val audioChunksReceived: Long = 0,
)
