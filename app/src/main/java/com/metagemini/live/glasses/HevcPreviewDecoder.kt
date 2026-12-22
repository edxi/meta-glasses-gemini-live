package com.metagemini.live.glasses

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency HEVC decoder that renders DAT compressed frames directly to a [Surface].
 * Presentation pacing is intentionally omitted so Meeting Preview stays as close to live as possible.
 */
class HevcPreviewDecoder {

    private val started = AtomicBoolean(false)
    private val queue = LinkedBlockingQueue<QueuedFrame>(8)

    @Volatile
    private var codec: MediaCodec? = null

    @Volatile
    private var surface: Surface? = null

    @Volatile
    private var width: Int = 504

    @Volatile
    private var height: Int = 896

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var configured = false
    private var sawKeyframe = false
    private val csdCollector = HevcParameterSetCollector()

    fun setSurface(newSurface: Surface?) {
        surface = newSurface
        if (newSurface == null) {
            stopCodec()
        }
    }

    fun start(requestedWidth: Int, requestedHeight: Int) {
        width = requestedWidth.coerceAtLeast(16)
        height = requestedHeight.coerceAtLeast(16)
        if (!started.compareAndSet(false, true)) return
        val handlerThread = HandlerThread("HevcPreviewDecoder", Process.THREAD_PRIORITY_DISPLAY)
        handlerThread.start()
        thread = handlerThread
        handler = Handler(handlerThread.looper)
    }

    fun decode(accessUnit: ByteArray, presentationTimeUs: Long, isCodecConfig: Boolean) {
        if (!started.get() || accessUnit.isEmpty()) return
        val annexB = HevcNalParser.normalizeToAnnexB(accessUnit)
        csdCollector.offer(annexB)
        val frame = QueuedFrame(
            data = annexB,
            presentationTimeUs = presentationTimeUs,
            isCodecConfig = isCodecConfig || (
                HevcNalParser.extractParameterSets(annexB) != null &&
                    !HevcNalParser.containsIrap(annexB)
                ),
            isKeyframe = HevcNalParser.containsIrap(annexB),
        )
        if (!queue.offer(frame)) {
            queue.poll()
            queue.offer(frame)
        }
        handler?.post { drain() }
    }

    fun stop() {
        started.set(false)
        handler?.removeCallbacksAndMessages(null)
        queue.clear()
        stopCodec()
        thread?.quitSafely()
        thread = null
        handler = null
        csdCollector.reset()
        sawKeyframe = false
    }

    private fun drain() {
        if (!started.get()) return
        val outputSurface = surface ?: return
        if (!outputSurface.isValid) return

        if (!configured) {
            val csd = csdCollector.complete() ?: return
            if (!configureCodec(outputSurface, csd)) return
        }

        val mediaCodec = codec ?: return
        while (true) {
            val frame = queue.peek() ?: break
            if (!frame.isCodecConfig && !sawKeyframe && !frame.isKeyframe) {
                queue.poll()
                continue
            }
            val inputIndex = try {
                mediaCodec.dequeueInputBuffer(0)
            } catch (t: Throwable) {
                Log.w(TAG, "dequeueInputBuffer failed: ${t.message}")
                resetCodec()
                return
            }
            if (inputIndex < 0) break
            queue.poll()
            try {
                val input = mediaCodec.getInputBuffer(inputIndex) ?: continue
                input.clear()
                input.put(frame.data)
                var flags = 0
                if (frame.isCodecConfig) flags = flags or MediaCodec.BUFFER_FLAG_CODEC_CONFIG
                if (frame.isKeyframe) flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                mediaCodec.queueInputBuffer(
                    inputIndex,
                    0,
                    frame.data.size,
                    frame.presentationTimeUs,
                    flags,
                )
                if (frame.isKeyframe) sawKeyframe = true
            } catch (t: Throwable) {
                Log.w(TAG, "queueInputBuffer failed: ${t.message}")
                resetCodec()
                return
            }
        }
        releaseDecodedFrames(mediaCodec)
    }

    private fun releaseDecodedFrames(mediaCodec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outputIndex = try {
                mediaCodec.dequeueOutputBuffer(info, 0)
            } catch (t: Throwable) {
                Log.w(TAG, "dequeueOutputBuffer failed: ${t.message}")
                resetCodec()
                return
            }
            when {
                outputIndex >= 0 -> {
                    val render = info.size > 0
                    try {
                        mediaCodec.releaseOutputBuffer(outputIndex, render)
                    } catch (t: Throwable) {
                        Log.w(TAG, "releaseOutputBuffer failed: ${t.message}")
                    }
                }
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                else -> return
            }
        }
    }

    private fun configureCodec(outputSurface: Surface, csd: ByteArray): Boolean {
        return try {
            val mediaCodec = createDecoder()
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
            format.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            format.setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            mediaCodec.configure(format, outputSurface, null, 0)
            mediaCodec.start()
            codec = mediaCodec
            configured = true
            sawKeyframe = false
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to configure HEVC preview decoder", t)
            stopCodec()
            false
        }
    }

    private fun createDecoder(): MediaCodec {
        val mime = MediaFormat.MIMETYPE_VIDEO_HEVC
        val infos = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
        val hardware = infos.firstOrNull { info ->
            !info.isEncoder &&
                !info.isSoftwareOnly &&
                info.name !in BLOCKED_DECODERS &&
                info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
        if (hardware != null) {
            Log.i(TAG, "Using HEVC decoder ${hardware.name}")
            return MediaCodec.createByCodecName(hardware.name)
        }
        val software = infos.firstOrNull { info ->
            !info.isEncoder &&
                info.isSoftwareOnly &&
                info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
        return if (software != null) {
            Log.i(TAG, "Using software HEVC decoder ${software.name}")
            MediaCodec.createByCodecName(software.name)
        } else {
            MediaCodec.createDecoderByType(mime)
        }
    }

    private fun resetCodec() {
        stopCodec()
        sawKeyframe = false
    }

    private fun stopCodec() {
        configured = false
        val mediaCodec = codec
        codec = null
        if (mediaCodec != null) {
            runCatching { mediaCodec.stop() }
            runCatching { mediaCodec.release() }
        }
    }

    private data class QueuedFrame(
        val data: ByteArray,
        val presentationTimeUs: Long,
        val isCodecConfig: Boolean,
        val isKeyframe: Boolean,
    )

    companion object {
        private const val TAG = "HevcPreviewDecoder"
        // Known-bad HEVC decoders on some MediaTek/Exynos devices; skip them when possible.
        private val BLOCKED_DECODERS = setOf("OMX.Exynos.hevc.dec", "c2.mtk.hevc.decoder")
    }
}
