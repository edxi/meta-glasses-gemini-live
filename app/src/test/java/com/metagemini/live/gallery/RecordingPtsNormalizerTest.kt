package com.metagemini.live.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingPtsNormalizerTest {

    @Test
    fun `normalizes DAT timestamps and never goes backwards`() {
        val normalizer = RecordingPtsNormalizer(fallbackStepUs = 10)
        assertEquals(0L, normalizer.normalize(1_000L))
        assertEquals(50L, normalizer.normalize(1_050L))
        assertEquals(51L, normalizer.normalize(1_050L))
        assertEquals(52L, normalizer.normalize(900L))
    }

    @Test
    fun `missing timestamps advance from the last DAT timestamp without mixing clocks`() {
        val normalizer = RecordingPtsNormalizer(fallbackStepUs = 20)
        assertEquals(0L, normalizer.normalize(5_000L))
        val next = normalizer.normalize(0L)
        assertEquals(20L, next)
        assertTrue(normalizer.normalize(-1L) > next)
    }
}
