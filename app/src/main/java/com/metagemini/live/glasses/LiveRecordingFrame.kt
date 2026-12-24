package com.metagemini.live.glasses

sealed interface LiveRecordingFrame {
    val width: Int
    val height: Int
    val presentationTimeUs: Long

    data class Yuv(
        val i420: ByteArray,
        override val width: Int,
        override val height: Int,
        override val presentationTimeUs: Long,
    ) : LiveRecordingFrame

    data class Hevc(
        val data: ByteArray,
        override val width: Int,
        override val height: Int,
        override val presentationTimeUs: Long,
        val isCodecConfig: Boolean,
    ) : LiveRecordingFrame
}

data class CapturedGlassesPhoto(
    val geminiJpeg: ByteArray,
    val galleryBytes: ByteArray,
    val galleryMimeType: String,
    val jpegFallbackBytes: ByteArray,
    val usedLiveFrameFallback: Boolean = false,
    val captureFailureReason: String? = null,
)
