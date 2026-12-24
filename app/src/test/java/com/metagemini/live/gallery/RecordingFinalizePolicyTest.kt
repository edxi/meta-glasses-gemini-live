package com.metagemini.live.gallery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingFinalizePolicyTest {

    @Test
    fun `muxer stop is allowed only after start and at least one sample`() {
        assertFalse(RecordingFinalizePolicy.shouldStopMuxer(muxerStarted = false, wroteSample = false))
        assertFalse(RecordingFinalizePolicy.shouldStopMuxer(muxerStarted = true, wroteSample = false))
        assertFalse(RecordingFinalizePolicy.shouldStopMuxer(muxerStarted = false, wroteSample = true))
        assertTrue(RecordingFinalizePolicy.shouldStopMuxer(muxerStarted = true, wroteSample = true))
    }
}
