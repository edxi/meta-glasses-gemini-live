package com.metagemini.live.glasses

sealed interface PhotoCaptureDecision {
    data class HighRes(val photo: CapturedGlassesPhoto) : PhotoCaptureDecision
    data class LiveFrameFallback(
        val photo: CapturedGlassesPhoto,
        val reason: String,
    ) : PhotoCaptureDecision
    data class Failed(val message: String) : PhotoCaptureDecision
}

object PhotoCaptureFallback {
    fun resolve(
        highResPhoto: CapturedGlassesPhoto?,
        captureError: String?,
        streamActive: Boolean,
        liveFrame: LiveFrameSnapshot?,
    ): PhotoCaptureDecision {
        if (highResPhoto != null && highResPhoto.geminiJpeg.isNotEmpty()) {
            return PhotoCaptureDecision.HighRes(highResPhoto)
        }
        val reason = captureError?.ifBlank { null } ?: "DAT high-res photo capture failed"
        if (streamActive && liveFrame != null && liveFrame.jpeg.isNotEmpty()) {
            val jpeg = liveFrame.jpeg
            return PhotoCaptureDecision.LiveFrameFallback(
                photo = CapturedGlassesPhoto(
                    geminiJpeg = jpeg,
                    galleryBytes = jpeg,
                    galleryMimeType = "image/jpeg",
                    jpegFallbackBytes = jpeg,
                    usedLiveFrameFallback = true,
                    captureFailureReason = reason,
                ),
                reason = reason,
            )
        }
        return PhotoCaptureDecision.Failed(
            "$reason. No recent live video frame was available to save to Pictures/MetaGlasses.",
        )
    }
}
