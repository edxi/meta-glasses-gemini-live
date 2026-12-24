package com.metagemini.live.glasses

sealed class DatStreamRecoveryAction {
    data object PassThrough : DatStreamRecoveryAction()
    data class Retry(val delayMs: Long, val attempt: Int) : DatStreamRecoveryAction()
    data object RecoverSdk : DatStreamRecoveryAction()
    data object Stuck : DatStreamRecoveryAction()
}

/**
 * Bounded retry + single phone-side SDK recovery for a wedged glasses DAT service.
 */
class DatStreamRecoveryController(
    private val maxShortRetries: Int = DEFAULT_MAX_SHORT_RETRIES,
    private val retryDelaysMs: LongArray = DEFAULT_RETRY_DELAYS_MS,
) {
    @Volatile
    var shortRetriesUsed: Int = 0
        private set

    @Volatile
    var sdkRecoveryUsed: Boolean = false
        private set

    fun resetForNewStart() {
        shortRetriesUsed = 0
        sdkRecoveryUsed = false
    }

    fun onStartFailure(errorName: String?, description: String?): DatStreamRecoveryAction {
        if (!DatErrorClassifier.isStuckGlassesDatService(errorName, description)) {
            return DatStreamRecoveryAction.PassThrough
        }
        if (shortRetriesUsed < maxShortRetries) {
            val delayMs = retryDelaysMs.getOrElse(shortRetriesUsed) { retryDelaysMs.last() }
            shortRetriesUsed += 1
            return DatStreamRecoveryAction.Retry(delayMs = delayMs, attempt = shortRetriesUsed)
        }
        if (!sdkRecoveryUsed) {
            sdkRecoveryUsed = true
            return DatStreamRecoveryAction.RecoverSdk
        }
        return DatStreamRecoveryAction.Stuck
    }

    companion object {
        const val DEFAULT_MAX_SHORT_RETRIES = 2
        val DEFAULT_RETRY_DELAYS_MS = longArrayOf(1_000L, 2_000L)
    }
}
