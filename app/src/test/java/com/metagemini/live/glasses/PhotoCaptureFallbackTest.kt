package com.metagemini.live.glasses

import com.metagemini.live.gallery.DetectedImageFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoCaptureFallbackTest {

    @Test
    fun `high-res success path keeps DAT photo and does not use live-frame fallback`() {
        val highRes = CapturedGlassesPhoto(
            geminiJpeg = byteArrayOf(1, 2, 3),
            galleryBytes = byteArrayOf(9, 8, 7),
            galleryMimeType = DetectedImageFormat.HEIC.mimeType,
            jpegFallbackBytes = byteArrayOf(1, 2, 3),
        )
        val decision = PhotoCaptureFallback.resolve(
            highResPhoto = highRes,
            captureError = null,
            streamActive = true,
            liveFrame = LiveFrameSnapshot(byteArrayOf(4, 5, 6), capturedAtMs = 10L),
        )
        val success = decision as PhotoCaptureDecision.HighRes
        assertFalse(success.photo.usedLiveFrameFallback)
        assertArrayEquals(byteArrayOf(9, 8, 7), success.photo.galleryBytes)
    }

    @Test
    fun `capturePhoto timeout falls back to a recent live frame`() {
        val liveJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x11)
        val decision = PhotoCaptureFallback.resolve(
            highResPhoto = null,
            captureError = "Photo capture timed out after 10000ms",
            streamActive = true,
            liveFrame = LiveFrameSnapshot(liveJpeg, capturedAtMs = 50L),
        )
        val fallback = decision as PhotoCaptureDecision.LiveFrameFallback
        assertTrue(fallback.photo.usedLiveFrameFallback)
        assertArrayEquals(liveJpeg, fallback.photo.galleryBytes)
        assertTrue(fallback.reason.contains("timed out"))
    }

    @Test
    fun `fails clearly when capturePhoto fails and no recent live frame exists`() {
        val decision = PhotoCaptureFallback.resolve(
            highResPhoto = null,
            captureError = "Photo capture timed out after 10000ms",
            streamActive = true,
            liveFrame = null,
        )
        val failed = decision as PhotoCaptureDecision.Failed
        assertTrue(failed.message.contains("timed out"))
        assertTrue(failed.message.contains("Pictures/MetaGlasses"))
    }

    @Test
    fun `live frame cache expires stale JPEGs and stores copies`() {
        val cache = LiveFrameCache(maxAgeMs = 3_000L)
        val jpeg = byteArrayOf(1, 2, 3)
        cache.offer(jpeg, nowMs = 1_000L)
        jpeg[0] = 9
        val recent = cache.recent(nowMs = 2_500L)
        assertArrayEquals(byteArrayOf(1, 2, 3), recent!!.jpeg)
        assertEquals(null, cache.recent(nowMs = 5_000L))
    }
}
