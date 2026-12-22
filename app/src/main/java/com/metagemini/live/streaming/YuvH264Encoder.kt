package com.metagemini.live.streaming

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import com.metagemini.live.glasses.VideoFrameConverter
import java.nio.ByteBuffer

/**
 * Fallback low-latency H.264 encoder used only when DAT delivers decoded YUV instead of HEVC
 * (MockDeviceKit / compressVideo unavailable). Meeting Preview on real glasses uses HEVC passthrough.
 */
class YuvH264Encoder(
    private val onEncoded: (ByteArray, Boolean) -> Unit,
) {
    private var codec: MediaCodec? = null
    private var width = 0
    private var height = 0
    private var colorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar

    @Synchronized
    fun encodeI420(i420: ByteArray, frameWidth: Int, frameHeight: Int, presentationTimeUs: Long) {
        if (frameWidth <= 0 || frameHeight <= 0) return
        if (codec == null || width != frameWidth || height != frameHeight) {
            if (!start(frameWidth, frameHeight)) return
        }
        val mediaCodec = codec ?: return
        val nv12 = i420ToNv12(i420, frameWidth, frameHeight) ?: return
        try {
            val inputIndex = mediaCodec.dequeueInputBuffer(10_000)
            if (inputIndex >= 0) {
                val input = mediaCodec.getInputBuffer(inputIndex) ?: return
                input.clear()
                input.put(nv12)
                mediaCodec.queueInputBuffer(inputIndex, 0, nv12.size, presentationTimeUs, 0)
            }
            drain(mediaCodec)
        } catch (t: Throwable) {
            Log.w(TAG, "H.264 encode failed: ${t.message}")
        }
    }

    @Synchronized
    fun stop() {
        val mediaCodec = codec
        codec = null
        if (mediaCodec != null) {
            runCatching { mediaCodec.stop() }
            runCatching { mediaCodec.release() }
        }
    }

    private fun start(frameWidth: Int, frameHeight: Int): Boolean {
        stop()
        return try {
            val mediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            colorFormat = pickColorFormat(mediaCodec)
            val format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                frameWidth,
                frameHeight,
            )
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
            format.setInteger(MediaFormat.KEY_BIT_RATE, bitrateFor(frameWidth, frameHeight))
            format.setInteger(MediaFormat.KEY_FRAME_RATE, 24)
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            format.setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            mediaCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            mediaCodec.start()
            codec = mediaCodec
            width = frameWidth
            height = frameHeight
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to start H.264 encoder", t)
            stop()
            false
        }
    }

    private fun drain(mediaCodec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = mediaCodec.dequeueOutputBuffer(info, 0)
            if (index < 0) return
            val output: ByteBuffer? = mediaCodec.getOutputBuffer(index)
            if (output != null && info.size > 0) {
                val bytes = ByteArray(info.size)
                output.position(info.offset)
                output.get(bytes)
                val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                onEncoded(bytes, isConfig)
            }
            mediaCodec.releaseOutputBuffer(index, false)
        }
    }

    private fun pickColorFormat(mediaCodec: MediaCodec): Int {
        val caps = mediaCodec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val preferred = intArrayOf(
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
        )
        return preferred.firstOrNull { candidate -> caps.colorFormats.contains(candidate) }
            ?: MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
    }

    private fun i420ToNv12(i420: ByteArray, frameWidth: Int, frameHeight: Int): ByteArray? {
        val required = frameWidth * frameHeight * 3 / 2
        if (i420.size < required) return null
        if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
            return i420.copyOf(required)
        }
        // NV12 = Y + U/V interleaved. Convert via NV21 then swap chroma pairs.
        val nv21 = VideoFrameConverter.i420ToNv21(i420, frameWidth, frameHeight)
        val frameSize = frameWidth * frameHeight
        var i = frameSize
        while (i + 1 < nv21.size) {
            val v = nv21[i]
            nv21[i] = nv21[i + 1]
            nv21[i + 1] = v
            i += 2
        }
        return nv21
    }

    private fun bitrateFor(frameWidth: Int, frameHeight: Int): Int {
        val pixels = frameWidth * frameHeight
        return (pixels * 3).coerceIn(800_000, 4_000_000)
    }

    companion object {
        private const val TAG = "YuvH264Encoder"
    }
}
