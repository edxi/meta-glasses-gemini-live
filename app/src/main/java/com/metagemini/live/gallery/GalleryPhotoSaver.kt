package com.metagemini.live.gallery

import android.util.Log

/**
 * Saves a captured glasses still into the phone Gallery. Failures never throw to callers:
 * Gemini Live photo forwarding must continue even if MediaStore is unavailable.
 */
class GalleryPhotoSaver(
    private val sink: GalleryMediaSink,
    private val sdkInt: Int = 29,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    fun savePhoto(
        originalBytes: ByteArray,
        fallbackJpegBytes: ByteArray? = null,
        preferredMimeType: String? = null,
    ): GallerySaveResult {
        if (originalBytes.isEmpty() && (fallbackJpegBytes == null || fallbackJpegBytes.isEmpty())) {
            Log.w(TAG, "Gallery photo save skipped: captured photo bytes were empty")
            return GallerySaveResult(saved = false, error = "Captured photo bytes were empty")
        }
        Log.i(TAG, "Gallery photo save start bytes=${originalBytes.size} mimeHint=$preferredMimeType")

        val primaryBytes = if (originalBytes.isNotEmpty()) originalBytes else fallbackJpegBytes!!
        val detected = GalleryMediaNames.detectImageFormat(primaryBytes)
        val format = if (detected == DetectedImageFormat.UNKNOWN) {
            DetectedImageFormat.JPEG
        } else {
            detected
        }
        val mimeType = preferredMimeType?.takeIf { it.startsWith("image/") }
            ?: GalleryMediaNames.mimeTypeForPhoto(primaryBytes, preferredMimeType)

        val primary = writePhoto(primaryBytes, format, mimeType)
        if (primary.saved) {
            Log.i(TAG, "Gallery photo saved ${primary.relativePath}/${primary.displayName} mime=${primary.mimeType}")
            return primary
        }
        Log.w(TAG, "Gallery photo primary save failed: ${primary.error}")

        val fallback = fallbackJpegBytes
        if (fallback != null &&
            fallback.isNotEmpty() &&
            !fallback.contentEquals(primaryBytes)
        ) {
            val fallbackResult = writePhoto(
                bytes = fallback,
                format = DetectedImageFormat.JPEG,
                mimeType = DetectedImageFormat.JPEG.mimeType,
            )
            if (fallbackResult.saved) {
                Log.i(TAG, "Gallery photo saved via JPEG fallback ${fallbackResult.relativePath}/${fallbackResult.displayName}")
                return fallbackResult
            }
            val error = listOfNotNull(primary.error, fallbackResult.error).joinToString("; ")
            Log.e(TAG, "Gallery photo save failed: $error")
            return GallerySaveResult(
                saved = false,
                error = error,
            )
        }
        Log.e(TAG, "Gallery photo save failed: ${primary.error}")
        return primary
    }

    private fun writePhoto(
        bytes: ByteArray,
        format: DetectedImageFormat,
        mimeType: String,
    ): GallerySaveResult {
        val relativePath = GalleryMediaNames.relativePath(GalleryMediaKind.PHOTO, sdkInt)
        var lastError: String? = null
        repeat(MAX_NAME_ATTEMPTS) { attempt ->
            val displayName = GalleryMediaNames.uniqueDisplayName(
                GalleryMediaNames.photoFileName(clockMs(), format),
                attempt,
            )
            val pending = try {
                sink.createPending(
                    kind = GalleryMediaKind.PHOTO,
                    displayName = displayName,
                    mimeType = mimeType,
                    relativePath = relativePath,
                )
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
                Log.w(TAG, "Gallery photo MediaStore insert failed for $displayName: $lastError")
                return@repeat
            }
            try {
                pending.writeBytes(bytes)
                pending.publish()
                return GallerySaveResult(
                    saved = true,
                    displayName = pending.displayName,
                    relativePath = pending.relativePath ?: relativePath,
                    mimeType = pending.mimeType,
                )
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
                Log.e(TAG, "Gallery photo write/publish failed for $displayName: $lastError", t)
                runCatching { pending.abort() }
            }
        }
        return GallerySaveResult(
            saved = false,
            mimeType = mimeType,
            relativePath = relativePath,
            error = lastError ?: "Unable to create Gallery photo entry",
        )
    }

    companion object {
        private const val TAG = "GalleryPhotoSaver"
        private const val MAX_NAME_ATTEMPTS = 5
    }
}
