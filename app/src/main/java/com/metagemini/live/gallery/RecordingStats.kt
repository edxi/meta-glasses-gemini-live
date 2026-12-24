package com.metagemini.live.gallery

data class RecordingStats(
    val framesOffered: Int = 0,
    val framesEncoded: Int = 0,
    val framesDropped: Int = 0,
    val muxedSamples: Int = 0,
    val durationMs: Long = 0L,
) {
    fun summary(): String {
        return "framesOffered=$framesOffered framesEncoded=$framesEncoded " +
            "framesDropped=$framesDropped muxedSamples=$muxedSamples durationMs=$durationMs"
    }

    fun dropNote(): String {
        return if (framesDropped > 0) " Dropped $framesDropped frames." else ""
    }
}
