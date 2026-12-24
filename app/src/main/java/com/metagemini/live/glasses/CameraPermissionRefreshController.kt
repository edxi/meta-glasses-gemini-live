package com.metagemini.live.glasses

/**
 * 3-state camera permission policy: serialize refreshes, retry transient DAT
 * connectivity failures, and never treat those failures as [CameraPermissionState.DENIED].
 */
class CameraPermissionRefreshController(
    private val retryDelaysMs: LongArray = DEFAULT_RETRY_DELAYS_MS,
) {
    @Volatile
    var state: CameraPermissionState = CameraPermissionState.UNKNOWN
        private set

    @Volatile
    var inFlight: Boolean = false
        private set

    @Volatile
    var pendingRefresh: Boolean = false
        private set

    fun beginRefresh(): Boolean {
        if (inFlight) {
            pendingRefresh = true
            return false
        }
        inFlight = true
        return true
    }

    fun finishRefresh(): Boolean {
        inFlight = false
        val again = pendingRefresh
        pendingRefresh = false
        return again
    }

    fun applyGranted(): CameraPermissionState {
        state = CameraPermissionState.GRANTED
        return state
    }

    fun applyDenied(): CameraPermissionState {
        state = CameraPermissionState.DENIED
        return state
    }

    fun applyRequestResult(granted: Boolean): CameraPermissionState {
        return if (granted) applyGranted() else applyDenied()
    }

    /**
     * Transient connectivity errors keep [GRANTED] if already confirmed, otherwise
     * stay [UNKNOWN]. They never become [DENIED].
     */
    fun applyTransientFailure(): CameraPermissionState {
        if (state != CameraPermissionState.GRANTED) {
            state = CameraPermissionState.UNKNOWN
        }
        return state
    }

    fun applyNonTransientFailure(): CameraPermissionState {
        if (state != CameraPermissionState.GRANTED && state != CameraPermissionState.DENIED) {
            state = CameraPermissionState.UNKNOWN
        }
        return state
    }

    fun retryDelayMs(attemptIndex: Int): Long? = retryDelaysMs.getOrNull(attemptIndex)

    fun shouldRetry(
        transientFailure: Boolean,
        devicesPresent: Boolean,
        preGoLive: Boolean,
        attemptIndex: Int,
    ): Boolean {
        if (!transientFailure) return false
        if (retryDelayMs(attemptIndex) == null) return false
        return devicesPresent || preGoLive
    }

    fun shouldRefreshWhenDevicesAppear(previousCount: Int, newCount: Int, registered: Boolean): Boolean {
        return registered && previousCount <= 0 && newCount > 0
    }

    fun shouldRefreshWhenLinkBecomesReady(previouslyConnected: Boolean, nowConnected: Boolean, registered: Boolean): Boolean {
        return registered && !previouslyConnected && nowConnected
    }

    fun shouldRefreshOnForeground(registered: Boolean): Boolean = registered

    fun shouldRefreshBeforeGoLive(): Boolean = state != CameraPermissionState.GRANTED

    companion object {
        val DEFAULT_RETRY_DELAYS_MS = longArrayOf(500L, 1_000L, 2_000L, 4_000L)
    }
}
