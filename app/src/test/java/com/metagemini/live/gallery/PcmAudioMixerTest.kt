package com.metagemini.live.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmAudioMixerTest {

    @Test
    fun `resamples 24kHz PCM to 16kHz with 3 to 2 sample ratio`() {
        val pcm24 = pcmOf(ShortArray(6) { (it * 1000).toShort() })
        val pcm16 = PcmAudioMixer.resample24kTo16k(pcm24)
        assertEquals(8, pcm16.size)
        assertEquals(0, PcmAudioMixer.readSample(pcm16, 0))
    }

    @Test
    fun `mixes silence mic-only and mic plus AI with overflow clamping`() {
        val silence = pcmOf(shortArrayOf(0, 0, 0))
        val mic = pcmOf(shortArrayOf(1000, -2000, 3000))
        val ai = pcmOf(shortArrayOf(500, 500, 500))

        val silentMix = PcmAudioMixer.mixPcm16(silence, silence)
        assertEquals(0, PcmAudioMixer.readSample(silentMix, 0))

        val micOnly = PcmAudioMixer.mixPcm16(mic, null)
        assertEquals(1000, PcmAudioMixer.readSample(micOnly, 0))
        assertEquals(-2000, PcmAudioMixer.readSample(micOnly, 1))

        val mixed = PcmAudioMixer.mixPcm16(mic, ai)
        assertEquals(1500, PcmAudioMixer.readSample(mixed, 0))
        assertEquals(-1500, PcmAudioMixer.readSample(mixed, 1))

        val loudMic = pcmOf(shortArrayOf(30_000, -30_000))
        val loudAi = pcmOf(shortArrayOf(10_000, -10_000))
        val clamped = PcmAudioMixer.mixPcm16(loudMic, loudAi)
        assertEquals(Short.MAX_VALUE.toInt(), PcmAudioMixer.readSample(clamped, 0))
        assertEquals(Short.MIN_VALUE.toInt(), PcmAudioMixer.readSample(clamped, 1))
        assertTrue(clamped.size == 4)
    }

    private fun pcmOf(samples: ShortArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        samples.forEachIndexed { index, sample ->
            PcmAudioMixer.writeSample(out, index, sample.toInt())
        }
        return out
    }
}
