package com.metagemini.live.gallery

/**
 * Abstraction over MediaStore writes so photo-save and recorder orchestration can be unit-tested
 * without an Android device.
 */
interface GalleryMediaSink {
    fun createPending(
        kind: GalleryMediaKind,
        displayName: String,
        mimeType: String,
        relativePath: String?,
    ): PendingGalleryItem
}

interface PendingGalleryItem {
    val displayName: String
    val relativePath: String?
    val mimeType: String

    fun writeBytes(bytes: ByteArray)

    fun publish()

    fun abort()
}
