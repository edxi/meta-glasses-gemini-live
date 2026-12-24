package com.metagemini.live.glasses

data class LiveFrameSnapshot(
    val jpeg: ByteArray,
    val capturedAtMs: Long,
)

/**
 * Holds the latest live-stream JPEG so photo capture can fall back when DAT
 * capturePhoto() times out. Stores bytes only — no Bitmap retention.
 */
class LiveFrameCache(
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
) {
    @Volatile
    private var latest: LiveFrameSnapshot? = null

    fun offer(jpeg: ByteArray, nowMs: Long) {
        if (jpeg.isEmpty()) return
        latest = LiveFrameSnapshot(jpeg = jpeg.copyOf(), capturedAtMs = nowMs)
    }

    fun recent(nowMs: Long): LiveFrameSnapshot? {
        val frame = latest ?: return null
        if (nowMs - frame.capturedAtMs > maxAgeMs) return null
        if (frame.jpeg.isEmpty()) return null
        return frame
    }

    fun clear() {
        latest = null
    }

    companion object {
        const val DEFAULT_MAX_AGE_MS = 3_000L
    }
}
