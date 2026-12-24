package com.metagemini.live.gallery

/**
 * Normalizes recording timestamps onto a single monotonic clock.
 * DAT presentation times are preferred; missing or non-increasing values advance by a
 * recent frame interval instead of mixing in [System.nanoTime] or stepping by 1 us.
 */
class RecordingPtsNormalizer(
    private val defaultStepUs: Long = DEFAULT_STEP_US,
) {
    private var originUs = -1L
    private var lastRawUs = -1L
    private var lastOutUs = -1L
    private var recentStepUs = defaultStepUs.coerceIn(MIN_STEP_US, MAX_STEP_US)

    @Synchronized
    fun normalize(rawPtsUs: Long): Long {
        val raw = if (rawPtsUs > 0L) {
            rawPtsUs
        } else if (lastRawUs < 0L) {
            0L
        } else {
            lastRawUs + recentStepUs
        }

        if (lastRawUs >= 0L && raw > lastRawUs) {
            val delta = raw - lastRawUs
            if (delta in MIN_STEP_US..MAX_STEP_US) {
                recentStepUs = delta
            }
        }
        if (rawPtsUs > 0L && (lastRawUs < 0L || rawPtsUs >= lastRawUs)) {
            lastRawUs = rawPtsUs
        } else if (rawPtsUs <= 0L) {
            lastRawUs = raw
        }

        if (originUs < 0L) {
            originUs = if (rawPtsUs > 0L) rawPtsUs else raw
        }

        var out = (raw - originUs).coerceAtLeast(0L)
        if (lastOutUs >= 0L && out <= lastOutUs) {
            out = lastOutUs + recentStepUs
        }
        lastOutUs = out
        return out
    }

    @Synchronized
    fun reset() {
        originUs = -1L
        lastRawUs = -1L
        lastOutUs = -1L
        recentStepUs = defaultStepUs.coerceIn(MIN_STEP_US, MAX_STEP_US)
    }

    companion object {
        const val DEFAULT_STEP_US = 66_667L
        const val MIN_STEP_US = 16_667L
        const val MAX_STEP_US = 200_000L
    }
}
