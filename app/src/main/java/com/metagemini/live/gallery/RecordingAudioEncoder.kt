package com.metagemini.live.gallery

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import java.nio.ByteBuffer
import java.util.ArrayDeque

/**
 * In-process 16 kHz mono AAC encoder for Gallery recordings.
 * Mic PCM is mixed with optional resampled AI playback PCM. No extra AudioRecord is opened.
 */
class RecordingAudioEncoder(
    private val mode: RecordingAudioMode,
    private val onFormat: (MediaFormat) -> Unit,
    private val onSample: (ByteBuffer, MediaCodec.BufferInfo) -> Unit,
) {
    private var codec: MediaCodec? = null
    private var formatAnnounced = false
    private var samplesEncoded = 0L
    private val aiPcm16k = ArrayDeque<Byte>()

    @Synchronized
    fun start(): Boolean {
        if (codec != null) return true
        return try {
            val mediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                SAMPLE_RATE,
                1,
            )
            format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_SIZE)
            mediaCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            mediaCodec.start()
            codec = mediaCodec
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to start AAC encoder", t)
            stop()
            false
        }
    }

    @Synchronized
    fun offerAiPcm24k(pcm24k: ByteArray) {
        if (!mode.includesAiVoice || pcm24k.isEmpty()) return
        val pcm16 = PcmAudioMixer.resample24kTo16k(pcm24k)
        for (b in pcm16) {
            aiPcm16k.addLast(b)
        }
        while (aiPcm16k.size > MAX_AI_BUFFER_BYTES) {
            aiPcm16k.removeFirst()
        }
    }

    @Synchronized
    fun offerMicPcm16k(pcm16k: ByteArray) {
        if (!mode.includesAudio || pcm16k.isEmpty()) return
        val mediaCodec = codec ?: return
        val mixed = if (mode.includesAiVoice) {
            PcmAudioMixer.mixPcm16(pcm16k, takeAiBytes(pcm16k.size))
        } else {
            pcm16k
        }
        try {
            drain(mediaCodec, endOfStream = false)
            var offset = 0
            while (offset < mixed.size) {
                val inputIndex = mediaCodec.dequeueInputBuffer(10_000)
                if (inputIndex < 0) {
                    drain(mediaCodec, endOfStream = false)
                    break
                }
                val input = mediaCodec.getInputBuffer(inputIndex) ?: break
                input.clear()
                val chunk = minOf(input.remaining(), mixed.size - offset)
                input.put(mixed, offset, chunk)
                val ptsUs = samplesEncoded * 1_000_000L / SAMPLE_RATE
                mediaCodec.queueInputBuffer(inputIndex, 0, chunk, ptsUs, 0)
                samplesEncoded += chunk / 2
                offset += chunk
                drain(mediaCodec, endOfStream = false)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "AAC encode failed: ${t.message}")
        }
    }

    @Synchronized
    fun finish() {
        val mediaCodec = codec ?: return
        val deadlineNs = System.nanoTime() + 1_500_000_000L
        try {
            var signaled = false
            while (!signaled && System.nanoTime() < deadlineNs) {
                val inputIndex = mediaCodec.dequeueInputBuffer(10_000)
                if (inputIndex >= 0) {
                    val ptsUs = samplesEncoded * 1_000_000L / SAMPLE_RATE
                    mediaCodec.queueInputBuffer(
                        inputIndex,
                        0,
                        0,
                        ptsUs,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                    )
                    signaled = true
                }
            }
            drain(mediaCodec, endOfStream = true, deadlineNs = deadlineNs)
        } catch (t: Throwable) {
            Log.w(TAG, "AAC finish failed: ${t.message}")
        } finally {
            stop()
        }
    }

    @Synchronized
    fun stop() {
        val mediaCodec = codec
        codec = null
        formatAnnounced = false
        aiPcm16k.clear()
        if (mediaCodec != null) {
            runCatching { mediaCodec.stop() }
            runCatching { mediaCodec.release() }
        }
    }

    private fun takeAiBytes(count: Int): ByteArray {
        val out = ByteArray(count)
        var i = 0
        while (i < count && aiPcm16k.isNotEmpty()) {
            out[i++] = aiPcm16k.removeFirst()
        }
        return out
    }

    private fun drain(mediaCodec: MediaCodec, endOfStream: Boolean, deadlineNs: Long = 0L) {
        val info = MediaCodec.BufferInfo()
        var timeoutUs = if (endOfStream) 10_000L else 5_000L
        while (true) {
            if (endOfStream && deadlineNs > 0L && System.nanoTime() >= deadlineNs) return
            val index = mediaCodec.dequeueOutputBuffer(info, timeoutUs)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!formatAnnounced) {
                        formatAnnounced = true
                        onFormat(mediaCodec.outputFormat)
                    }
                }
                index >= 0 -> {
                    val output = mediaCodec.getOutputBuffer(index)
                    if (output != null && info.size > 0 &&
                        info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    ) {
                        onSample(output, info)
                    }
                    mediaCodec.releaseOutputBuffer(index, false)
                    timeoutUs = 0L
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                else -> if (!endOfStream) return
            }
        }
    }

    companion object {
        private const val TAG = "RecordingAudioEncoder"
        const val SAMPLE_RATE = 16_000
        private const val BIT_RATE = 64_000
        private const val MAX_INPUT_SIZE = 8_192
        private const val MAX_AI_BUFFER_BYTES = 16_000 * 2
    }
}
