package com.metagemini.live.gallery

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream

/**
 * Writes photos and MP4 videos into the system Gallery via MediaStore.
 * API 29+ uses RELATIVE_PATH + IS_PENDING atomic publish. Older SDKs fall back to
 * public Pictures/Movies directories (this app's minSdk is 29, but the fallback remains).
 */
class GalleryMediaStore(
    context: Context,
) : GalleryMediaSink {
    private val appContext = context.applicationContext
    private val resolver: ContentResolver = appContext.contentResolver

    override fun createPending(
        kind: GalleryMediaKind,
        displayName: String,
        mimeType: String,
        relativePath: String?,
    ): PendingGalleryItem {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            createPendingMediaStore(kind, displayName, mimeType, relativePath)
        } else {
            createPendingLegacyFile(kind, displayName, mimeType)
        }
    }

    fun openWriteDescriptor(item: PendingGalleryItem): ParcelFileDescriptor {
        val androidItem = item as? AndroidPendingGalleryItem
            ?: error("Unsupported Gallery item type")
        return androidItem.openFileDescriptor()
    }

    private fun createPendingMediaStore(
        kind: GalleryMediaKind,
        displayName: String,
        mimeType: String,
        relativePath: String?,
    ): PendingGalleryItem {
        val collection = collectionUri(kind)
        val path = relativePath ?: GalleryMediaNames.relativePath(kind, Build.VERSION.SDK_INT)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            if (!path.isNullOrBlank()) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            }
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)
            ?: error("MediaStore insert returned null for $displayName")
        return MediaStorePendingItem(
            resolver = resolver,
            uri = uri,
            displayName = displayName,
            relativePath = path,
            mimeType = mimeType,
        )
    }

    private fun createPendingLegacyFile(
        kind: GalleryMediaKind,
        displayName: String,
        mimeType: String,
    ): PendingGalleryItem {
        val directoryType = when (kind) {
            GalleryMediaKind.PHOTO -> Environment.DIRECTORY_PICTURES
            GalleryMediaKind.VIDEO -> Environment.DIRECTORY_MOVIES
        }
        val dir = File(Environment.getExternalStoragePublicDirectory(directoryType), GalleryMediaNames.ALBUM_NAME)
        if (!dir.exists() && !dir.mkdirs()) {
            error("Unable to create Gallery directory ${dir.absolutePath}")
        }
        val file = File(dir, displayName)
        return LegacyFilePendingItem(
            file = file,
            displayName = displayName,
            mimeType = mimeType,
            relativePath = "${directoryType}/${GalleryMediaNames.ALBUM_NAME}",
        )
    }

    private fun collectionUri(kind: GalleryMediaKind): Uri {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            when (kind) {
                GalleryMediaKind.PHOTO -> MediaStore.Images.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY,
                )
                GalleryMediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY,
                )
            }
        } else {
            when (kind) {
                GalleryMediaKind.PHOTO -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                GalleryMediaKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }
        }
    }
}

private interface AndroidPendingGalleryItem : PendingGalleryItem {
    fun openFileDescriptor(): ParcelFileDescriptor
}

private class MediaStorePendingItem(
    private val resolver: ContentResolver,
    private val uri: Uri,
    override val displayName: String,
    override val relativePath: String?,
    override val mimeType: String,
) : AndroidPendingGalleryItem {
    @Volatile
    private var closed = false

    override fun writeBytes(bytes: ByteArray) {
        resolver.openOutputStream(uri, "w")?.use { output ->
            output.write(bytes)
            output.flush()
        } ?: error("Unable to open Gallery output stream for $displayName")
    }

    override fun openFileDescriptor(): ParcelFileDescriptor {
        return resolver.openFileDescriptor(uri, "rw")
            ?: resolver.openFileDescriptor(uri, "w")
            ?: error("Unable to open Gallery file descriptor for $displayName")
    }

    override fun publish() {
        if (closed) return
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }
        val updated = resolver.update(uri, values, null, null)
        try {
            MediaStorePublish.requireSingleUpdate(updated)
            closed = true
        } catch (t: Throwable) {
            abort()
            throw t
        }
    }

    override fun abort() {
        if (closed) return
        closed = true
        runCatching { resolver.delete(uri, null, null) }
    }
}

private class LegacyFilePendingItem(
    private val file: File,
    override val displayName: String,
    override val mimeType: String,
    override val relativePath: String?,
) : AndroidPendingGalleryItem {
    @Volatile
    private var closed = false

    override fun writeBytes(bytes: ByteArray) {
        FileOutputStream(file).use { output ->
            output.write(bytes)
            output.flush()
        }
    }

    override fun openFileDescriptor(): ParcelFileDescriptor {
        return ParcelFileDescriptor.open(
            file,
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE,
        )
    }

    override fun publish() {
        closed = true
    }

    override fun abort() {
        if (closed) return
        closed = true
        runCatching { file.delete() }
    }
}
