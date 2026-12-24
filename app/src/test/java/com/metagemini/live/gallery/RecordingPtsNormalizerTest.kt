package com.metagemini.live.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingPtsNormalizerTest {

    @Test
    fun `normalizes DAT timestamps and never goes backwards`() {
        val normalizer = RecordingPtsNormalizer(defaultStepUs = 66_667L)
        assertEquals(0L, normalizer.normalize(1_000L))
        assertEquals(66_667L, normalizer.normalize(67_667L))
        assertEquals(133_334L, normalizer.normalize(67_667L))
        assertEquals(200_001L, normalizer.normalize(900L))
    }

    @Test
    fun `duplicate or backwards timestamps step forward by the frame interval`() {
        val normalizer = RecordingPtsNormalizer()
        assertEquals(0L, normalizer.normalize(1_000_000L))
        assertEquals(66_667L, normalizer.normalize(1_066_667L))
        val duplicate = normalizer.normalize(1_066_667L)
        assertEquals(133_334L, duplicate)
        val backwards = normalizer.normalize(1_010_000L)
        assertEquals(200_001L, backwards)
        val next = normalizer.normalize(1_133_334L)
        assertTrue(next > backwards)
        assertTrue(next - backwards >= RecordingPtsNormalizer.MIN_STEP_US)
    }

    @Test
    fun `missing timestamps advance from the last DAT timestamp without mixing clocks`() {
        val normalizer = RecordingPtsNormalizer(defaultStepUs = 66_667L)
        assertEquals(0L, normalizer.normalize(5_000L))
        val next = normalizer.normalize(0L)
        assertEquals(66_667L, next)
        assertTrue(normalizer.normalize(-1L) > next)
    }
}
