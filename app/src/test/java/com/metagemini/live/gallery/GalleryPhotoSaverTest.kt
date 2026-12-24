package com.metagemini.live.gallery

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryPhotoSaverTest {

    @Test
    fun `saves HEIC original bytes with matching MIME and publishes pending item`() {
        val sink = FakeGallerySink()
        val saver = GalleryPhotoSaver(sink, sdkInt = 34, clockMs = { 1_704_067_200_000L })
        val heic = heicBytes()
        val result = saver.savePhoto(originalBytes = heic, fallbackJpegBytes = jpegBytes())
        assertTrue(result.saved)
        assertEquals("image/heic", result.mimeType)
        assertEquals("Pictures/MetaGlasses", result.relativePath)
        assertTrue(result.displayName!!.endsWith(".heic"))
        assertArrayEquals(heic, sink.lastBytes)
        assertTrue(sink.published)
        assertFalse(sink.aborted)
        assertTrue(result.userMessage().contains("Saved to Gallery"))
    }

    @Test
    fun `falls back to JPEG when original HEIC write fails`() {
        val sink = FakeGallerySink(failWriteMimeType = "image/heic")
        val saver = GalleryPhotoSaver(sink, sdkInt = 34, clockMs = { 1_704_067_200_000L })
        val result = saver.savePhoto(originalBytes = heicBytes(), fallbackJpegBytes = jpegBytes())
        assertTrue(result.saved)
        assertEquals("image/jpeg", result.mimeType)
        assertTrue(result.displayName!!.endsWith(".jpg"))
        assertArrayEquals(jpegBytes(), sink.lastBytes)
        assertTrue(sink.aborted)
        assertTrue(sink.published)
    }

    @Test
    fun `returns error fallback without throwing when MediaStore insert fails`() {
        val sink = FakeGallerySink(failAll = true)
        val saver = GalleryPhotoSaver(sink, sdkInt = 29, clockMs = { 1L })
        val result = saver.savePhoto(originalBytes = jpegBytes())
        assertFalse(result.saved)
        assertTrue(result.userMessage().contains("Gallery save failed"))
        assertFalse(sink.published)
    }

    @Test
    fun `empty photo bytes fail cleanly`() {
        val saver = GalleryPhotoSaver(FakeGallerySink(), sdkInt = 29)
        val result = saver.savePhoto(originalBytes = ByteArray(0))
        assertFalse(result.saved)
        assertEquals("Captured photo bytes were empty", result.error)
    }

    private fun jpegBytes(): ByteArray = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x01, 0x02)

    private fun heicBytes(): ByteArray {
        val bytes = ByteArray(16)
        bytes[3] = 16
        bytes[4] = 'f'.code.toByte()
        bytes[5] = 't'.code.toByte()
        bytes[6] = 'y'.code.toByte()
        bytes[7] = 'p'.code.toByte()
        "heic".toByteArray(Charsets.US_ASCII).copyInto(bytes, destinationOffset = 8)
        return bytes
    }
}

private class FakeGallerySink(
    private val failWriteMimeType: String? = null,
    private val failAll: Boolean = false,
) : GalleryMediaSink {
    var lastBytes: ByteArray? = null
    var published = false
    var aborted = false

    override fun createPending(
        kind: GalleryMediaKind,
        displayName: String,
        mimeType: String,
        relativePath: String?,
    ): PendingGalleryItem {
        if (failAll) {
            throw IllegalStateException("MediaStore insert failed for $mimeType")
        }
        return object : PendingGalleryItem {
            override val displayName: String = displayName
            override val relativePath: String? = relativePath
            override val mimeType: String = mimeType

            override fun writeBytes(bytes: ByteArray) {
                if (mimeType == failWriteMimeType) {
                    throw IllegalStateException("MediaStore write failed for $mimeType")
                }
                lastBytes = bytes
            }

            override fun publish() {
                published = true
            }

            override fun abort() {
                aborted = true
            }
        }
    }
}
