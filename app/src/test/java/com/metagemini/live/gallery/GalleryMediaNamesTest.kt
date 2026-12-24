package com.metagemini.live.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryMediaNamesTest {

    @Test
    fun `photo and video filenames use timestamp and matching extensions`() {
        val now = 1_704_067_200_000L // 2023-12-31 16:00:00 UTC; format is local, so only check pattern pieces
        val jpeg = GalleryMediaNames.photoFileName(now, DetectedImageFormat.JPEG)
        val heic = GalleryMediaNames.photoFileName(now, DetectedImageFormat.HEIC)
        val video = GalleryMediaNames.videoFileName(now)
        assertTrue(jpeg.startsWith("IMG_"))
        assertTrue(jpeg.endsWith(".jpg"))
        assertTrue(heic.endsWith(".heic"))
        assertTrue(video.startsWith("VID_"))
        assertTrue(video.endsWith(".mp4"))
        assertEquals("IMG_20240101_000000_2.jpg", GalleryMediaNames.uniqueDisplayName("IMG_20240101_000000.jpg", 2))
        assertEquals("VID_20240101_000000_1.mp4", GalleryMediaNames.uniqueDisplayName("VID_20240101_000000.mp4", 1))
    }

    @Test
    fun `detects JPEG HEIC and PNG magic bytes and maps MIME types`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x00)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val heic = heicHeader("heic")
        assertEquals(DetectedImageFormat.JPEG, GalleryMediaNames.detectImageFormat(jpeg))
        assertEquals(DetectedImageFormat.PNG, GalleryMediaNames.detectImageFormat(png))
        assertEquals(DetectedImageFormat.HEIC, GalleryMediaNames.detectImageFormat(heic))
        assertEquals("image/jpeg", GalleryMediaNames.mimeTypeForPhoto(jpeg))
        assertEquals("image/heic", GalleryMediaNames.mimeTypeForPhoto(heic))
        assertEquals("image/jpeg", GalleryMediaNames.mimeTypeForPhoto(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `relative path uses MediaStore folders on API 29 and falls back below that`() {
        assertEquals("Pictures/MetaGlasses", GalleryMediaNames.relativePath(GalleryMediaKind.PHOTO, 29))
        assertEquals("Movies/MetaGlasses", GalleryMediaNames.relativePath(GalleryMediaKind.VIDEO, 34))
        assertEquals(null, GalleryMediaNames.relativePath(GalleryMediaKind.PHOTO, 28))
    }

    @Test
    fun `camera paused message tells Gemini to resume streaming first`() {
        val message = GalleryMediaNames.cameraPausedMessage()
        assertTrue(message.contains("paused"))
        assertTrue(message.contains("set_video_streaming"))
    }

    private fun heicHeader(brand: String): ByteArray {
        val bytes = ByteArray(16)
        bytes[3] = 16
        bytes[4] = 'f'.code.toByte()
        bytes[5] = 't'.code.toByte()
        bytes[6] = 'y'.code.toByte()
        bytes[7] = 'p'.code.toByte()
        brand.toByteArray(Charsets.US_ASCII).copyInto(bytes, destinationOffset = 8)
        return bytes
    }
}
