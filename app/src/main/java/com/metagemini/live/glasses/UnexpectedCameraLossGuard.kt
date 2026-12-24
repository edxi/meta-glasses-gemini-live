package com.metagemini.live.glasses

/**
 * Distinguishes DAT's initial startup STOPPED from a real mid-session camera loss.
 * Meta DAT emits StreamState.STOPPED immediately after DeviceSession STARTED, then
 * STARTING -> STREAMING. That first STOPPED must not look like a disconnect.
 */
class UnexpectedCameraLossGuard {
    @Volatile
    var hasSeenSessionStarted: Boolean = false
        private set

    @Volatile
    var hasSeenStreamStartingOrStreaming: Boolean = false
        private set

    @Volatile
    var hasSeenStreamActive: Boolean = false
        private set

    fun resetForNewStart() {
        hasSeenSessionStarted = false
        hasSeenStreamStartingOrStreaming = false
        hasSeenStreamActive = false
    }

    fun onSessionStarted() {
        hasSeenSessionStarted = true
    }

    fun onStreamStarting() {
        hasSeenStreamStartingOrStreaming = true
    }

    fun onStreamStreaming() {
        hasSeenStreamStartingOrStreaming = true
        hasSeenStreamActive = true
    }

    fun shouldReportUnexpectedStreamStop(intentionalStop: Boolean): Boolean {
        return !intentionalStop && hasSeenStreamActive
    }

    fun shouldReportUnexpectedSessionStop(intentionalStop: Boolean): Boolean {
        return !intentionalStop && hasSeenSessionStarted && hasSeenStreamActive
    }
}
