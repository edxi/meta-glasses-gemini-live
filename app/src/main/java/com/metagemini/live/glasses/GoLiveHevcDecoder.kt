package com.metagemini.live.glasses

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import java.nio.ByteBuffer

/**
 * Decodes Go Live HEVC access units to Bitmaps so Gemini JPEG forwarding and the HUD
 * preview keep working if DAT delivers compressed frames while compressVideo=false.
 */
class GoLiveHevcDecoder {
    private val csdCollector = HevcParameterSetCollector()
    private var codec: MediaCodec? = null
    private var configured = false
    private var sawKeyframe = false
    private var width = 720
    private var height = 1280

    @Synchronized
    fun decodeToBitmap(
        accessUnit: ByteArray,
        frameWidth: Int,
        frameHeight: Int,
        presentationTimeUs: Long,
        isCodecConfig: Boolean,
    ): Bitmap? {
        if (accessUnit.isEmpty()) return null
        width = frameWidth.coerceAtLeast(16)
        height = frameHeight.coerceAtLeast(16)
        val annexB = HevcNalParser.normalizeToAnnexB(accessUnit)
        csdCollector.offer(annexB)
        if (!configured && !configure()) return null
        val mediaCodec = codec ?: return null
        val keyframe = HevcNalParser.containsIrap(annexB)
        if (!isCodecConfig && !sawKeyframe && !keyframe) return null
        try {
            val inputIndex = mediaCodec.dequeueInputBuffer(10_000)
            if (inputIndex >= 0) {
                val input = mediaCodec.getInputBuffer(inputIndex) ?: return drainBitmap(mediaCodec)
                input.clear()
                if (annexB.size > input.capacity()) {
                    mediaCodec.queueInputBuffer(inputIndex, 0, 0, 0, 0)
                } else {
                    input.put(annexB)
                    var flags = 0
                    if (isCodecConfig) flags = flags or MediaCodec.BUFFER_FLAG_CODEC_CONFIG
                    if (keyframe) flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                    mediaCodec.queueInputBuffer(inputIndex, 0, annexB.size, presentationTimeUs, flags)
                    if (keyframe) sawKeyframe = true
                }
            }
            return drainBitmap(mediaCodec)
        } catch (t: Throwable) {
            Log.w(TAG, "Go Live HEVC decode failed: ${t.message}")
            return null
        }
    }

    @Synchronized
    fun reset() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        configured = false
        sawKeyframe = false
        csdCollector.reset()
    }

    private fun configure(): Boolean {
        val csd = csdCollector.complete() ?: return false
        return try {
            val mediaCodec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
            format.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
            )
            mediaCodec.configure(format, null, null, 0)
            mediaCodec.start()
            codec = mediaCodec
            configured = true
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to configure Go Live HEVC decoder: ${t.message}")
            reset()
            false
        }
    }

    private fun drainBitmap(mediaCodec: MediaCodec): Bitmap? {
        val info = MediaCodec.BufferInfo()
        var bitmap: Bitmap? = null
        while (true) {
            val index = mediaCodec.dequeueOutputBuffer(info, 0)
            if (index < 0) break
            val image = mediaCodec.getOutputImage(index)
            if (image != null && info.size > 0) {
                bitmap?.recycle()
                bitmap = imageToBitmap(image)
                image.close()
            }
            mediaCodec.releaseOutputBuffer(index, false)
        }
        return bitmap
    }

    private fun imageToBitmap(image: Image): Bitmap? {
        val planes = image.planes
        if (planes.size < 3) return null
        val width = image.width
        val height = image.height
        val i420 = ByteArray(width * height * 3 / 2)
        copyPlane(planes[0], width, height, i420, 0, width)
        copyPlane(planes[1], width / 2, height / 2, i420, width * height, width / 2)
        copyPlane(planes[2], width / 2, height / 2, i420, width * height + width * height / 4, width / 2)
        return VideoFrameConverter.i420ToArgbBitmap(i420, width, height)
    }

    private fun copyPlane(
        plane: Image.Plane,
        width: Int,
        height: Int,
        dst: ByteArray,
        dstOffset: Int,
        dstRowStride: Int,
    ) {
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        var output = dstOffset
        for (row in 0 until height) {
            var input = row * rowStride
            for (col in 0 until width) {
                dst[output + col] = buffer.get(input)
                input += pixelStride
            }
            output += dstRowStride
        }
    }

    companion object {
        private const val TAG = "GoLiveHevcDecoder"
    }
}
