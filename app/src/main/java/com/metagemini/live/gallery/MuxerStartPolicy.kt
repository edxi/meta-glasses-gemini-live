package com.metagemini.live.gallery

enum class MuxerStartDecision {
    WAIT,
    START_WITH_AUDIO,
    START_VIDEO_ONLY,
}

object MuxerStartPolicy {
    const val AUDIO_FORMAT_FALLBACK_MS = 1_500L

    fun decide(
        videoFormatReady: Boolean,
        audioFormatReady: Boolean,
        audioRequired: Boolean,
        elapsedMs: Long,
        stopping: Boolean,
        fallbackMs: Long = AUDIO_FORMAT_FALLBACK_MS,
    ): MuxerStartDecision {
        if (!videoFormatReady) return MuxerStartDecision.WAIT
        if (!audioRequired) return MuxerStartDecision.START_VIDEO_ONLY
        if (audioFormatReady) return MuxerStartDecision.START_WITH_AUDIO
        if (stopping || elapsedMs >= fallbackMs) return MuxerStartDecision.START_VIDEO_ONLY
        return MuxerStartDecision.WAIT
    }
}
