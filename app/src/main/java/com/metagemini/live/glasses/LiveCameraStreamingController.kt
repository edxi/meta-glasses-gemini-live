package com.metagemini.live.glasses

import com.metagemini.live.gallery.GalleryMediaNames
import com.metagemini.live.gallery.RecordingCommandResult
import com.metagemini.live.gallery.RecordingFinalizeReason
import com.metagemini.live.gallery.VideoRecordingStatus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface GlassesCameraPort {
    val isStreaming: Boolean
    val isSessionHeld: Boolean
    fun startStreaming()
    fun stopStreaming()
    suspend fun awaitStreaming(timeoutMs: Long): Boolean
    suspend fun awaitStopped(timeoutMs: Long): Boolean
}

interface VideoRecordingPort {
    val isRecording: Boolean
    suspend fun start(cameraAvailable: Boolean, liveSessionActive: Boolean): RecordingCommandResult
    suspend fun stop(reason: RecordingFinalizeReason): RecordingCommandResult
}

data class CameraStreamingResult(
    val ok: Boolean,
    val enabled: Boolean,
    val cameraHeld: Boolean,
    val message: String,
)

/**
 * Serializes Go Live camera pause/resume and recording guards so rapid toggles and
 * session teardown cannot leave the DAT camera or an MP4 recording half-open.
 */
class LiveCameraStreamingController(
    private val camera: GlassesCameraPort,
    private val recording: VideoRecordingPort,
    private val isLiveSessionActive: () -> Boolean,
    private val canStartCamera: () -> Boolean,
) {
    private val mutex = Mutex()

    @Volatile
    var generation: Int = 0
        private set

    @Volatile
    var cameraReleasedForNativeCapture: Boolean = false
        private set

    @Volatile
    var cameraTransitionInFlight: Boolean = false
        private set

    val cameraAvailable: Boolean
        get() = camera.isStreaming && !cameraReleasedForNativeCapture && !cameraTransitionInFlight

    suspend fun setVideoStreaming(enabled: Boolean): CameraStreamingResult = mutex.withLock {
        if (!isLiveSessionActive()) {
            return CameraStreamingResult(
                ok = false,
                enabled = camera.isStreaming,
                cameraHeld = camera.isSessionHeld,
                message = "Start a Go Live session before changing video streaming.",
            )
        }
        val gen = generation
        cameraTransitionInFlight = true
        try {
            return if (enabled) resumeLocked(gen) else pauseLocked(gen)
        } finally {
            cameraTransitionInFlight = false
        }
    }

    suspend fun startRecording(): RecordingCommandResult = mutex.withLock {
        if (!isLiveSessionActive()) {
            return recording.start(cameraAvailable = false, liveSessionActive = false)
        }
        if (cameraTransitionInFlight) {
            return RecordingCommandResult(
                ok = false,
                status = VideoRecordingStatus.IDLE,
                message = "Camera pause/resume is still in progress. Wait for the glasses camera to settle before recording.",
            )
        }
        if (!cameraAvailable) {
            return RecordingCommandResult(
                ok = false,
                status = VideoRecordingStatus.IDLE,
                message = GalleryMediaNames.cameraPausedMessage(),
            )
        }
        recording.start(
            cameraAvailable = true,
            liveSessionActive = true,
        )
    }

    suspend fun stopRecording(): RecordingCommandResult = mutex.withLock {
        recording.stop(RecordingFinalizeReason.USER_STOP)
    }

    suspend fun finalizeRecording(reason: RecordingFinalizeReason): RecordingCommandResult = mutex.withLock {
        recording.stop(reason)
    }

    suspend fun onStopLiveSession() = mutex.withLock {
        generation += 1
        cameraTransitionInFlight = true
        try {
            recording.stop(RecordingFinalizeReason.STOP_LIVE_SESSION)
            cameraReleasedForNativeCapture = false
            if (camera.isSessionHeld || camera.isStreaming) {
                camera.stopStreaming()
                camera.awaitStopped(STOP_TIMEOUT_MS)
            }
        } finally {
            cameraTransitionInFlight = false
        }
    }

    suspend fun onUnexpectedCameraLoss(): RecordingCommandResult = mutex.withLock {
        cameraReleasedForNativeCapture = true
        recording.stop(RecordingFinalizeReason.ERROR)
    }

    fun captureBlockedReason(): String? {
        if (!isLiveSessionActive()) {
            return "Start a Go Live session before capturing a photo."
        }
        if (!cameraAvailable) {
            return GalleryMediaNames.cameraPausedMessage()
        }
        return null
    }

    private suspend fun pauseLocked(gen: Int): CameraStreamingResult {
        recording.stop(RecordingFinalizeReason.CAMERA_RELEASE)
        if (gen != generation) {
            return abortedResult()
        }
        cameraReleasedForNativeCapture = true
        val stopped = if (camera.isSessionHeld || camera.isStreaming) {
            camera.stopStreaming()
            camera.awaitStopped(STOP_TIMEOUT_MS)
        } else {
            true
        }
        if (gen != generation) {
            return abortedResult()
        }
        if (!stopped) {
            return CameraStreamingResult(
                ok = false,
                enabled = false,
                cameraHeld = camera.isSessionHeld,
                message = "Camera release timed out; the glasses camera may still be held. Retry pause or end the live session.",
            )
        }
        return CameraStreamingResult(
            ok = true,
            enabled = false,
            cameraHeld = false,
            message = "Glasses camera released. Voice conversation stays active, and the native glasses shutter can take photos or videos. Call set_video_streaming(enabled=true) to resume the live camera.",
        )
    }

    private suspend fun resumeLocked(gen: Int): CameraStreamingResult {
        if (!canStartCamera()) {
            cameraReleasedForNativeCapture = true
            return CameraStreamingResult(
                ok = false,
                enabled = false,
                cameraHeld = false,
                message = "Register glasses or enable Mock Mode before resuming the camera.",
            )
        }
        if (camera.isStreaming && !cameraReleasedForNativeCapture) {
            return CameraStreamingResult(
                ok = true,
                enabled = true,
                cameraHeld = true,
                message = "Camera video stream already running.",
            )
        }
        cameraReleasedForNativeCapture = false
        if (camera.isSessionHeld && !camera.isStreaming) {
            camera.stopStreaming()
            val stopped = camera.awaitStopped(STOP_TIMEOUT_MS)
            if (!stopped) {
                cameraReleasedForNativeCapture = true
                return CameraStreamingResult(
                    ok = false,
                    enabled = false,
                    cameraHeld = camera.isSessionHeld,
                    message = "Camera release timed out before resume; the glasses camera may still be held.",
                )
            }
        }
        if (gen != generation || !isLiveSessionActive()) {
            return abortedResult()
        }
        camera.startStreaming()
        val started = camera.awaitStreaming(START_TIMEOUT_MS)
        if (gen != generation || !isLiveSessionActive()) {
            camera.stopStreaming()
            return abortedResult()
        }
        if (!started) {
            cameraReleasedForNativeCapture = true
            camera.stopStreaming()
            return CameraStreamingResult(
                ok = false,
                enabled = false,
                cameraHeld = camera.isSessionHeld,
                message = "Failed to re-acquire the glasses camera stream.",
            )
        }
        return CameraStreamingResult(
            ok = true,
            enabled = true,
            cameraHeld = true,
            message = "Camera video stream resumed and glasses camera re-acquired.",
        )
    }

    private fun abortedResult(): CameraStreamingResult {
        return CameraStreamingResult(
            ok = false,
            enabled = camera.isStreaming,
            cameraHeld = camera.isSessionHeld,
            message = "Camera streaming change was cancelled because the live session stopped.",
        )
    }

    companion object {
        const val START_TIMEOUT_MS = 8_000L
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
