package com.metagemini.live.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingStatsTest {

    @Test
    fun `stop summary includes offered encoded dropped muxed counts and duration`() {
        val stats = RecordingStats(
            framesOffered = 300,
            framesEncoded = 288,
            framesDropped = 12,
            muxedSamples = 288,
            durationMs = 20_000L,
        )
        val summary = stats.summary()
        assertTrue(summary.contains("framesOffered=300"))
        assertTrue(summary.contains("framesEncoded=288"))
        assertTrue(summary.contains("framesDropped=12"))
        assertTrue(summary.contains("muxedSamples=288"))
        assertTrue(summary.contains("durationMs=20000"))
        assertEquals(" Dropped 12 frames.", stats.dropNote())
        assertEquals("", RecordingStats(framesDropped = 0).dropNote())
    }
}
