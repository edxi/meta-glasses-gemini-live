package com.metagemini.live.glasses

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnexpectedCameraLossGuardTest {

    @Test
    fun `startup STOPPED then STARTING then STREAMING does not report camera loss`() {
        val guard = UnexpectedCameraLossGuard()
        guard.resetForNewStart()
        guard.onSessionStarted()

        assertFalse(guard.shouldReportUnexpectedStreamStop(intentionalStop = false))
        guard.onStreamStarting()
        assertFalse(guard.shouldReportUnexpectedStreamStop(intentionalStop = false))
        guard.onStreamStreaming()
        assertTrue(guard.hasSeenStreamActive)
    }

    @Test
    fun `STREAMING then STOPPED without intentional stop reports camera loss`() {
        val guard = UnexpectedCameraLossGuard()
        guard.resetForNewStart()
        guard.onSessionStarted()
        guard.onStreamStarting()
        guard.onStreamStreaming()

        assertTrue(guard.shouldReportUnexpectedStreamStop(intentionalStop = false))
        assertTrue(guard.shouldReportUnexpectedSessionStop(intentionalStop = false))
        assertFalse(guard.shouldReportUnexpectedStreamStop(intentionalStop = true))
        assertFalse(guard.shouldReportUnexpectedSessionStop(intentionalStop = true))
    }

    @Test
    fun `reset clears lifecycle flags for the next start cycle`() {
        val guard = UnexpectedCameraLossGuard()
        guard.onSessionStarted()
        guard.onStreamStreaming()
        guard.resetForNewStart()
        assertFalse(guard.hasSeenSessionStarted)
        assertFalse(guard.hasSeenStreamActive)
        assertFalse(guard.shouldReportUnexpectedStreamStop(intentionalStop = false))
    }
}
