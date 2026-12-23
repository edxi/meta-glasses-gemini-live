package com.metagemini.live.adapter

enum class VideoSamplingMode {
    /** Sample JPEG stills on a timer derived from [BackendCapabilities.maxVideoFps]. */
    THROTTLED_JPEG,

    /** Encode a JPEG only when [MediaFrameSampler.requestKeyframe] is called. */
    ON_DEMAND_KEYFRAMES,

    /** Backend does not consume camera frames. */
    NONE,
}

/**
 * Declares what media a backend can ingest so [MediaFrameSampler] can adapt the
 * glasses camera pipeline without the DAT session knowing about any vendor SDK.
 */
data class BackendCapabilities(
    val maxVideoFps: Float,
    val maxResolutionWidth: Int,
    val maxResolutionHeight: Int,
    val supportsAudio: Boolean,
    val supportsToolCalling: Boolean,
    val videoSamplingMode: VideoSamplingMode = VideoSamplingMode.THROTTLED_JPEG,
    val jpegQuality: Int = 92,
    val audioSampleRateHz: Int = 16_000,
) {
    val maxVideoDimension: Int
        get() = maxOf(maxResolutionWidth, maxResolutionHeight)

    val minFrameIntervalMs: Long
        get() = when {
            videoSamplingMode != VideoSamplingMode.THROTTLED_JPEG -> Long.MAX_VALUE
            maxVideoFps <= 0f -> Long.MAX_VALUE
            else -> (1000f / maxVideoFps).toLong().coerceAtLeast(250L)
        }

    companion object {
        val GEMINI_LIVE_DEFAULT = BackendCapabilities(
            maxVideoFps = 1.0f,
            maxResolutionWidth = 720,
            maxResolutionHeight = 1280,
            supportsAudio = true,
            supportsToolCalling = true,
            videoSamplingMode = VideoSamplingMode.THROTTLED_JPEG,
            jpegQuality = 92,
        )

        val STUB_PLACEHOLDER = BackendCapabilities(
            maxVideoFps = 1.0f,
            maxResolutionWidth = 720,
            maxResolutionHeight = 1280,
            supportsAudio = true,
            supportsToolCalling = true,
            videoSamplingMode = VideoSamplingMode.THROTTLED_JPEG,
        )
    }
}
