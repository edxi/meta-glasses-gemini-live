package com.metagemini.live.gallery

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class GalleryMediaKind {
    PHOTO,
    VIDEO,
}

enum class DetectedImageFormat(
    val mimeType: String,
    val extension: String,
) {
    JPEG("image/jpeg", "jpg"),
    HEIC("image/heic", "heic"),
    PNG("image/png", "png"),
    UNKNOWN("image/jpeg", "jpg"),
}

data class GallerySaveResult(
    val saved: Boolean,
    val displayName: String? = null,
    val relativePath: String? = null,
    val mimeType: String? = null,
    val error: String? = null,
) {
    fun userMessage(): String {
        return if (saved) {
            val folder = relativePath?.trimEnd('/') ?: "Gallery"
            "Saved to Gallery as $folder/${displayName ?: "media"}."
        } else {
            "Gallery save failed: ${error ?: "unknown error"}."
        }
    }
}

/**
 * Pure JVM helpers for Gallery filenames, MIME types, and image-format detection.
 * MediaStore I/O lives in [GalleryMediaStore] so these rules stay unit-testable.
 */
object GalleryMediaNames {
    const val ALBUM_NAME = "MetaGlasses"
    const val PHOTO_RELATIVE_PATH = "Pictures/$ALBUM_NAME"
    const val VIDEO_RELATIVE_PATH = "Movies/$ALBUM_NAME"
    const val VIDEO_MIME_TYPE = "video/mp4"
    const val PHOTO_TIMESTAMP_PATTERN = "yyyyMMdd_HHmmss"

    fun photoFileName(nowMs: Long, format: DetectedImageFormat): String {
        return "IMG_${timestamp(nowMs)}.${format.extension}"
    }

    fun videoFileName(nowMs: Long): String {
        return "VID_${timestamp(nowMs)}.mp4"
    }

    fun uniqueDisplayName(baseName: String, attempt: Int): String {
        if (attempt <= 0) return baseName
        val dot = baseName.lastIndexOf('.')
        return if (dot <= 0) {
            "${baseName}_$attempt"
        } else {
            "${baseName.substring(0, dot)}_$attempt${baseName.substring(dot)}"
        }
    }

    fun relativePath(kind: GalleryMediaKind, sdkInt: Int): String? {
        if (sdkInt < 29) return null
        return when (kind) {
            GalleryMediaKind.PHOTO -> PHOTO_RELATIVE_PATH
            GalleryMediaKind.VIDEO -> VIDEO_RELATIVE_PATH
        }
    }

    fun detectImageFormat(bytes: ByteArray): DetectedImageFormat {
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) {
            return DetectedImageFormat.JPEG
        }
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()
        ) {
            return DetectedImageFormat.PNG
        }
        if (isHeic(bytes)) {
            return DetectedImageFormat.HEIC
        }
        return DetectedImageFormat.UNKNOWN
    }

    fun mimeTypeForPhoto(bytes: ByteArray, fallbackMime: String? = null): String {
        val detected = detectImageFormat(bytes)
        if (detected != DetectedImageFormat.UNKNOWN) return detected.mimeType
        return fallbackMime?.takeIf { it.startsWith("image/") } ?: DetectedImageFormat.JPEG.mimeType
    }

    fun isHeic(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        if (bytes[4] != 'f'.code.toByte() ||
            bytes[5] != 't'.code.toByte() ||
            bytes[6] != 'y'.code.toByte() ||
            bytes[7] != 'p'.code.toByte()
        ) {
            return false
        }
        val brand = String(bytes, 8, 4, Charsets.US_ASCII).lowercase(Locale.US)
        return brand in HEIC_BRANDS
    }

    fun cameraPausedMessage(): String {
        return "The glasses camera is paused and released for native capture. " +
            "Resume video streaming first with set_video_streaming(enabled=true)."
    }

    private fun timestamp(nowMs: Long): String {
        return SimpleDateFormat(PHOTO_TIMESTAMP_PATTERN, Locale.US).format(Date(nowMs))
    }

    private val HEIC_BRANDS = setOf("heic", "heix", "heif", "mif1", "msf1", "hevc", "hevx")
}
