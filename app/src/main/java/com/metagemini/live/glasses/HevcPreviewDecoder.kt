package com.metagemini.live.glasses

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency HEVC decoder that renders DAT compressed frames directly to a [Surface].
 * All MediaCodec work is confined to a dedicated HandlerThread.
 */
class HevcPreviewDecoder {

    private val started = AtomicBoolean(false)
    private val queue = LinkedBlockingQueue<QueuedFrame>(8)
    private val csdCollector = HevcParameterSetCollector()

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
    private var lastSps: ByteArray? = null
    private var usingSoftwareFallback = false

    fun setSurface(newSurface: Surface?) {
        val decoderHandler = handler
        if (decoderHandler == null) {
            surface = newSurface
            return
        }
        decoderHandler.post {
            surface = newSurface
            if (newSurface == null) {
                stopCodecOnDecoderThread()
            } else {
                drainOnDecoderThread()
            }
        }
    }

    fun start(requestedWidth: Int, requestedHeight: Int) {
        width = requestedWidth.coerceAtLeast(16)
        height = requestedHeight.coerceAtLeast(16)
        if (!started.compareAndSet(false, true)) {
            handler?.post { drainOnDecoderThread() }
            return
        }
        val handlerThread = HandlerThread("HevcPreviewDecoder", Process.THREAD_PRIORITY_DISPLAY)
        handlerThread.start()
        thread = handlerThread
        handler = Handler(handlerThread.looper)
    }

    fun decode(accessUnit: ByteArray, presentationTimeUs: Long, isCodecConfig: Boolean) {
        if (!started.get() || accessUnit.isEmpty()) return
        val annexB = HevcNalParser.normalizeToAnnexB(accessUnit)
        csdCollector.offer(annexB)
        maybeHandleSpsChange(annexB)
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
        handler?.post { drainOnDecoderThread() }
    }

    fun resetForRestart(requestedWidth: Int, requestedHeight: Int) {
        stop()
        start(requestedWidth, requestedHeight)
    }

    fun stop() {
        started.set(false)
        val decoderHandler = handler
        val decoderThread = thread
        queue.clear()
        if (decoderHandler != null) {
            val done = CountDownLatch(1)
            decoderHandler.post {
                queue.clear()
                stopCodecOnDecoderThread()
                csdCollector.reset()
                lastSps = null
                sawKeyframe = false
                usingSoftwareFallback = false
                done.countDown()
            }
            runCatching { done.await(750, TimeUnit.MILLISECONDS) }
        } else {
            csdCollector.reset()
        }
        decoderThread?.quitSafely()
        thread = null
        handler = null
        surface = null
    }

    private fun maybeHandleSpsChange(annexB: ByteArray) {
        var sps: ByteArray? = null
        HevcNalParser.forEachNalUnit(annexB) { start, type, end ->
            if (type == HevcNalParser.NAL_SPS) {
                sps = annexB.copyOfRange(start, end)
            }
        }
        val nextSps = sps ?: return
        val previous = lastSps
        lastSps = nextSps
        if (previous != null && !previous.contentEquals(nextSps)) {
            handler?.post {
                Log.i(TAG, "HEVC SPS changed; reconfiguring preview decoder")
                stopCodecOnDecoderThread()
                drainOnDecoderThread()
            }
        }
    }

    private fun drainOnDecoderThread() {
        if (!started.get()) return
        val outputSurface = surface ?: return
        if (!outputSurface.isValid) return

        if (!configured) {
            val csd = csdCollector.complete() ?: return
            if (!configureCodecOnDecoderThread(outputSurface, csd)) return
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
                handleDecoderFailure()
                return
            }
            if (inputIndex < 0) break
            queue.poll()
            try {
                val input = mediaCodec.getInputBuffer(inputIndex) ?: continue
                input.clear()
                if (frame.data.size > input.capacity()) {
                    Log.w(TAG, "Dropping HEVC frame larger than decoder input buffer (${frame.data.size} > ${input.capacity()})")
                    mediaCodec.queueInputBuffer(inputIndex, 0, 0, 0, 0)
                    continue
                }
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
                handleDecoderFailure()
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
                handleDecoderFailure()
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
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = mediaCodec.outputFormat
                    val newWidth = format.getInteger(MediaFormat.KEY_WIDTH)
                    val newHeight = format.getInteger(MediaFormat.KEY_HEIGHT)
                    if (newWidth > 0 && newHeight > 0 && (newWidth != width || newHeight != height)) {
                        Log.i(TAG, "Decoder output format changed to ${newWidth}x$newHeight")
                        width = newWidth
                        height = newHeight
                    }
                }
                else -> return
            }
        }
    }

    private fun configureCodecOnDecoderThread(outputSurface: Surface, csd: ByteArray): Boolean {
        val candidates = decoderCandidates()
        for (candidate in candidates) {
            try {
                val mediaCodec = if (candidate != null) {
                    MediaCodec.createByCodecName(candidate)
                } else {
                    MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
                }
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height)
                format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
                format.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                format.setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                mediaCodec.configure(format, outputSurface, null, 0)
                mediaCodec.start()
                codec = mediaCodec
                configured = true
                sawKeyframe = false
                Log.i(TAG, "Using HEVC decoder ${candidate ?: mediaCodec.name}")
                return true
            } catch (t: Throwable) {
                Log.w(TAG, "HEVC decoder ${candidate ?: "default"} failed: ${t.message}")
                stopCodecOnDecoderThread()
            }
        }
        return false
    }

    private fun decoderCandidates(): List<String?> {
        val mime = MediaFormat.MIMETYPE_VIDEO_HEVC
        val infos = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
        val hardware = infos.filter { info -> isHardwareDecoder(info) }.map { it.name }
        val software = infos.filter { info -> !isHardwareDecoder(info) }.map { it.name }
        val ordered = if (usingSoftwareFallback) software + hardware else hardware + software
        return ordered.distinct() + listOf(null)
    }

    private fun isHardwareDecoder(info: MediaCodecInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated
        } else {
            !info.isSoftwareOnly
        }
    }

    private fun handleDecoderFailure() {
        if (!usingSoftwareFallback) {
            usingSoftwareFallback = true
            Log.w(TAG, "Falling back to software HEVC decoder")
        }
        stopCodecOnDecoderThread()
    }

    private fun stopCodecOnDecoderThread() {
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
    }
}
