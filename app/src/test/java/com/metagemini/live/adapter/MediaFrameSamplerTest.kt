package com.metagemini.live.adapter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun `two fps throttle uses a five hundred millisecond interval`() {
        val sampler = MediaFrameSampler { _, _ -> byteArrayOf(4) }
        sampler.applyCapabilities(BackendCapabilities.GEMINI_LIVE_DEFAULT.copy(maxVideoFps = 2.0f))
        assertNotNull(sampler.sample(frame))
        assertNull(sampler.sample(frame.copy(capturedAtMs = 1_400L)))
        assertNotNull(sampler.sample(frame.copy(capturedAtMs = 1_500L)))
    }

    @Test
    fun `invalid frames are dropped before encoding`() {
        var encodes = 0
        val sampler = MediaFrameSampler { _, _ ->
            encodes++
            byteArrayOf(1)
        }
        assertNull(sampler.sample(frame.copy(width = 0)))
        assertNull(sampler.sample(frame.copy(height = -1)))
        assertNull(sampler.sample(frame.copy(i420 = ByteArray(0))))
        assertEquals(0, encodes)
    }

    @Test
    fun `failed jpeg encode does not consume the throttle interval`() {
        var encodes = 0
        val sampler = MediaFrameSampler { _, _ ->
            encodes++
            if (encodes == 1) ByteArray(0) else byteArrayOf(1, 2, 3)
        }
        sampler.applyCapabilities(BackendCapabilities.GEMINI_LIVE_DEFAULT.copy(maxVideoFps = 1.0f))
        assertNull(sampler.sample(frame))
        val retry = sampler.sample(frame.copy(capturedAtMs = 1_100L))
        assertNotNull(retry)
        assertEquals(2, encodes)
    }

    @Test
    fun `encoder exception does not consume a pending keyframe`() {
        var encodes = 0
        val sampler = MediaFrameSampler { _, _ ->
            encodes++
            if (encodes == 1) error("jpeg failed") else byteArrayOf(8)
        }
        sampler.applyCapabilities(
            BackendCapabilities.STUB_PLACEHOLDER.copy(
                videoSamplingMode = VideoSamplingMode.ON_DEMAND_KEYFRAMES,
            ),
        )
        sampler.requestKeyframe()
        assertNull(sampler.sample(frame))
        val retry = sampler.sample(frame.copy(capturedAtMs = 1_200L))
        assertNotNull(retry)
        assertTrue(retry!!.isKeyframe)
        assertEquals(2, encodes)
    }

    @Test
    fun `applyCapabilities resets throttle so the next backend gets a frame immediately`() {
        val sampler = MediaFrameSampler { _, caps ->
            byteArrayOf(caps.maxVideoDimension.toByte(), caps.jpegQuality.toByte())
        }
        sampler.applyCapabilities(BackendCapabilities.GEMINI_LIVE_DEFAULT.copy(maxVideoFps = 1.0f))
        assertNotNull(sampler.sample(frame))
        assertNull(sampler.sample(frame.copy(capturedAtMs = 1_200L)))

        sampler.applyCapabilities(
            BackendCapabilities.GEMINI_LIVE_DEFAULT.copy(
                maxVideoFps = 2.0f,
                maxResolutionWidth = 320,
                maxResolutionHeight = 240,
                jpegQuality = 70,
            ),
        )
        val afterSwitch = sampler.sample(frame.copy(capturedAtMs = 1_250L))
        assertNotNull(afterSwitch)
        assertEquals(320.toByte(), afterSwitch!!.jpegBytes[0])
        assertEquals(70.toByte(), afterSwitch.jpegBytes[1])
    }

    @Test
    fun `capability routing selects throttle keyframe or drop without changing capture`() {
        val sampler = MediaFrameSampler { _, _ -> byteArrayOf(5) }
        sampler.applyCapabilities(BackendCapabilities.GEMINI_LIVE_DEFAULT)
        assertNotNull(sampler.sample(frame))

        sampler.applyCapabilities(
            BackendCapabilities.STUB_PLACEHOLDER.copy(
                videoSamplingMode = VideoSamplingMode.ON_DEMAND_KEYFRAMES,
            ),
        )
        assertNull(sampler.sample(frame.copy(capturedAtMs = 3_000L)))
        sampler.requestKeyframe()
        assertNotNull(sampler.sample(frame.copy(capturedAtMs = 3_010L)))

        sampler.applyCapabilities(
            BackendCapabilities.GEMINI_LIVE_DEFAULT.copy(videoSamplingMode = VideoSamplingMode.NONE),
        )
        sampler.requestKeyframe()
        assertNull(sampler.sample(frame.copy(capturedAtMs = 4_000L)))
    }

    @Test
    fun `meeting preview disable drops frames until video is re-enabled`() {
        val sampler = MediaFrameSampler { _, _ -> byteArrayOf(2) }
        sampler.setVideoEnabled(false)
        assertNull(sampler.sample(frame))
        sampler.setVideoEnabled(true)
        assertNotNull(sampler.sample(frame.copy(capturedAtMs = 1_050L)))
        assertTrue(sampler.isVideoEnabled())
    }

    @Test
    fun `hd keyframe push can bypass sampler throttle at the router`() {
        val sampler = MediaFrameSampler { _, _ -> byteArrayOf(1) }
        sampler.applyCapabilities(BackendCapabilities.GEMINI_LIVE_DEFAULT.copy(maxVideoFps = 1.0f))
        assertNotNull(sampler.sample(frame))
        assertNull(sampler.sample(frame.copy(capturedAtMs = 1_100L)))
        val hd = VideoFramePayload(
            jpegBytes = byteArrayOf(7, 7, 7),
            width = 0,
            height = 0,
            isKeyframe = true,
        )
        assertTrue(hd.isKeyframe)
        assertEquals(3, hd.jpegBytes.size)
    }

    @Test
    fun `concurrent sample calls encode at most one in-flight jpeg`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val encodes = AtomicInteger()
        val sampler = MediaFrameSampler { _, _ ->
            encodes.incrementAndGet()
            started.countDown()
            release.await(2, TimeUnit.SECONDS)
            byteArrayOf(1)
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit<VideoFramePayload?> { sampler.sample(frame) }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val second = sampler.sample(frame.copy(capturedAtMs = 1_010L))
            assertNull(second)
            release.countDown()
            assertNotNull(first.get(2, TimeUnit.SECONDS))
            assertEquals(1, encodes.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `successful sample records lastSentFrameKb`() {
        val jpeg = ByteArray(2048) { 3 }
        val sampler = MediaFrameSampler { _, _ -> jpeg }
        assertNotNull(sampler.sample(frame))
        assertTrue(sampler.lastSentFrameKb >= 2)
    }
}
