package com.metagemini.live.gallery

object RecordingFinalizePolicy {
    fun shouldStopMuxer(muxerStarted: Boolean, wroteSample: Boolean): Boolean {
        return muxerStarted && wroteSample
    }
}
