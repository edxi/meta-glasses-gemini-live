package com.metagemini.live.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoRecordingStateMachineTest {

    @Test
    fun `start duplicate start stop and idle transitions`() {
        var now = 1_000L
        val machine = VideoRecordingStateMachine(clockMs = { now })

        val started = machine.start(cameraAvailable = true, liveSessionActive = true)
        assertTrue(started.ok)
        assertEquals(VideoRecordingStatus.RECORDING, machine.status)
        assertTrue(started.displayName!!.startsWith("VID_"))

        val duplicate = machine.start(cameraAvailable = true, liveSessionActive = true)
        assertTrue(duplicate.ok)
        assertTrue(duplicate.alreadyInState)
        assertEquals(VideoRecordingStatus.RECORDING, machine.status)

        now = 4_500L
        val stopping = machine.beginStop(RecordingFinalizeReason.USER_STOP)
        assertTrue(stopping.ok)
        assertEquals(3_500L, stopping.durationMs)
        assertEquals(VideoRecordingStatus.FINALIZING, machine.status)

        machine.markIdle()
        val stopIdle = machine.beginStop(RecordingFinalizeReason.USER_STOP)
        assertFalse(stopIdle.ok)
        assertTrue(stopIdle.alreadyInState)
        assertEquals("No video recording is in progress.", stopIdle.message)
    }

    @Test
    fun `auto-finalize on stopLiveSession and camera release succeeds even when idle`() {
        val machine = VideoRecordingStateMachine(clockMs = { 10L })
        machine.start(cameraAvailable = true, liveSessionActive = true)

        val sessionStop = machine.beginStop(RecordingFinalizeReason.STOP_LIVE_SESSION)
        assertTrue(sessionStop.ok)
        machine.markIdle()

        val idleSessionStop = machine.beginStop(RecordingFinalizeReason.STOP_LIVE_SESSION)
        assertTrue(idleSessionStop.ok)
        assertTrue(idleSessionStop.alreadyInState)

        machine.start(cameraAvailable = true, liveSessionActive = true)
        val cameraRelease = machine.beginStop(RecordingFinalizeReason.CAMERA_RELEASE)
        assertTrue(cameraRelease.ok)
        assertEquals(VideoRecordingStatus.FINALIZING, machine.status)
    }

    @Test
    fun `start is rejected when camera is paused or live session is inactive`() {
        val machine = VideoRecordingStateMachine()
        val noSession = machine.start(cameraAvailable = true, liveSessionActive = false)
        assertFalse(noSession.ok)
        assertTrue(noSession.message.contains("Go Live"))

        val paused = machine.start(cameraAvailable = false, liveSessionActive = true)
        assertFalse(paused.ok)
        assertTrue(paused.message.contains("set_video_streaming"))
        assertEquals(VideoRecordingStatus.IDLE, machine.status)
    }
}
