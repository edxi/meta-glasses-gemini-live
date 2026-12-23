package com.metagemini.live.adapter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MediaFrameSamplerTest {

    private val frame = RawGlassesFrame(
        i420 = ByteArray(12) { 1 },
        width = 2,
        height = 2,
        capturedAtMs = 1_000L,
    )

    @Test
    fun `throttled sampler emits first frame then respects min interval`() {
        val sampler = MediaFrameSampler { _, _ -> byteArrayOf(9, 9, 9) }
        sampler.applyCapabilities(
            BackendCapabilities.GEMINI_LIVE_DEFAULT.copy(maxVideoFps = 1.0f),
        )

        val first = sampler.sample(frame)
        assertNotNull(first)
        assertEquals(3, first!!.jpegBytes.size)

        val tooSoon = sampler.sample(frame.copy(capturedAtMs = 1_400L))
        assertNull(tooSoon)

        val later = sampler.sample(frame.copy(capturedAtMs = 2_000L))
        assertNotNull(later)
    }

    @Test
    fun `on-demand mode emits only after keyframe request`() {
        val sampler = MediaFrameSampler { _, _ -> byteArrayOf(1) }
        sampler.applyCapabilities(
            BackendCapabilities.STUB_PLACEHOLDER.copy(
                videoSamplingMode = VideoSamplingMode.ON_DEMAND_KEYFRAMES,
            ),
        )

        assertNull(sampler.sample(frame))
        sampler.requestKeyframe()
        val keyed = sampler.sample(frame)
        assertNotNull(keyed)
        assertEquals(true, keyed!!.isKeyframe)
        assertNull(sampler.sample(frame.copy(capturedAtMs = 5_000L)))
    }

    @Test
    fun `disabled video and NONE mode drop frames`() {
        val sampler = MediaFrameSampler { _, _ -> byteArrayOf(1) }
        sampler.setVideoEnabled(false)
        assertNull(sampler.sample(frame))

        sampler.setVideoEnabled(true)
        sampler.applyCapabilities(
            BackendCapabilities.GEMINI_LIVE_DEFAULT.copy(videoSamplingMode = VideoSamplingMode.NONE),
        )
        assertNull(sampler.sample(frame))
    }

    @Test
    fun `gemini default interval matches one fps floor`() {
        assertEquals(1000L, BackendCapabilities.GEMINI_LIVE_DEFAULT.minFrameIntervalMs)
        assertEquals(
            500L,
            BackendCapabilities.GEMINI_LIVE_DEFAULT.copy(maxVideoFps = 2.0f).minFrameIntervalMs,
        )
        assertEquals(
            250L,
            BackendCapabilities.GEMINI_LIVE_DEFAULT.copy(maxVideoFps = 8.0f).minFrameIntervalMs,
        )
    }
}
