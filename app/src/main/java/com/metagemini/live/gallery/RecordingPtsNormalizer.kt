package com.metagemini.live.gallery

/**
 * Normalizes recording timestamps onto a single monotonic clock.
 * DAT presentation times are preferred; missing values advance by [fallbackStepUs]
 * instead of mixing in [System.nanoTime].
 */
class RecordingPtsNormalizer(
    private val fallbackStepUs: Long = 66_666L,
) {
    private var originUs = -1L
    private var lastRawUs = -1L
    private var lastOutUs = -1L

    @Synchronized
    fun normalize(rawPtsUs: Long): Long {
        val raw = if (rawPtsUs > 0L) {
            rawPtsUs
        } else if (lastRawUs < 0L) {
            0L
        } else {
            lastRawUs + fallbackStepUs
        }
        lastRawUs = raw
        if (originUs < 0L) {
            originUs = raw
        }
        var out = (raw - originUs).coerceAtLeast(0L)
        if (lastOutUs >= 0L && out <= lastOutUs) {
            out = lastOutUs + 1L
        }
        lastOutUs = out
        return out
    }

    @Synchronized
    fun reset() {
        originUs = -1L
        lastRawUs = -1L
        lastOutUs = -1L
    }
}
