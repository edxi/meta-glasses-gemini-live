package com.metagemini.live.glasses

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

data class EncodedVideoFrame(
    val previewBitmap: Bitmap,
    val geminiJpeg: ByteArray?,
    val previewJpeg: ByteArray,
)

/**
 * High-fidelity image pipeline converting raw I420 YUV frames emitted by Meta Wearables DAT SDK
 * into live preview Bitmaps and single-pass high-quality JPEG payloads for Gemini Live API.
 *
 * Crucially, avoids double-JPEG compression (I420 -> JPEG -> Bitmap -> JPEG) when the incoming
 * frame already fits within [maxDimension] (such as Meta DAT's native 720x1280 HIGH stream):
 * Gemini receives the exact single-pass JPEG compressed directly from raw YUV pixels.
 */
object VideoFrameConverter {

    /**
     * Pure JVM-testable conversion from planar I420 (YYYY... U... V...) to semi-planar NV21
     * (YYYY... VUVU...) expected by Android's [YuvImage].
     */
    fun i420ToNv21(i420: ByteArray, width: Int, height: Int): ByteArray {
        val frameSize = width * height
        val quarterSize = frameSize / 4
        val requiredSize = frameSize + quarterSize * 2
        require(width > 0 && height > 0) { "Invalid dimensions: ${width}x$height" }
        require(i420.size >= requiredSize) {
            "I420 buffer too small: ${i420.size} < $requiredSize for ${width}x$height"
        }

        val nv21 = ByteArray(requiredSize)
        System.arraycopy(i420, 0, nv21, 0, frameSize)

        val uOffset = frameSize
        val vOffset = frameSize + quarterSize
        var dst = frameSize
        for (i in 0 until quarterSize) {
            nv21[dst++] = i420[vOffset + i]
            nv21[dst++] = i420[uOffset + i]
        }
        return nv21
    }

    /**
     * Fast I420 -> ARGB_8888 conversion for Meeting Preview fallback when the DAT stream
     * delivers decoded YUV instead of compressed HEVC. Avoids the JPEG encode/decode round-trip.
     */
    fun i420ToArgbBitmap(i420: ByteArray, width: Int, height: Int): Bitmap? {
        val frameSize = width * height
        val required = frameSize * 3 / 2
        if (width <= 0 || height <= 0 || i420.size < required) return null
        val argb = IntArray(frameSize)
        val uOffset = frameSize
        val vOffset = frameSize + frameSize / 4
        var out = 0
        for (row in 0 until height) {
            val uvRow = (row / 2) * (width / 2)
            for (col in 0 until width) {
                val y = i420[row * width + col].toInt() and 0xFF
                val uvIndex = uvRow + (col / 2)
                val u = (i420[uOffset + uvIndex].toInt() and 0xFF) - 128
                val v = (i420[vOffset + uvIndex].toInt() and 0xFF) - 128
                val r = (y + ((359 * v) shr 8)).coerceIn(0, 255)
                val g = (y - ((88 * u + 183 * v) shr 8)).coerceIn(0, 255)
                val b = (y + ((454 * u) shr 8)).coerceIn(0, 255)
                argb[out++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Computes aspect-ratio-preserving target dimensions capped at [maxDimension] on the longest
     * edge, returning the original dimensions unchanged when already within bounds.
     */
    fun computeScaledDimensions(width: Int, height: Int, maxDimension: Int): Pair<Int, Int> {
        require(width > 0 && height > 0) { "Invalid dimensions: ${width}x$height" }
        val longest = max(width, height)
        if (maxDimension <= 0 || longest <= maxDimension) {
            return width to height
        }
        val scale = maxDimension.toFloat() / longest.toFloat()
        val targetW = (width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (height * scale).roundToInt().coerceAtLeast(1)
        return targetW to targetH
    }

    /**
     * Copies remaining bytes from a [ByteBuffer] without disturbing its position/limit.
     */
    fun copyBufferBytes(buffer: ByteBuffer): ByteArray {
        val duplicate = buffer.asReadOnlyBuffer()
        if (duplicate.position() == duplicate.limit() && duplicate.capacity() > 0) {
            duplicate.rewind()
        }
        val bytes = ByteArray(duplicate.remaining())
        duplicate.get(bytes)
        return bytes
    }

    /**
     * Single-pass YUV -> JPEG pipeline:
     * 1. Converts raw I420 -> NV21 once.
     * 2. Compresses NV21 directly to a single-pass JPEG at [geminiJpegQuality] (when sending to
     *    Gemini) or preview quality (when preview-only).
     * 3. Decodes [previewBitmap] for the HUD viewfinder.
     * 4. If [encodeForGemini] is true and the frame already fits within [maxDimension]
     *    (e.g., native 720x1280 HIGH glasses stream), returns that exact single-pass JPEG
     *    with ZERO second compression pass and ZERO downscaling.
     */
    fun processI420Frame(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        encodeForGemini: Boolean,
        maxDimension: Int = 1280,
        geminiJpegQuality: Int = 92,
        previewJpegQuality: Int = 85,
    ): EncodedVideoFrame? {
        val i420 = copyBufferBytes(buffer)
        val required = width * height * 3 / 2
        if (width <= 0 || height <= 0 || i420.size < required) return null

        val nv21 = i420ToNv21(i420, width, height)
        val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
        val clampedGeminiQ = geminiJpegQuality.coerceIn(50, 98)
        val encodeQuality = if (encodeForGemini) clampedGeminiQ else previewJpegQuality.coerceIn(50, 95)

        val out = ByteArrayOutputStream()
        if (!yuvImage.compressToJpeg(Rect(0, 0, width, height), encodeQuality, out)) {
            return null
        }
        val directJpeg = out.toByteArray()
        val previewBitmap = BitmapFactory.decodeByteArray(directJpeg, 0, directJpeg.size) ?: return null

        val geminiJpeg = if (!encodeForGemini) {
            null
        } else {
            val (targetW, targetH) = computeScaledDimensions(width, height, maxDimension)
            if (targetW == width && targetH == height) {
                // Zero double-compression: send the exact single-pass JPEG encoded from raw YUV!
                directJpeg
            } else {
                // Source exceeds maxDimension (e.g. 4K mock camera): high-quality bilinear downscale
                bitmapToHighQualityJpeg(
                    bitmap = previewBitmap,
                    maxDimension = maxDimension,
                    jpegQuality = clampedGeminiQ,
                )
            }
        }

        return EncodedVideoFrame(
            previewBitmap = previewBitmap,
            geminiJpeg = geminiJpeg,
            previewJpeg = directJpeg,
        )
    }

    /**
     * Compresses an Android [Bitmap] to a high-fidelity JPEG, preserving native resolution
     * unless it exceeds [maxDimension].
     */
    fun bitmapToHighQualityJpeg(
        bitmap: Bitmap,
        maxDimension: Int = 1920,
        jpegQuality: Int = 95,
    ): ByteArray {
        val (targetW, targetH) = computeScaledDimensions(bitmap.width, bitmap.height, maxDimension)
        val scaledBitmap = if (targetW != bitmap.width || targetH != bitmap.height) {
            Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        } else {
            bitmap
        }

        val out = ByteArrayOutputStream()
        scaledBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(50, 98), out)
        if (scaledBitmap !== bitmap) {
            scaledBitmap.recycle()
        }
        return out.toByteArray()
    }

    /**
     * Decodes still capture bytes (such as HEIC returned by Meta glasses photo capture) and
     * re-encodes to a high-fidelity JPEG suitable for Gemini Live vision.
     */
    fun imageBytesToHighQualityJpeg(
        encodedBytes: ByteArray,
        maxDimension: Int = 1920,
        jpegQuality: Int = 95,
    ): ByteArray? {
        val decoded = BitmapFactory.decodeByteArray(encodedBytes, 0, encodedBytes.size) ?: return null
        return try {
            bitmapToHighQualityJpeg(
                bitmap = decoded,
                maxDimension = maxDimension,
                jpegQuality = jpegQuality,
            )
        } finally {
            decoded.recycle()
        }
    }
}
