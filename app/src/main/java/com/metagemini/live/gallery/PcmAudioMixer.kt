package com.metagemini.live.gallery

/**
 * Pure JVM helpers for 16-bit little-endian mono PCM mixing and 24 kHz -> 16 kHz resampling.
 */
object PcmAudioMixer {
    fun resample24kTo16k(pcm24k: ByteArray): ByteArray {
        val inSamples = pcm24k.size / 2
        if (inSamples <= 0) return ByteArray(0)
        val outSamples = (inSamples * 2) / 3
        if (outSamples <= 0) return ByteArray(0)
        val out = ByteArray(outSamples * 2)
        for (i in 0 until outSamples) {
            val srcPos = i * 1.5
            val leftIndex = srcPos.toInt().coerceAtMost(inSamples - 1)
            val rightIndex = (leftIndex + 1).coerceAtMost(inSamples - 1)
            val frac = (srcPos - leftIndex).toFloat()
            val left = readSample(pcm24k, leftIndex)
            val right = readSample(pcm24k, rightIndex)
            val mixed = (left + ((right - left) * frac)).toInt()
            writeSample(out, i, mixed)
        }
        return out
    }

    fun mixPcm16(mic: ByteArray, other: ByteArray?): ByteArray {
        val sampleCount = mic.size / 2
        val out = ByteArray(sampleCount * 2)
        val otherSamples = (other?.size ?: 0) / 2
        for (i in 0 until sampleCount) {
            val a = readSample(mic, i)
            val b = if (other != null && i < otherSamples) readSample(other, i) else 0
            writeSample(out, i, a + b)
        }
        return out
    }

    fun readSample(pcm: ByteArray, index: Int): Int {
        val offset = index * 2
        val lo = pcm[offset].toInt() and 0xFF
        val hi = pcm[offset + 1].toInt()
        return (hi shl 8) or lo
    }

    fun writeSample(pcm: ByteArray, index: Int, sample: Int) {
        val clamped = sample.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        val offset = index * 2
        pcm[offset] = (clamped and 0xFF).toByte()
        pcm[offset + 1] = ((clamped shr 8) and 0xFF).toByte()
    }
}
