package com.metagemini.live.gallery

import org.junit.Assert.assertEquals
import org.junit.Test

class MuxerStartPolicyTest {

    @Test
    fun `video-only starts as soon as video format is ready`() {
        assertEquals(
            MuxerStartDecision.START_VIDEO_ONLY,
            MuxerStartPolicy.decide(
                videoFormatReady = true,
                audioFormatReady = false,
                audioRequired = false,
                elapsedMs = 0L,
                stopping = false,
            ),
        )
    }

    @Test
    fun `audio mode waits for both formats then falls back on timeout or stop`() {
        assertEquals(
            MuxerStartDecision.WAIT,
            MuxerStartPolicy.decide(true, false, true, 100L, false),
        )
        assertEquals(
            MuxerStartDecision.START_WITH_AUDIO,
            MuxerStartPolicy.decide(true, true, true, 100L, false),
        )
        assertEquals(
            MuxerStartDecision.START_VIDEO_ONLY,
            MuxerStartPolicy.decide(true, false, true, 2_000L, false),
        )
        assertEquals(
            MuxerStartDecision.START_VIDEO_ONLY,
            MuxerStartPolicy.decide(true, false, true, 10L, true),
        )
    }
}
