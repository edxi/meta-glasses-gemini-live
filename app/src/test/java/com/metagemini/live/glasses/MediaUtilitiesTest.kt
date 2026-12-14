package com.metagemini.live.glasses

import com.metagemini.live.audio.VoiceAudioEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaUtilitiesTest {

    @Test
    fun `i420ToNv21 interleaves V before U while preserving Y plane`() {
        // 4x2 frame => 8 Y bytes, 2 U bytes, 2 V bytes
        val i420 = byteArrayOf(
            // Y plane (8 bytes)
            10, 11, 12, 13, 14, 15, 16, 17,
            // U plane (2 bytes)
            100, 101,
            // V plane (2 bytes)
            200.toByte(), 201.toByte(),
        )

        val nv21 = VideoFrameConverter.i420ToNv21(i420, width = 4, height = 2)

        val expected = byteArrayOf(
            10, 11, 12, 13, 14, 15, 16, 17,
            200.toByte(), 100,
            201.toByte(), 101,
        )
        assertArrayEquals(expected, nv21)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `i420ToNv21 rejects undersized buffer`() {
        VideoFrameConverter.i420ToNv21(ByteArray(4), width = 4, height = 2)
    }

    @Test
    fun `computeNormalizedRms returns zero for silence and positive for signal`() {
        val silence = ByteArray(3200)
        assertEquals(0f, VoiceAudioEngine.computeNormalizedRms(silence), 0.0001f)

        // Constant amplitude 4000 (little-endian: 0xA0, 0x0F)
        val signal = ByteArray(3200)
        for (i in 0 until signal.size step 2) {
            signal[i] = (4000 and 0xFF).toByte()
            signal[i + 1] = ((4000 shr 8) and 0xFF).toByte()
        }
        val rms = VoiceAudioEngine.computeNormalizedRms(signal)
        assertEquals(0.5f, rms, 0.01f)
        assertTrue(rms in 0.45f..0.55f)
    }

    @Test
    fun `computeScaledDimensions preserves native 720x1280 HIGH glasses frame without downscaling`() {
        val (w, h) = VideoFrameConverter.computeScaledDimensions(720, 1280, maxDimension = 1280)
        assertEquals(720, w)
        assertEquals(1280, h)
    }

    @Test
    fun `computeScaledDimensions scales oversized 4K source proportionally`() {
        val (w, h) = VideoFrameConverter.computeScaledDimensions(2160, 3840, maxDimension = 1280)
        assertEquals(720, w)
        assertEquals(1280, h)
    }
}
