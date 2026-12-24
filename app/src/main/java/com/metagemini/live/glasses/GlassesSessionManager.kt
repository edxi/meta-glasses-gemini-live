package com.metagemini.live.glasses

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.meta.wearable.dat.camera.Camera
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamState
import com.meta.wearable.dat.camera.types.VideoFrame
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.session.DeviceSession
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.DeviceIdentifier
import com.meta.wearable.dat.core.types.LinkState
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionError
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationState
import com.metagemini.live.voice.VoiceInvocationCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import com.metagemini.live.gallery.DetectedImageFormat
import com.metagemini.live.gallery.GalleryMediaNames

enum class GlassesSessionMode {
    GEMINI_LIVE,
    MEETING_PREVIEW,
}

data class CompressedHevcFrame(
    val data: ByteArray,
    val width: Int,
    val height: Int,
    val presentationTimeUs: Long,
    val isCodecConfig: Boolean,
)

data class GlassesStreamSnapshot(
    val registrationState: RegistrationState = RegistrationState.UNAVAILABLE,
    val connectedDeviceCount: Int = 0,
    val cameraPermissionState: CameraPermissionState = CameraPermissionState.UNKNOWN,
    val sessionState: DeviceSessionState = DeviceSessionState.IDLE,
    val streamState: StreamState = StreamState.STOPPED,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val measuredFps: Float = 0f,
    val lastSentFrameKb: Int = 0,
    val lastError: String? = null,
) {
    val isStreaming: Boolean
        get() = streamState == StreamState.STREAMING || streamState == StreamState.STARTED

    val cameraPermissionGranted: Boolean
        get() = cameraPermissionState.isGranted
}

/**
 * Manages the Meta Wearables DAT SDK lifecycle for non-display Meta glasses
 * (Ray-Ban Meta Gen 1 / Gen 2, etc.):
 * - App registration & camera permission checks via Meta AI app
 * - DeviceSession creation, startup, and error monitoring
 * - Camera attachment after DeviceSessionState.STARTED using HIGH (720x1280) resolution
 *   and 15 FPS default to maximize Bluetooth bitrate per frame for crisp text & detail
 * - Single-pass YUV -> high-quality JPEG encoding (zero double-JPEG loss) for Gemini Live
 */
class GlassesSessionManager(
    context: Context,
    private val onGeminiFrameJpeg: (ByteArray) -> Unit,
    private val onCompressedHevcFrame: (CompressedHevcFrame) -> Unit = {},
    private val onMeetingYuvFrame: (ByteArray, Int, Int, Long) -> Unit = { _, _, _, _ -> },
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _snapshot = MutableStateFlow(GlassesStreamSnapshot())
    val snapshot: StateFlow<GlassesStreamSnapshot> = _snapshot.asStateFlow()

    private val _previewBitmap = MutableStateFlow<Bitmap?>(null)
    val previewBitmap: StateFlow<Bitmap?> = _previewBitmap.asStateFlow()

    @Volatile
    private var session: DeviceSession? = null

    @Volatile
    private var stoppingSession: DeviceSession? = null

    @Volatile
    private var camera: Camera? = null

    private var sessionJobs: MutableList<Job> = mutableListOf()
    private var streamJobs: MutableList<Job> = mutableListOf()

    private val isDecodingFrame = AtomicBoolean(false)
    private val lastGeminiSendMs = AtomicLong(0L)
    private var fpsWindowStartMs = 0L
    private var fpsFrameCount = 0

    // Default HIGH (720x1280) @ 15 FPS: higher Bluetooth bitrate per frame than 24/30 FPS
    @Volatile
    var videoQuality: VideoQuality = VideoQuality.HIGH

    @Volatile
    var streamFrameRate: Int = 15

    @Volatile
    var geminiFrameIntervalMs: Long = 1000L

    @Volatile
    var geminiMaxDimension: Int = 1280

    @Volatile
    var geminiJpegQuality: Int = 92

    @Volatile
    var sendVideoToGeminiEnabled: Boolean = true

    @Volatile
    var sessionMode: GlassesSessionMode = GlassesSessionMode.GEMINI_LIVE

    @Volatile
    var compressVideo: Boolean = false

    @Volatile
    var liveRecordingEnabled: Boolean = false

    @Volatile
    var onLiveRecordingFrame: ((LiveRecordingFrame) -> Unit)? = null

    @Volatile
    var onUnexpectedCameraLoss: (() -> Unit)? = null

    @Volatile
    private var intentionalStop: Boolean = false

    private val cameraLossGuard = UnexpectedCameraLossGuard()
    private val liveFrameCache = LiveFrameCache()
    private val goLiveHevcDecoder = GoLiveHevcDecoder()
    private val permissionController = CameraPermissionRefreshController()
    private val streamRecovery = DatStreamRecoveryController()
    private val permissionMutex = Mutex()
    private val stopLock = Any()
    private var wearablesJobs: MutableList<Job> = mutableListOf()
    private val metadataJobs = mutableMapOf<DeviceIdentifier, Job>()
    private var lastDeviceCount = 0
    private var lastAnyLinkConnected = false
    private var recoveryJob: Job? = null

    @Volatile
    private var recoveringStream: Boolean = false

    val isCameraHeld: Boolean
        get() = session != null || camera != null

    init {
        observeWearables()
    }

    private fun observeWearables() {
        wearablesJobs.forEach { it.cancel() }
        wearablesJobs.clear()
        metadataJobs.values.forEach { it.cancel() }
        metadataJobs.clear()
        lastAnyLinkConnected = false

        wearablesJobs += scope.launch {
            Wearables.registrationState.collect { regState ->
                _snapshot.value = _snapshot.value.copy(registrationState = regState)
                if (regState == RegistrationState.REGISTERED) {
                    refreshCameraPermission(reason = "registered")
                }
            }
        }
        wearablesJobs += scope.launch {
            Wearables.devices.collect { devices ->
                val previousCount = lastDeviceCount
                val newCount = devices.size
                lastDeviceCount = newCount
                _snapshot.value = _snapshot.value.copy(connectedDeviceCount = newCount)
                val registered = _snapshot.value.registrationState == RegistrationState.REGISTERED
                if (permissionController.shouldRefreshWhenDevicesAppear(previousCount, newCount, registered)) {
                    Log.i(TAG, "Wearables.devices became non-empty ($newCount); refreshing camera permission")
                    refreshCameraPermission(reason = "devices-connected")
                }
                syncDeviceLinkCollectors(devices)
            }
        }
        wearablesJobs += scope.launch {
            Wearables.registrationErrorStream.collect { error ->
                Log.e(TAG, "Meta AI registration error: ${error.description}")
                _snapshot.value = _snapshot.value.copy(
                    lastError = "Registration error: ${error.description}",
                )
            }
        }
    }

    private fun syncDeviceLinkCollectors(devices: Set<DeviceIdentifier>) {
        val stale = metadataJobs.keys - devices
        stale.forEach { id ->
            metadataJobs.remove(id)?.cancel()
        }
        devices.forEach { id ->
            if (metadataJobs.containsKey(id)) return@forEach
            val metadata = Wearables.devicesMetadata[id] ?: return@forEach
            metadataJobs[id] = scope.launch {
                metadata.collect {
                    val anyConnected = Wearables.devicesMetadata.values.any { flow ->
                        flow.value.linkState == LinkState.CONNECTED
                    }
                    val registered = _snapshot.value.registrationState == RegistrationState.REGISTERED
                    if (permissionController.shouldRefreshWhenLinkBecomesReady(
                            previouslyConnected = lastAnyLinkConnected,
                            nowConnected = anyConnected,
                            registered = registered,
                        )
                    ) {
                        Log.i(TAG, "Glasses link became CONNECTED; refreshing camera permission")
                        refreshCameraPermission(reason = "device-link-ready")
                    }
                    lastAnyLinkConnected = anyConnected
                }
            }
        }
        if (devices.isEmpty()) {
            lastAnyLinkConnected = false
        }
    }

    fun startRegistration(activity: Activity) {
        _snapshot.value = _snapshot.value.copy(lastError = null)
        Wearables.startRegistration(activity)
    }

    fun startUnregistration(activity: Activity) {
        stopStreaming()
        Wearables.startUnregistration(activity)
    }

    fun refreshCameraPermissionStatus() {
        refreshCameraPermission(reason = "legacy-refresh")
    }

    fun refreshCameraPermission(reason: String, preGoLive: Boolean = false) {
        scope.launch {
            refreshCameraPermissionInternal(reason = reason, preGoLive = preGoLive)
        }
    }

    suspend fun ensureCameraPermissionChecked(reason: String) {
        if (!permissionController.shouldRefreshBeforeGoLive()) {
            Log.i(TAG, "Camera permission already GRANTED before $reason")
            return
        }
        Log.i(TAG, "Camera permission is ${permissionController.state} before $reason; re-checking")
        refreshCameraPermissionInternal(reason = reason, preGoLive = true)
    }

    private suspend fun refreshCameraPermissionInternal(reason: String, preGoLive: Boolean) {
        permissionMutex.withLock {
            if (!permissionController.beginRefresh()) {
                Log.i(TAG, "Camera permission refresh already in flight; queued ($reason)")
                return
            }
            try {
                do {
                    runPermissionAttempts(reason = reason, preGoLive = preGoLive)
                } while (permissionController.finishRefresh() && permissionController.beginRefresh())
            } catch (t: Throwable) {
                permissionController.finishRefresh()
                Log.w(TAG, "Camera permission refresh crashed ($reason): ${t.message}")
            }
        }
    }

    private suspend fun runPermissionAttempts(reason: String, preGoLive: Boolean) {
        var attemptIndex = 0
        while (true) {
            Log.i(
                TAG,
                "Checking glasses camera permission reason=$reason attempt=${attemptIndex + 1} state=${permissionController.state}",
            )
            var retryDelayMs: Long? = null
            Wearables.checkPermissionStatus(Permission.CAMERA)
                .onSuccess { status ->
                    val next = if (status == PermissionStatus.Granted) {
                        permissionController.applyGranted()
                    } else {
                        permissionController.applyDenied()
                    }
                    publishPermissionState(next)
                    Log.i(TAG, "Camera permission check succeeded: $status -> $next")
                }
                .onFailure { error, _ ->
                    val transient = DatErrorClassifier.isTransientPermissionFailure(
                        errorName = error.name,
                        description = error.description,
                    )
                    val next = if (transient) {
                        permissionController.applyTransientFailure()
                    } else {
                        permissionController.applyNonTransientFailure()
                    }
                    publishPermissionState(next)
                    val devicesPresent = _snapshot.value.connectedDeviceCount > 0
                    val shouldRetry = permissionController.shouldRetry(
                        transientFailure = transient,
                        devicesPresent = devicesPresent,
                        preGoLive = preGoLive,
                        attemptIndex = attemptIndex,
                    )
                    Log.w(
                        TAG,
                        "checkPermissionStatus failed: ${error.name} ${error.description} transient=$transient state=$next retry=$shouldRetry",
                    )
                    if (shouldRetry) {
                        retryDelayMs = permissionController.retryDelayMs(attemptIndex)
                    }
                }
            val delayMs = retryDelayMs ?: break
            Log.i(TAG, "Retrying camera permission check in ${delayMs}ms")
            delay(delayMs)
            attemptIndex += 1
        }
    }

    private fun publishPermissionState(state: CameraPermissionState) {
        _snapshot.value = _snapshot.value.copy(cameraPermissionState = state)
    }

    fun onPermissionResult(granted: Boolean, errorMessage: String? = null) {
        val next = permissionController.applyRequestResult(granted)
        _snapshot.value = _snapshot.value.copy(
            cameraPermissionState = next,
            lastError = errorMessage,
        )
        Log.i(TAG, "DAT camera permission request result granted=$granted -> $next")
    }

    fun onPermissionRequestFailed(error: PermissionError) {
        val transient = DatErrorClassifier.isTransientPermissionFailure(error.name, error.description)
        val next = if (transient) {
            permissionController.applyTransientFailure()
        } else {
            permissionController.applyNonTransientFailure()
        }
        _snapshot.value = _snapshot.value.copy(
            cameraPermissionState = next,
            lastError = "DAT camera permission error: ${error.description}",
        )
        Log.w(TAG, "DAT camera permission request failed: ${error.name} ${error.description} -> $next")
        if (transient) {
            refreshCameraPermission(reason = "permission-request-transient")
        }
    }

    fun startStreaming() {
        streamRecovery.resetForNewStart()
        startStreamingInternal()
    }

    private fun startStreamingInternal() {
        if (session != null) {
            Log.d(TAG, "Session already active; ignoring duplicate startStreaming")
            return
        }

        intentionalStop = false
        cameraLossGuard.resetForNewStart()
        _snapshot.value = _snapshot.value.copy(
            lastError = null,
            sessionState = DeviceSessionState.STARTING,
        )

        Wearables.createSession(AutoDeviceSelector()).fold(
            onSuccess = { createdSession ->
                session = createdSession
                observeSession(createdSession)
                // Fire-and-forget: subscribe to state & errors BEFORE calling start()
                createdSession.start()
            },
            onFailure = { error, _ ->
                Log.e(TAG, "createSession failed: ${error.description}")
                if (!handleStuckGlassesServiceFailure(error.name, error.description, "createSession")) {
                    _snapshot.value = _snapshot.value.copy(
                        sessionState = DeviceSessionState.STOPPED,
                        lastError = "Glasses session failed: ${error.description}",
                    )
                }
            },
        )
    }

    private fun handleStuckGlassesServiceFailure(
        errorName: String?,
        description: String?,
        source: String,
    ): Boolean {
        if (intentionalStop && !recoveringStream) return false
        if (!DatErrorClassifier.isStuckGlassesDatService(errorName, description)) {
            return false
        }
        val action = streamRecovery.onStartFailure(errorName, description)
        Log.w(TAG, "Stuck glasses DAT service from $source: $errorName $description -> $action")
        when (action) {
            DatStreamRecoveryAction.PassThrough -> return false
            is DatStreamRecoveryAction.Retry -> {
                recoveringStream = true
                stopStreamingInternal(preserveRecovery = true)
                recoveryJob?.cancel()
                recoveryJob = scope.launch {
                    Log.i(TAG, "Retrying glasses stream after ${action.delayMs}ms (retry ${action.attempt})")
                    delay(action.delayMs)
                    recoveringStream = false
                    startStreamingInternal()
                }
            }
            DatStreamRecoveryAction.RecoverSdk -> {
                recoveringStream = true
                stopStreamingInternal(preserveRecovery = true)
                recoveryJob?.cancel()
                recoveryJob = scope.launch {
                    val recovered = recoverWearablesSdk()
                    Log.i(TAG, "Phone-side Wearables SDK recovery finished success=$recovered")
                    delay(500L)
                    recoveringStream = false
                    startStreamingInternal()
                }
            }
            DatStreamRecoveryAction.Stuck -> {
                recoveringStream = false
                val message = DatErrorClassifier.stuckGlassesServiceMessage()
                Log.e(TAG, message)
                _snapshot.value = _snapshot.value.copy(
                    sessionState = DeviceSessionState.STOPPED,
                    lastError = message,
                )
            }
        }
        return true
    }

    private fun recoverWearablesSdk(): Boolean {
        Log.w(TAG, "Attempting Wearables.reset() + Wearables.initialize() after DWA_UNAVAILABLE/SERVICE_NOT_FOUND")
        return runCatching {
            Wearables.reset()
            var initialized = false
            Wearables.initialize(appContext)
                .onSuccess {
                    initialized = true
                    Log.i(TAG, "Wearables.initialize succeeded after reset")
                }
                .onFailure { error, _ ->
                    Log.e(TAG, "Wearables.initialize failed after reset: ${error.description}")
                }
            if (initialized) {
                observeWearables()
                VoiceInvocationCoordinator.close()
                VoiceInvocationCoordinator.ensureStreamStarted()
            }
            initialized
        }.onFailure { err ->
            Log.e(TAG, "Wearables SDK recovery failed: ${err.message}")
        }.getOrDefault(false)
    }

    private fun observeSession(activeSession: DeviceSession) {
        sessionJobs.forEach { it.cancel() }
        sessionJobs.clear()

        sessionJobs += scope.launch {
            activeSession.errors.collect { error ->
                Log.e(TAG, "DeviceSession error: ${error.name} ${error.description}")
                if (!handleStuckGlassesServiceFailure(error.name, error.description, "DeviceSession")) {
                    _snapshot.value = _snapshot.value.copy(
                        lastError = "Glasses error: ${error.description}",
                    )
                }
            }
        }

        sessionJobs += scope.launch {
            activeSession.state.collect { state ->
                Log.i(TAG, "DeviceSession state -> $state")
                _snapshot.value = _snapshot.value.copy(sessionState = state)
                when (state) {
                    DeviceSessionState.STARTED -> {
                        cameraLossGuard.onSessionStarted()
                        attachCameraIfNeeded(activeSession)
                    }
                    DeviceSessionState.STOPPED -> {
                        val unexpected = session === activeSession &&
                            cameraLossGuard.shouldReportUnexpectedSessionStop(intentionalStop)
                        clearSessionReferences(activeSession)
                        if (unexpected && sessionMode == GlassesSessionMode.GEMINI_LIVE) {
                            Log.w(TAG, "Unexpected DeviceSession STOPPED after stream was active")
                            onUnexpectedCameraLoss?.invoke()
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun attachCameraIfNeeded(activeSession: DeviceSession) {
        // Resumed sessions keep attached capabilities; never call addCamera twice
        if (camera != null) return

        val config = StreamConfiguration(
            videoQuality = videoQuality,
            frameRate = streamFrameRate,
            compressVideo = compressVideo,
        )
        activeSession.addCamera(config).fold(
            onSuccess = { addedCamera ->
                camera = addedCamera
                observeCameraStream(addedCamera)
                addedCamera.stream.start().onFailure { error, _ ->
                    Log.e(TAG, "stream.start() failed: ${error.description}")
                    if (!handleStuckGlassesServiceFailure(error.toString(), error.description, "stream.start")) {
                        _snapshot.value = _snapshot.value.copy(
                            lastError = "Camera stream failed: ${error.description}",
                        )
                    }
                }
            },
            onFailure = { error, _ ->
                Log.e(TAG, "addCamera failed: ${error.description}")
                if (!handleStuckGlassesServiceFailure(error.toString(), error.description, "addCamera")) {
                    _snapshot.value = _snapshot.value.copy(
                        lastError = "Attach camera failed: ${error.description}",
                    )
                }
            },
        )
    }

    private fun observeCameraStream(activeCamera: Camera) {
        streamJobs.forEach { it.cancel() }
        streamJobs.clear()

        streamJobs += scope.launch {
            activeCamera.stream.state.collect { state ->
                Log.i(TAG, "Camera stream state -> $state")
                _snapshot.value = _snapshot.value.copy(streamState = state)
                when (state) {
                    StreamState.STARTING -> cameraLossGuard.onStreamStarting()
                    StreamState.STREAMING, StreamState.STARTED -> {
                        cameraLossGuard.onStreamStreaming()
                        streamRecovery.resetForNewStart()
                    }
                    StreamState.STOPPED -> {
                        if (sessionMode == GlassesSessionMode.GEMINI_LIVE &&
                            cameraLossGuard.shouldReportUnexpectedStreamStop(intentionalStop)
                        ) {
                            Log.w(TAG, "Unexpected camera stream STOPPED after STREAMING")
                            onUnexpectedCameraLoss?.invoke()
                        } else {
                            Log.i(TAG, "Ignoring stream STOPPED before STREAMING or during intentional stop")
                        }
                    }
                    else -> Unit
                }
            }
        }

        streamJobs += scope.launch {
            activeCamera.stream.errorStream.collect { error ->
                Log.e(TAG, "Camera stream error: ${error.description}")
                if (!handleStuckGlassesServiceFailure(error.toString(), error.description, "stream.error")) {
                    _snapshot.value = _snapshot.value.copy(
                        lastError = "Stream error: ${error.description}",
                    )
                }
            }
        }

        streamJobs += scope.launch {
            activeCamera.stream.videoStream.collect { frame ->
                processVideoFrame(frame)
            }
        }
    }

    fun restartStreaming() {
        stopStreaming()
        startStreaming()
    }

    suspend fun restartStreamingAwaitingStop(timeoutMs: Long = 2500L) {
        val stopping = session ?: stoppingSession
        stopStreaming()
        if (stopping != null) {
            withTimeoutOrNull(timeoutMs) {
                stopping.state.first { it == DeviceSessionState.STOPPED }
            }
        }
        stoppingSession = null
        startStreaming()
    }

    private fun processVideoFrame(frame: VideoFrame) {
        if (sessionMode == GlassesSessionMode.MEETING_PREVIEW) {
            processMeetingPreviewFrame(frame)
            return
        }
        offerLiveRecordingFrame(frame)
        if (frame.isCompressed) {
            processGoLiveCompressedFrame(frame)
            return
        }
        if (!isDecodingFrame.compareAndSet(false, true)) return
        try {
            val now = System.currentTimeMillis()
            val shouldSendToGemini = if (sendVideoToGeminiEnabled) {
                val lastSent = lastGeminiSendMs.get()
                now - lastSent >= geminiFrameIntervalMs && lastGeminiSendMs.compareAndSet(lastSent, now)
            } else {
                false
            }

            // Single-pass direct YUV -> JPEG encoding (no double-JPEG compression!)
            val processed = VideoFrameConverter.processI420Frame(
                buffer = frame.buffer,
                width = frame.width,
                height = frame.height,
                encodeForGemini = shouldSendToGemini,
                maxDimension = geminiMaxDimension,
                geminiJpegQuality = geminiJpegQuality,
            ) ?: return

            _previewBitmap.value = processed.previewBitmap
            liveFrameCache.offer(processed.previewJpeg, now)

            val jpegForGemini = processed.geminiJpeg
            if (jpegForGemini != null && jpegForGemini.isNotEmpty()) {
                onGeminiFrameJpeg(jpegForGemini)
                val sizeKb = ((jpegForGemini.size + 512) / 1024).coerceAtLeast(1)
                if (_snapshot.value.lastSentFrameKb != sizeKb) {
                    _snapshot.value = _snapshot.value.copy(lastSentFrameKb = sizeKb)
                }
            }

            updateFps(now, frame.width, frame.height)
        } catch (t: Throwable) {
            Log.w(TAG, "Frame decode error: ${t.message}")
        } finally {
            isDecodingFrame.set(false)
        }
    }

    private fun processMeetingPreviewFrame(frame: VideoFrame) {
        try {
            val now = System.currentTimeMillis()
            if (frame.isCompressed) {
                val bytes = VideoFrameConverter.copyBufferBytes(frame.buffer)
                if (bytes.isNotEmpty()) {
                    onCompressedHevcFrame(
                        CompressedHevcFrame(
                            data = bytes,
                            width = frame.width,
                            height = frame.height,
                            presentationTimeUs = frame.presentationTimeUs,
                            isCodecConfig = frame.isCodecConfig,
                        ),
                    )
                }
            } else {
                val i420 = VideoFrameConverter.copyBufferBytes(frame.buffer)
                onMeetingYuvFrame(i420, frame.width, frame.height, frame.presentationTimeUs)
                if (isDecodingFrame.compareAndSet(false, true)) {
                    try {
                        val preview = VideoFrameConverter.i420ToArgbBitmap(i420, frame.width, frame.height)
                        if (preview != null) {
                            _previewBitmap.value = preview
                        }
                    } finally {
                        isDecodingFrame.set(false)
                    }
                }
            }
            updateFps(now, frame.width, frame.height)
        } catch (t: Throwable) {
            Log.w(TAG, "Meeting preview frame error: ${t.message}")
        }
    }

    private fun updateFps(now: Long, width: Int, height: Int) {
        if (fpsWindowStartMs == 0L) {
            fpsWindowStartMs = now
        }
        fpsFrameCount++
        val elapsed = now - fpsWindowStartMs
        if (elapsed >= 1000L) {
            val fps = fpsFrameCount * 1000f / elapsed.toFloat()
            fpsWindowStartMs = now
            fpsFrameCount = 0
            _snapshot.value = _snapshot.value.copy(
                frameWidth = width,
                frameHeight = height,
                measuredFps = fps,
            )
        } else if (_snapshot.value.frameWidth != width || _snapshot.value.frameHeight != height) {
            _snapshot.value = _snapshot.value.copy(
                frameWidth = width,
                frameHeight = height,
            )
        }
    }

    /**
     * Captures a full-resolution still photo from the active glasses stream (supporting both
     * Bitmap and HEIC outputs) and forwards it to Gemini Live at 95% JPEG quality (up to 1920px).
     * Original HEIC bytes or a full-resolution JPEG are also returned so the caller can save
     * them to the phone Gallery without blocking Gemini Live.
     */
    fun captureHighResSnapshot(onResult: (Result<CapturedGlassesPhoto>) -> Unit) {
        val activeCamera = camera
        if (activeCamera == null) {
            Log.w(TAG, "captureHighResSnapshot failed: glasses camera stream is not active")
            onResult(Result.failure(IllegalStateException("Glasses camera stream is not active.")))
            return
        }
        Log.i(TAG, "captureHighResSnapshot started")
        scope.launch {
            activeCamera.stream.capturePhoto()
                .onSuccess { photoData ->
                    val captured = when (photoData) {
                        is PhotoData.Bitmap -> {
                            try {
                                Log.i(
                                    TAG,
                                    "captureHighResSnapshot DAT Bitmap ${photoData.bitmap.width}x${photoData.bitmap.height}",
                                )
                                val galleryJpeg = VideoFrameConverter.bitmapToHighQualityJpeg(
                                    bitmap = photoData.bitmap,
                                    maxDimension = maxOf(photoData.bitmap.width, photoData.bitmap.height),
                                    jpegQuality = 95,
                                )
                                val geminiJpeg = VideoFrameConverter.bitmapToHighQualityJpeg(
                                    bitmap = photoData.bitmap,
                                    maxDimension = 1920,
                                    jpegQuality = 95,
                                )
                                CapturedGlassesPhoto(
                                    geminiJpeg = geminiJpeg,
                                    galleryBytes = galleryJpeg,
                                    galleryMimeType = DetectedImageFormat.JPEG.mimeType,
                                    jpegFallbackBytes = galleryJpeg,
                                )
                            } finally {
                                if (!photoData.bitmap.isRecycled) {
                                    photoData.bitmap.recycle()
                                }
                            }
                        }

                        is PhotoData.HEIC -> {
                            val rawHeic = VideoFrameConverter.copyBufferBytes(photoData.data)
                            Log.i(TAG, "captureHighResSnapshot DAT HEIC bytes=${rawHeic.size}")
                            val geminiJpeg = VideoFrameConverter.imageBytesToHighQualityJpeg(
                                encodedBytes = rawHeic,
                                maxDimension = 1920,
                                jpegQuality = 95,
                            )
                            val galleryJpeg = VideoFrameConverter.imageBytesToHighQualityJpeg(
                                encodedBytes = rawHeic,
                                maxDimension = maxOf(1920, 4096),
                                jpegQuality = 95,
                            ) ?: geminiJpeg
                            if (geminiJpeg == null || geminiJpeg.isEmpty()) {
                                null
                            } else {
                                val detected = GalleryMediaNames.detectImageFormat(rawHeic)
                                CapturedGlassesPhoto(
                                    geminiJpeg = geminiJpeg,
                                    galleryBytes = if (rawHeic.isNotEmpty()) rawHeic else geminiJpeg,
                                    galleryMimeType = if (detected == DetectedImageFormat.UNKNOWN) {
                                        DetectedImageFormat.JPEG.mimeType
                                    } else {
                                        detected.mimeType
                                    },
                                    jpegFallbackBytes = galleryJpeg ?: geminiJpeg,
                                )
                            }
                        }
                    }

                    completeCapture(
                        highResPhoto = captured,
                        captureError = if (captured == null || captured.geminiJpeg.isEmpty()) {
                            "Captured photo could not be decoded to JPEG"
                        } else {
                            null
                        },
                        onResult = onResult,
                    )
                }
                .onFailure { error, _ ->
                    completeCapture(
                        highResPhoto = null,
                        captureError = "Photo capture failed: ${error.description}",
                        onResult = onResult,
                    )
                }
        }
    }

    private fun completeCapture(
        highResPhoto: CapturedGlassesPhoto?,
        captureError: String?,
        onResult: (Result<CapturedGlassesPhoto>) -> Unit,
    ) {
        val decision = PhotoCaptureFallback.resolve(
            highResPhoto = highResPhoto,
            captureError = captureError,
            streamActive = camera != null && _snapshot.value.isStreaming,
            liveFrame = liveFrameCache.recent(System.currentTimeMillis()),
        )
        when (decision) {
            is PhotoCaptureDecision.HighRes -> {
                val captured = decision.photo
                onGeminiFrameJpeg(captured.geminiJpeg)
                val sizeKb = ((captured.geminiJpeg.size + 512) / 1024).coerceAtLeast(1)
                _snapshot.value = _snapshot.value.copy(lastSentFrameKb = sizeKb)
                Log.i(
                    TAG,
                    "captureHighResSnapshot succeeded mime=${captured.galleryMimeType} geminiJpeg=${captured.geminiJpeg.size}B gallery=${captured.galleryBytes.size}B",
                )
                onResult(Result.success(captured))
            }
            is PhotoCaptureDecision.LiveFrameFallback -> {
                val captured = decision.photo
                onGeminiFrameJpeg(captured.geminiJpeg)
                val sizeKb = ((captured.geminiJpeg.size + 512) / 1024).coerceAtLeast(1)
                _snapshot.value = _snapshot.value.copy(lastSentFrameKb = sizeKb)
                Log.w(
                    TAG,
                    "captureHighResSnapshot falling back to live frame after: ${decision.reason}; jpeg=${captured.geminiJpeg.size}B",
                )
                onResult(Result.success(captured))
            }
            is PhotoCaptureDecision.Failed -> {
                Log.e(TAG, "captureHighResSnapshot failed: ${decision.message}")
                _snapshot.value = _snapshot.value.copy(lastError = decision.message)
                onResult(Result.failure(IllegalStateException(decision.message)))
            }
        }
    }

    suspend fun awaitStreaming(timeoutMs: Long): Boolean {
        if (_snapshot.value.isStreaming) return true
        return withTimeoutOrNull(timeoutMs) {
            snapshot.first { it.isStreaming || !it.lastError.isNullOrBlank() }
            _snapshot.value.isStreaming
        } ?: _snapshot.value.isStreaming
    }

    suspend fun awaitStopped(timeoutMs: Long): Boolean {
        val stopping = stoppingSession ?: session
        if (stopping == null) {
            return true
        }
        val reachedStopped = withTimeoutOrNull(timeoutMs) {
            stopping.state.first { it == DeviceSessionState.STOPPED }
            true
        } ?: false
        if (reachedStopped) {
            stoppingSession = null
        }
        return reachedStopped
    }

    private fun processGoLiveCompressedFrame(frame: VideoFrame) {
        if (!isDecodingFrame.compareAndSet(false, true)) return
        try {
            val now = System.currentTimeMillis()
            val annexB = VideoFrameConverter.copyBufferBytes(frame.buffer)
            val bitmap = goLiveHevcDecoder.decodeToBitmap(
                accessUnit = annexB,
                frameWidth = frame.width,
                frameHeight = frame.height,
                presentationTimeUs = frame.presentationTimeUs,
                isCodecConfig = frame.isCodecConfig,
            ) ?: return
            try {
                val shouldSendToGemini = if (sendVideoToGeminiEnabled) {
                    val lastSent = lastGeminiSendMs.get()
                    now - lastSent >= geminiFrameIntervalMs && lastGeminiSendMs.compareAndSet(lastSent, now)
                } else {
                    false
                }
                _previewBitmap.value = bitmap
                val liveJpeg = VideoFrameConverter.bitmapToHighQualityJpeg(
                    bitmap = bitmap,
                    maxDimension = geminiMaxDimension,
                    jpegQuality = geminiJpegQuality,
                )
                if (liveJpeg.isNotEmpty()) {
                    liveFrameCache.offer(liveJpeg, now)
                }
                if (shouldSendToGemini) {
                    val jpeg = liveJpeg
                    if (jpeg.isNotEmpty()) {
                        onGeminiFrameJpeg(jpeg)
                        val sizeKb = ((jpeg.size + 512) / 1024).coerceAtLeast(1)
                        if (_snapshot.value.lastSentFrameKb != sizeKb) {
                            _snapshot.value = _snapshot.value.copy(lastSentFrameKb = sizeKb)
                        }
                    }
                }
                updateFps(now, frame.width, frame.height)
            } catch (t: Throwable) {
                if (!bitmap.isRecycled) bitmap.recycle()
                throw t
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Go Live compressed frame error: ${t.message}")
        } finally {
            isDecodingFrame.set(false)
        }
    }

    private fun offerLiveRecordingFrame(frame: VideoFrame) {
        if (!liveRecordingEnabled) return
        val callback = onLiveRecordingFrame ?: return
        try {
            val pts = frame.presentationTimeUs
            if (frame.isCompressed) {
                val bytes = VideoFrameConverter.copyBufferBytes(frame.buffer)
                if (bytes.isNotEmpty()) {
                    callback(
                        LiveRecordingFrame.Hevc(
                            data = bytes,
                            width = frame.width,
                            height = frame.height,
                            presentationTimeUs = pts,
                            isCodecConfig = frame.isCodecConfig,
                        ),
                    )
                }
            } else {
                val i420 = VideoFrameConverter.copyBufferBytes(frame.buffer)
                if (i420.isNotEmpty()) {
                    callback(
                        LiveRecordingFrame.Yuv(
                            i420 = i420,
                            width = frame.width,
                            height = frame.height,
                            presentationTimeUs = pts,
                        ),
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Live recording frame copy failed: ${t.message}")
        }
    }

    fun stopStreaming() {
        stopStreamingInternal(preserveRecovery = false)
    }

    private fun stopStreamingInternal(preserveRecovery: Boolean) {
        synchronized(stopLock) {
            if (!preserveRecovery) {
                recoveryJob?.cancel()
                recoveryJob = null
                recoveringStream = false
            }
            intentionalStop = true
            val activeCamera = camera
            val activeSession = session
            if (activeCamera == null && activeSession == null && stoppingSession == null) {
                Log.i(TAG, "stopStreaming ignored; DAT session already idle")
                _snapshot.value = _snapshot.value.copy(
                    sessionState = DeviceSessionState.STOPPED,
                    streamState = StreamState.STOPPED,
                    measuredFps = 0f,
                    lastSentFrameKb = 0,
                )
                return
            }
            camera = null
            session = null

            streamJobs.forEach { it.cancel() }
            streamJobs.clear()
            sessionJobs.forEach { it.cancel() }
            sessionJobs.clear()

            if (activeSession != null) {
                stoppingSession = activeSession
            }
            runCatching { activeCamera?.stop() }
                .onFailure { err -> Log.w(TAG, "camera.stop failed during teardown: ${err.message}") }
            runCatching { activeSession?.stop() }
                .onFailure { err -> Log.w(TAG, "session.stop failed during teardown: ${err.message}") }

            fpsWindowStartMs = 0L
            fpsFrameCount = 0
            goLiveHevcDecoder.reset()
            liveFrameCache.clear()
            _previewBitmap.value = null
            _snapshot.value = _snapshot.value.copy(
                sessionState = DeviceSessionState.STOPPED,
                streamState = StreamState.STOPPED,
                measuredFps = 0f,
                lastSentFrameKb = 0,
            )
            Log.i(TAG, "stopStreaming completed camera=${activeCamera != null} session=${activeSession != null}")
        }
    }

    private fun clearSessionReferences(stoppedSession: DeviceSession) {
        if (session !== stoppedSession) return
        camera = null
        session = null
        streamJobs.forEach { it.cancel() }
        streamJobs.clear()
        _snapshot.value = _snapshot.value.copy(
            streamState = StreamState.STOPPED,
            measuredFps = 0f,
            lastSentFrameKb = 0,
        )
    }

    fun clearError() {
        _snapshot.value = _snapshot.value.copy(lastError = null)
    }

    fun release() {
        stopStreaming()
        wearablesJobs.forEach { it.cancel() }
        wearablesJobs.clear()
        metadataJobs.values.forEach { it.cancel() }
        metadataJobs.clear()
        goLiveHevcDecoder.reset()
        scope.cancel()
    }

    companion object {
        private const val TAG = "GlassesSessionManager"
    }
}
