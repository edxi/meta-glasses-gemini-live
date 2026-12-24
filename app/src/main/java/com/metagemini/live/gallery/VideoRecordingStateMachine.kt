package com.metagemini.live.gallery

enum class VideoRecordingStatus {
    IDLE,
    RECORDING,
    FINALIZING,
}

enum class RecordingFinalizeReason {
    USER_STOP,
    STOP_LIVE_SESSION,
    CAMERA_RELEASE,
    ERROR,
}

data class RecordingCommandResult(
    val ok: Boolean,
    val status: VideoRecordingStatus,
    val message: String,
    val durationMs: Long = 0L,
    val displayName: String? = null,
    val alreadyInState: Boolean = false,
)

/**
 * Pure JVM state machine for glasses MP4 recording. The Android muxer is owned by
 * [GalleryVideoRecorder]; this class only decides legal transitions.
 */
class VideoRecordingStateMachine(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    @Volatile
    var status: VideoRecordingStatus = VideoRecordingStatus.IDLE
        private set

    @Volatile
    var startedAtMs: Long = 0L
        private set

    @Volatile
    var displayName: String? = null
        private set

    val isRecording: Boolean
        get() = status == VideoRecordingStatus.RECORDING

    @Synchronized
    fun start(cameraAvailable: Boolean, liveSessionActive: Boolean): RecordingCommandResult {
        if (!liveSessionActive) {
            return RecordingCommandResult(
                ok = false,
                status = status,
                message = "Start a Go Live session before recording video.",
            )
        }
        if (!cameraAvailable) {
            return RecordingCommandResult(
                ok = false,
                status = status,
                message = GalleryMediaNames.cameraPausedMessage(),
            )
        }
        if (status == VideoRecordingStatus.RECORDING) {
            return RecordingCommandResult(
                ok = true,
                status = status,
                message = "Video recording is already in progress.",
                durationMs = elapsedMs(),
                displayName = displayName,
                alreadyInState = true,
            )
        }
        if (status == VideoRecordingStatus.FINALIZING) {
            return RecordingCommandResult(
                ok = false,
                status = status,
                message = "Video recording is still finalizing. Try again in a moment.",
            )
        }
        status = VideoRecordingStatus.RECORDING
        startedAtMs = clockMs()
        displayName = GalleryMediaNames.videoFileName(startedAtMs)
        return RecordingCommandResult(
            ok = true,
            status = status,
            message = "Video recording started.",
            displayName = displayName,
        )
    }

    @Synchronized
    fun beginStop(reason: RecordingFinalizeReason): RecordingCommandResult {
        if (status == VideoRecordingStatus.IDLE) {
            val message = if (reason == RecordingFinalizeReason.USER_STOP) {
                "No video recording is in progress."
            } else {
                "No video recording to finalize."
            }
            return RecordingCommandResult(
                ok = reason != RecordingFinalizeReason.USER_STOP,
                status = status,
                message = message,
                alreadyInState = true,
            )
        }
        if (status == VideoRecordingStatus.FINALIZING) {
            return RecordingCommandResult(
                ok = true,
                status = status,
                message = "Video recording is already finalizing.",
                durationMs = elapsedMs(),
                displayName = displayName,
                alreadyInState = true,
            )
        }
        status = VideoRecordingStatus.FINALIZING
        return RecordingCommandResult(
            ok = true,
            status = status,
            message = "Finalizing video recording.",
            durationMs = elapsedMs(),
            displayName = displayName,
        )
    }

    @Synchronized
    fun markIdle() {
        status = VideoRecordingStatus.IDLE
        startedAtMs = 0L
        displayName = null
    }

    @Synchronized
    fun elapsedMs(): Long {
        if (startedAtMs <= 0L) return 0L
        return (clockMs() - startedAtMs).coerceAtLeast(0L)
    }
}
