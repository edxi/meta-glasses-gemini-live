package com.metagemini.live.adapter

import android.util.Log
import com.metagemini.live.glasses.VideoFrameConverter
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class RawGlassesFrame(
    val i420: ByteArray,
    val width: Int,
    val height: Int,
    val capturedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Bridges raw DAT I420 frames to the active [AiBackendAdapter] according to that
 * backend's [BackendCapabilities]. Preview decoding stays in [com.metagemini.live.glasses.GlassesSessionManager];
 * this class only decides whether and how to encode a JPEG for the AI backend.
 */
class MediaFrameSampler(
    private val encodeJpeg: (RawGlassesFrame, BackendCapabilities) -> ByteArray? = ::defaultEncodeJpeg,
) {
    private val capabilitiesRef = AtomicReference(BackendCapabilities.GEMINI_LIVE_DEFAULT)
    private val videoEnabled = AtomicBoolean(true)
    private val lastSentMs = AtomicLong(0L)
    private val keyframeRequested = AtomicBoolean(false)
    private val encoding = AtomicBoolean(false)

    @Volatile
    var lastSentFrameKb: Int = 0
        private set

    val capabilities: BackendCapabilities
        get() = capabilitiesRef.get()

    fun applyCapabilities(capabilities: BackendCapabilities) {
        capabilitiesRef.set(capabilities)
        lastSentMs.set(0L)
        keyframeRequested.set(false)
    }

    fun setVideoEnabled(enabled: Boolean) {
        videoEnabled.set(enabled)
        if (!enabled) {
            keyframeRequested.set(false)
        }
    }

    fun isVideoEnabled(): Boolean = videoEnabled.get()

    fun requestKeyframe() {
        keyframeRequested.set(true)
    }

    /**
     * Returns a JPEG payload when the active backend should receive this frame,
     * otherwise null. Safe to call from the DAT video collector thread.
     */
    fun sample(frame: RawGlassesFrame): VideoFramePayload? {
        val caps = capabilitiesRef.get()
        if (!videoEnabled.get() || caps.videoSamplingMode == VideoSamplingMode.NONE) {
            return null
        }
        if (frame.width <= 0 || frame.height <= 0 || frame.i420.isEmpty()) {
            return null
        }

        if (!encoding.compareAndSet(false, true)) return null

        return try {
            val activeCaps = capabilitiesRef.get()
            if (!videoEnabled.get() || activeCaps.videoSamplingMode == VideoSamplingMode.NONE) {
                return null
            }
            val now = frame.capturedAtMs
            val shouldEncode = when (activeCaps.videoSamplingMode) {
                VideoSamplingMode.NONE -> false
                VideoSamplingMode.ON_DEMAND_KEYFRAMES -> keyframeRequested.get()
                VideoSamplingMode.THROTTLED_JPEG -> {
                    val interval = activeCaps.minFrameIntervalMs
                    val last = lastSentMs.get()
                    last == 0L || now - last >= interval
                }
            }
            if (!shouldEncode) {
                null
            } else {
                val jpeg = encodeJpeg(frame, activeCaps)
                if (jpeg == null || jpeg.isEmpty()) {
                    null
                } else {
                    lastSentMs.set(now)
                    if (activeCaps.videoSamplingMode == VideoSamplingMode.ON_DEMAND_KEYFRAMES) {
                        keyframeRequested.set(false)
                    }
                    lastSentFrameKb = ((jpeg.size + 512) / 1024).coerceAtLeast(1)
                    VideoFramePayload(
                        jpegBytes = jpeg,
                        width = frame.width,
                        height = frame.height,
                        capturedAtMs = now,
                        isKeyframe = activeCaps.videoSamplingMode == VideoSamplingMode.ON_DEMAND_KEYFRAMES,
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "JPEG sample failed: ${t.message}")
            null
        } finally {
            encoding.set(false)
        }
    }

    companion object {
        private const val TAG = "MediaFrameSampler"

        fun defaultEncodeJpeg(frame: RawGlassesFrame, caps: BackendCapabilities): ByteArray? {
            val processed = VideoFrameConverter.processI420Frame(
                buffer = ByteBuffer.wrap(frame.i420),
                width = frame.width,
                height = frame.height,
                encodeForGemini = true,
                maxDimension = caps.maxVideoDimension,
                geminiJpegQuality = caps.jpegQuality,
            )
            return processed?.geminiJpeg
        }
    }
}
