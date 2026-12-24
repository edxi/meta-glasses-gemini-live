package com.metagemini.live.glasses

import com.metagemini.live.gallery.RecordingCommandResult
import com.metagemini.live.gallery.RecordingFinalizeReason
import com.metagemini.live.gallery.VideoRecordingStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCameraStreamingControllerTest {

    @Test
    fun `set_video_streaming false releases camera and true reacquires it`() = runBlocking {
        val camera = FakeCameraPort(streaming = true)
        val recording = FakeRecordingPort()
        val controller = LiveCameraStreamingController(
            camera = camera,
            recording = recording,
            isLiveSessionActive = { true },
            canStartCamera = { true },
        )

        val paused = controller.setVideoStreaming(false)
        assertTrue(paused.ok)
        assertFalse(paused.enabled)
        assertFalse(camera.isStreaming)
        assertEquals(1, camera.stopCount)
        assertTrue(controller.cameraReleasedForNativeCapture)
        assertTrue(paused.message.contains("released"))
        assertEquals(RecordingFinalizeReason.CAMERA_RELEASE, recording.lastStopReason)

        val captureBlocked = controller.captureBlockedReason()
        assertTrue(captureBlocked!!.contains("set_video_streaming"))
        val recordBlocked = controller.startRecording()
        assertFalse(recordBlocked.ok)

        val resumed = controller.setVideoStreaming(true)
        assertTrue(resumed.ok)
        assertTrue(resumed.enabled)
        assertTrue(camera.isStreaming)
        assertEquals(1, camera.startCount)
        assertFalse(controller.cameraReleasedForNativeCapture)
        assertEquals(null, controller.captureBlockedReason())
    }

    @Test
    fun `pause reports failure when camera release times out`() = runBlocking {
        val camera = FakeCameraPort(streaming = true, stopSucceeds = false)
        val controller = LiveCameraStreamingController(
            camera = camera,
            recording = FakeRecordingPort(),
            isLiveSessionActive = { true },
            canStartCamera = { true },
        )
        val paused = controller.setVideoStreaming(false)
        assertFalse(paused.ok)
        assertTrue(paused.cameraHeld)
        assertTrue(paused.message.contains("timed out"))
        assertTrue(controller.cameraReleasedForNativeCapture)
    }

    @Test
    fun `startRecording is rejected while camera pause is in flight`() = runBlocking {
        val camera = FakeCameraPort(streaming = true, stopDelayMs = 150L)
        val recording = FakeRecordingPort()
        val controller = LiveCameraStreamingController(
            camera = camera,
            recording = recording,
            isLiveSessionActive = { true },
            canStartCamera = { true },
        )
        val pauseJob = launch { controller.setVideoStreaming(false) }
        delay(30L)
        val rejected = controller.startRecording()
        pauseJob.join()
        assertFalse(rejected.ok)
        assertTrue(
            rejected.message.contains("in progress") ||
                rejected.message.contains("set_video_streaming") ||
                rejected.message.contains("paused"),
        )
    }

    @Test
    fun `stopLiveSession finalizes recording and ignores in-flight resume`() = runBlocking {
        val camera = FakeCameraPort(streaming = true)
        val recording = FakeRecordingPort()
        var live = true
        val controller = LiveCameraStreamingController(
            camera = camera,
            recording = recording,
            isLiveSessionActive = { live },
            canStartCamera = { true },
        )
        controller.setVideoStreaming(false)
        recording.recording = true

        live = false
        controller.onStopLiveSession()
        assertEquals(RecordingFinalizeReason.STOP_LIVE_SESSION, recording.lastStopReason)
        assertFalse(recording.recording)
        assertFalse(camera.isStreaming)

        val resumeAfterStop = controller.setVideoStreaming(true)
        assertFalse(resumeAfterStop.ok)
        assertTrue(resumeAfterStop.message.contains("Go Live"))
    }

    @Test
    fun `resume reports error when camera cannot start`() = runBlocking {
        val camera = FakeCameraPort(streaming = false, startSucceeds = false)
        val controller = LiveCameraStreamingController(
            camera = camera,
            recording = FakeRecordingPort(),
            isLiveSessionActive = { true },
            canStartCamera = { true },
        )
        controller.setVideoStreaming(false)
        val resumed = controller.setVideoStreaming(true)
        assertFalse(resumed.ok)
        assertTrue(resumed.message.contains("Failed to re-acquire"))
        assertTrue(controller.cameraReleasedForNativeCapture)
    }

    @Test
    fun `unexpected camera loss finalizes recording`() = runBlocking {
        val recording = FakeRecordingPort().apply { recording = true }
        val controller = LiveCameraStreamingController(
            camera = FakeCameraPort(streaming = true),
            recording = recording,
            isLiveSessionActive = { true },
            canStartCamera = { true },
        )
        val result = controller.onUnexpectedCameraLoss()
        assertEquals(RecordingFinalizeReason.ERROR, recording.lastStopReason)
        assertFalse(recording.recording)
        assertTrue(result.ok)
        assertTrue(controller.cameraReleasedForNativeCapture)
    }
}

private class FakeCameraPort(
    streaming: Boolean,
    private val startSucceeds: Boolean = true,
    private val stopSucceeds: Boolean = true,
    private val stopDelayMs: Long = 0L,
) : GlassesCameraPort {
    override var isStreaming: Boolean = streaming
        private set
    override val isSessionHeld: Boolean
        get() = held
    var startCount = 0
    var stopCount = 0
    private var held = streaming

    override fun startStreaming() {
        startCount++
        held = startSucceeds
        isStreaming = startSucceeds
    }

    override fun stopStreaming() {
        stopCount++
        if (stopSucceeds) {
            held = false
            isStreaming = false
        }
    }

    override suspend fun awaitStreaming(timeoutMs: Long): Boolean = isStreaming

    override suspend fun awaitStopped(timeoutMs: Long): Boolean {
        if (stopDelayMs > 0L) delay(stopDelayMs)
        return stopSucceeds && !isStreaming && !held
    }
}

private class FakeRecordingPort : VideoRecordingPort {
    var recording = false
    var lastStopReason: RecordingFinalizeReason? = null

    override val isRecording: Boolean
        get() = recording

    override suspend fun start(cameraAvailable: Boolean, liveSessionActive: Boolean): RecordingCommandResult {
        if (!liveSessionActive || !cameraAvailable) {
            return RecordingCommandResult(
                ok = false,
                status = VideoRecordingStatus.IDLE,
                message = if (!cameraAvailable) {
                    com.metagemini.live.gallery.GalleryMediaNames.cameraPausedMessage()
                } else {
                    "Start a Go Live session before recording video."
                },
            )
        }
        recording = true
        return RecordingCommandResult(
            ok = true,
            status = VideoRecordingStatus.RECORDING,
            message = "Video recording started.",
        )
    }

    override suspend fun stop(reason: RecordingFinalizeReason): RecordingCommandResult {
        lastStopReason = reason
        val wasRecording = recording
        recording = false
        return RecordingCommandResult(
            ok = wasRecording || reason != RecordingFinalizeReason.USER_STOP,
            status = VideoRecordingStatus.IDLE,
            message = if (wasRecording) "Recording finalized." else "No video recording to finalize.",
        )
    }
}
