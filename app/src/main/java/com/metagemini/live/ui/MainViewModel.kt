package com.metagemini.live.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.types.PermissionError
import com.meta.wearable.dat.core.types.RegistrationState
import com.meta.wearable.dat.mockdevice.api.camera.CameraFacing
import com.metagemini.live.audio.AudioRouteState
import com.metagemini.live.audio.BluetoothAudioRouter
import com.metagemini.live.audio.VoiceAudioEngine
import com.metagemini.live.data.SettingsRepository
import com.metagemini.live.gemini.GeminiConnectionState
import com.metagemini.live.gemini.GeminiLiveClient
import com.metagemini.live.gemini.GeminiLiveConfig
import com.metagemini.live.gemini.GeminiLiveProtocol
import com.metagemini.live.gemini.GeminiServerEvent
import com.metagemini.live.gemini.GeminiStreamStats
import com.metagemini.live.gemini.GeminiToolCall
import com.metagemini.live.hermes.HermesBridgeClient
import com.metagemini.live.hermes.HermesBridgeUrls
import com.metagemini.live.hermes.HermesSessionGate
import com.metagemini.live.gallery.GalleryMediaStore
import com.metagemini.live.gallery.GalleryPhotoSaver
import com.metagemini.live.gallery.GalleryVideoRecorder
import com.metagemini.live.gallery.RecordingAudioMode
import com.metagemini.live.gallery.RecordingFinalizeReason
import com.metagemini.live.glasses.CapturedGlassesPhoto
import com.metagemini.live.glasses.CompressedHevcFrame
import com.metagemini.live.glasses.CameraPermissionState
import com.metagemini.live.glasses.DatSessionExitRegistry
import com.metagemini.live.glasses.GlassesCameraPort
import com.metagemini.live.glasses.GlassesSessionManager
import com.metagemini.live.glasses.SessionExitTeardown
import com.metagemini.live.glasses.GlassesSessionMode
import com.metagemini.live.glasses.GlassesStreamSnapshot
import com.metagemini.live.glasses.HevcParameterSetCollector
import com.metagemini.live.glasses.HevcPreviewDecoder
import com.metagemini.live.glasses.LiveCameraStreamingController
import com.metagemini.live.glasses.MockDeviceUiState
import com.metagemini.live.glasses.MockGlassesController
import com.metagemini.live.service.LiveSessionService
import com.metagemini.live.streaming.AvcParameterSetCollector
import com.metagemini.live.streaming.UsbStreamSnapshot
import com.metagemini.live.streaming.UsbVideoStreamServer
import com.metagemini.live.streaming.YuvH264Encoder
import com.metagemini.live.voice.HandsFreeTriggerState
import com.metagemini.live.voice.HandsFreeVoiceTrigger
import com.metagemini.live.voice.VoiceInvocationCoordinator
import com.metagemini.live.voice.VoiceInvocationStatus
import com.metagemini.live.voice.VoiceTriggerAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class LiveUiState(
    val config: GeminiLiveConfig = GeminiLiveConfig(),
    val glasses: GlassesStreamSnapshot = GlassesStreamSnapshot(),
    val mockDevice: MockDeviceUiState = MockDeviceUiState(),
    val geminiState: GeminiConnectionState = GeminiConnectionState.DISCONNECTED,
    val geminiError: String? = null,
    val geminiStats: GeminiStreamStats = GeminiStreamStats(),
    val audioRoute: AudioRouteState = AudioRouteState(),
    val voiceStandby: HandsFreeTriggerState = HandsFreeTriggerState(),
    val voiceInvocation: VoiceInvocationStatus = VoiceInvocationStatus(),
    val isAudioRunning: Boolean = false,
    val isMicMuted: Boolean = false,
    val micLevel: Float = 0f,
    val isModelSpeaking: Boolean = false,
    val isVideoToGeminiEnabled: Boolean = true,
    val isCameraReleased: Boolean = false,
    val isVideoRecording: Boolean = false,
    val recordingElapsedMs: Long = 0L,
    val recordingAudioMode: RecordingAudioMode = RecordingAudioMode.DEFAULT,
    val videoQuality: VideoQuality = VideoQuality.HIGH,
    val glassesStreamFps: Int = SettingsRepository.DEFAULT_GLASSES_STREAM_FPS,
    val meetingPreviewActive: Boolean = false,
    val meetingVideoQuality: VideoQuality = VideoQuality.MEDIUM,
    val meetingStreamFps: Int = SettingsRepository.DEFAULT_MEETING_STREAM_FPS,
    val usbStream: UsbStreamSnapshot = UsbStreamSnapshot(),
    val usbStreamEnabled: Boolean = false,
    val transcript: List<TranscriptEntry> = emptyList(),
    val bannerMessage: String? = null,
) {
    val isSessionActive: Boolean
        get() = geminiState == GeminiConnectionState.CONNECTING ||
            geminiState == GeminiConnectionState.CONFIGURING ||
            geminiState == GeminiConnectionState.READY ||
            geminiState == GeminiConnectionState.RECONNECTING ||
            glasses.isStreaming ||
            isAudioRunning ||
            meetingPreviewActive
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepository = SettingsRepository(application)
    private val bluetoothAudioRouter = BluetoothAudioRouter(application)
    private val mockController = MockGlassesController(application)
    private val hermesBridgeClient = HermesBridgeClient()
    private val hermesSessionGate = HermesSessionGate()
    private val hermesJobs = ConcurrentHashMap.newKeySet<Job>()
    private val galleryMediaStore = GalleryMediaStore(application)
    private val galleryPhotoSaver = GalleryPhotoSaver(
        sink = galleryMediaStore,
        sdkInt = android.os.Build.VERSION.SDK_INT,
    )

    private val nextEntryId = AtomicLong(1L)

    private lateinit var voiceEngine: VoiceAudioEngine
    private lateinit var geminiClient: GeminiLiveClient
    private lateinit var glassesManager: GlassesSessionManager
    private lateinit var handsFreeTrigger: HandsFreeVoiceTrigger
    private val hevcPreviewDecoder = HevcPreviewDecoder()
    private val meetingHevcCsd = HevcParameterSetCollector()
    private val meetingAvcCsd = AvcParameterSetCollector()
    private var usbStreamServer: UsbVideoStreamServer? = null
    private var usbSnapshotJob: Job? = null
    private var yuvH264Encoder: YuvH264Encoder? = null
    private lateinit var galleryVideoRecorder: GalleryVideoRecorder
    private lateinit var cameraController: LiveCameraStreamingController
    private var recordingTickerJob: Job? = null
    private val exitTeardown = SessionExitTeardown()
    private val exitTeardownHandler: (String) -> Unit = { reason ->
        teardownForProcessExit(reason)
    }

    private val _uiState = MutableStateFlow(
        LiveUiState(
            config = settingsRepository.loadConfig(),
            videoQuality = settingsRepository.loadGlassesVideoQuality(),
            glassesStreamFps = settingsRepository.loadGlassesStreamFps(),
            recordingAudioMode = settingsRepository.loadRecordingAudioMode(),
            meetingVideoQuality = settingsRepository.loadMeetingVideoQuality(),
            meetingStreamFps = settingsRepository.loadMeetingStreamFps(),
            usbStream = UsbStreamSnapshot(port = settingsRepository.loadUsbStreamPort()),
        ),
    )
    val uiState: StateFlow<LiveUiState> = _uiState.asStateFlow()

    val previewBitmap: StateFlow<Bitmap?>
        get() = glassesManager.previewBitmap

    init {
        voiceEngine = VoiceAudioEngine(
            onMicPcm16kChunk = { pcm16k ->
                if (::geminiClient.isInitialized && geminiClient.isReady) {
                    geminiClient.sendAudioChunk(pcm16k)
                }
            },
        )

        geminiClient = GeminiLiveClient(
            onAudioOutputPcm24k = { pcm24k ->
                voiceEngine.enqueuePlaybackPcm24k(pcm24k)
            },
            onInterrupted = {
                voiceEngine.flushPlayback()
            },
        )

        glassesManager = GlassesSessionManager(
            context = application,
            onGeminiFrameJpeg = { jpegBytes ->
                if (geminiClient.isReady) {
                    geminiClient.sendVideoFrameJpeg(jpegBytes)
                }
            },
            onCompressedHevcFrame = { frame -> handleMeetingHevcFrame(frame) },
            onMeetingYuvFrame = { i420, width, height, pts ->
                handleMeetingYuvFrame(i420, width, height, pts)
            },
        )
        galleryVideoRecorder = GalleryVideoRecorder(galleryMediaStore)
        galleryVideoRecorder.setAudioMode(settingsRepository.loadRecordingAudioMode())
        voiceEngine.onRecordingMicPcm16k = { pcm -> galleryVideoRecorder.offerMicPcm16k(pcm) }
        voiceEngine.onRecordingAiPcm24k = { pcm -> galleryVideoRecorder.offerAiPcm24k(pcm) }
        glassesManager.onLiveRecordingFrame = { frame ->
            galleryVideoRecorder.offerFrame(frame)
        }
        glassesManager.onUnexpectedCameraLoss = {
            viewModelScope.launch {
                handleUnexpectedCameraLoss()
            }
        }
        cameraController = LiveCameraStreamingController(
            camera = object : GlassesCameraPort {
                override val isStreaming: Boolean
                    get() = glassesManager.snapshot.value.isStreaming
                override val isSessionHeld: Boolean
                    get() = glassesManager.isCameraHeld
                override fun startStreaming() = glassesManager.startStreaming()
                override fun stopStreaming() = glassesManager.stopStreaming()
                override suspend fun awaitStreaming(timeoutMs: Long) =
                    glassesManager.awaitStreaming(timeoutMs)
                override suspend fun awaitStopped(timeoutMs: Long) =
                    glassesManager.awaitStopped(timeoutMs)
            },
            recording = galleryVideoRecorder,
            isLiveSessionActive = { isGeminiLiveSessionActive() },
            canStartCamera = {
                val state = _uiState.value
                state.glasses.registrationState == RegistrationState.REGISTERED ||
                    state.mockDevice.isPaired
            },
        )

        handsFreeTrigger = HandsFreeVoiceTrigger(
            context = application,
            onCommandMatched = { action -> handleHandsFreeVoiceAction(action) },
        )

        applyConfigToManagers(_uiState.value.config)
        wireMetaVoiceInvocations()
        observeFlows()
        DatSessionExitRegistry.register(exitTeardownHandler)
    }

    private fun wireMetaVoiceInvocations() {
        VoiceInvocationCoordinator.ensureStreamStarted()
        VoiceInvocationCoordinator.onLaunchAppRequested = {
            withContext(Dispatchers.Main) {
                val state = _uiState.value
                if (state.config.apiKey.isBlank()) {
                    _uiState.update {
                        it.copy(bannerMessage = "Voice launch received — add your Gemini API key in Settings first.")
                    }
                    Result.failure(IllegalStateException("Add your Gemini API key in Settings first."))
                } else {
                    appendSystemNote("Triggered by Meta glasses voice command (\"Hey Meta\").")
                    if (!state.isSessionActive) {
                        startLiveSession()
                    }
                    Result.success("Starting Gemini Live capture.")
                }
            }
        }
    }

    private fun handleHandsFreeVoiceAction(action: VoiceTriggerAction) {
        when (action) {
            VoiceTriggerAction.START_LIVE_CAPTURE -> {
                if (!_uiState.value.isSessionActive) {
                    appendSystemNote("Hands-free voice trigger heard — starting live capture.")
                    // Brief delay so SpeechRecognizer fully releases Android audio capture
                    viewModelScope.launch {
                        delay(200L)
                        startLiveSession()
                    }
                }
            }

            VoiceTriggerAction.CAPTURE_HIGH_RES_PHOTO -> {
                if (_uiState.value.glasses.isStreaming) {
                    captureAndAskAboutView()
                }
            }

            VoiceTriggerAction.START_VIDEO_RECORDING -> {
                if (isGeminiLiveSessionActive()) {
                    startVideoRecordingFromUi()
                }
            }

            VoiceTriggerAction.STOP_VIDEO_RECORDING -> {
                if (_uiState.value.isVideoRecording) {
                    stopVideoRecordingFromUi()
                }
            }

            VoiceTriggerAction.STOP_LIVE_CAPTURE -> {
                if (_uiState.value.isSessionActive) {
                    stopLiveSession()
                }
            }
        }
    }

    private fun observeFlows() {
        viewModelScope.launch {
            glassesManager.snapshot.collect { snap ->
                _uiState.update { it.copy(glasses = snap) }
            }
        }
        viewModelScope.launch {
            LiveSessionService.foregroundStartError.collect { error ->
                if (!error.isNullOrBlank() && _uiState.value.meetingPreviewActive) {
                    _uiState.update { it.copy(bannerMessage = error) }
                    stopMeetingPreview()
                }
            }
        }
        viewModelScope.launch {
            mockController.state.collect { mock ->
                _uiState.update { it.copy(mockDevice = mock) }
            }
        }
        viewModelScope.launch {
            VoiceInvocationCoordinator.status.collect { inv ->
                _uiState.update { it.copy(voiceInvocation = inv) }
            }
        }
        viewModelScope.launch {
            handsFreeTrigger.state.collect { triggerState ->
                _uiState.update { it.copy(voiceStandby = triggerState) }
            }
        }
        viewModelScope.launch {
            geminiClient.connectionState.collect { state ->
                _uiState.update { it.copy(geminiState = state) }
                if (state == GeminiConnectionState.READY) {
                    appendSystemNote("Connected to Gemini Live (${_uiState.value.config.model}). Start speaking!")
                }
                if (state == GeminiConnectionState.RECONNECTING ||
                    state == GeminiConnectionState.DISCONNECTED ||
                    state == GeminiConnectionState.ERROR
                ) {
                    invalidateHermesSession(cancelRemoteTask = false)
                }
            }
        }
        viewModelScope.launch {
            geminiClient.lastError.collect { err ->
                _uiState.update { it.copy(geminiError = err) }
            }
        }
        viewModelScope.launch {
            geminiClient.stats.collect { stats ->
                _uiState.update { it.copy(geminiStats = stats) }
            }
        }
        viewModelScope.launch {
            bluetoothAudioRouter.routeState.collect { route ->
                _uiState.update { it.copy(audioRoute = route) }
            }
        }
        viewModelScope.launch {
            voiceEngine.isRunning.collect { running ->
                _uiState.update { it.copy(isAudioRunning = running) }
            }
        }
        viewModelScope.launch {
            voiceEngine.isMuted.collect { muted ->
                _uiState.update { it.copy(isMicMuted = muted) }
            }
        }
        viewModelScope.launch {
            voiceEngine.micLevel.collect { level ->
                _uiState.update { it.copy(micLevel = level) }
            }
        }
        viewModelScope.launch {
            voiceEngine.isModelSpeaking.collect { speaking ->
                _uiState.update { it.copy(isModelSpeaking = speaking) }
            }
        }
        viewModelScope.launch {
            geminiClient.events.collect { event ->
                handleGeminiEvent(event)
            }
        }
    }

    private fun handleGeminiEvent(event: GeminiServerEvent) {
        when (event) {
            is GeminiServerEvent.InputTranscript -> {
                upsertTranscript(
                    role = SpeakerRole.USER,
                    chunk = event.text,
                    finished = event.finished,
                )
            }

            is GeminiServerEvent.OutputTranscript -> {
                upsertTranscript(
                    role = SpeakerRole.GEMINI,
                    chunk = event.text,
                    finished = event.finished,
                )
            }

            is GeminiServerEvent.ModelText -> {
                upsertTranscript(
                    role = SpeakerRole.GEMINI,
                    chunk = event.text,
                    finished = false,
                )
            }

            is GeminiServerEvent.ToolCallRequest -> {
                event.calls.forEach { call -> executeVoiceToolCall(call) }
            }

            is GeminiServerEvent.Interrupted -> {
                finalizeOpenTranscripts()
                appendSystemNote("Interrupted — listening...")
            }

            is GeminiServerEvent.TurnComplete -> {
                finalizeOpenTranscripts()
            }

            is GeminiServerEvent.GoAway -> {
                appendSystemNote(
                    "Gemini session expiring soon (${event.timeLeft ?: "reconnect recommended"}).",
                )
            }

            is GeminiServerEvent.SetupComplete,
            is GeminiServerEvent.AudioOutput,
            -> Unit
        }
    }

    private fun executeVoiceToolCall(call: GeminiToolCall) {
        Log.i(TAG, "Voice tool call ${call.name}")
        when (call.name) {
            GeminiLiveProtocol.TOOL_CAPTURE_HIGH_RES_PHOTO -> {
                val blocked = cameraController.captureBlockedReason()
                if (blocked != null) {
                    appendSystemNote(blocked)
                    sendLoggedToolResponse(call, "error", blocked)
                    return
                }
                appendSystemNote("Voice command -> capturing full-resolution glasses photo...")
                capturePhotoAndSaveToGallery { result ->
                    result.onSuccess { saved ->
                        sendLoggedToolResponse(call, "ok", saved.toolMessage)
                    }.onFailure { err ->
                        sendLoggedToolResponse(call, "error", err.message ?: "Camera stream is not active.")
                    }
                }
            }

            GeminiLiveProtocol.TOOL_SET_VIDEO_STREAMING -> {
                val enabled = runCatching {
                    JSONObject(call.argsJson).optBoolean("enabled", true)
                }.getOrDefault(true)
                viewModelScope.launch {
                    val outcome = applyVideoStreaming(enabled, source = "Voice command")
                    sendLoggedToolResponse(
                        call,
                        if (outcome.ok) "ok" else "error",
                        outcome.message,
                    )
                }
            }

            GeminiLiveProtocol.TOOL_START_VIDEO_RECORDING -> {
                viewModelScope.launch {
                    val result = startVideoRecordingInternal()
                    appendSystemNote(result.message)
                    sendLoggedToolResponse(call, if (result.ok) "ok" else "error", result.message)
                }
            }

            GeminiLiveProtocol.TOOL_STOP_VIDEO_RECORDING -> {
                viewModelScope.launch {
                    val result = stopVideoRecordingInternal(RecordingFinalizeReason.USER_STOP)
                    appendSystemNote(result.message)
                    sendLoggedToolResponse(call, if (result.ok) "ok" else "error", result.message)
                }
            }

            GeminiLiveProtocol.TOOL_STOP_LIVE_SESSION -> {
                appendSystemNote("Voice command -> ending live capture session.")
                sendLoggedToolResponse(call, "ok", "Stopping live capture session now.")
                viewModelScope.launch {
                    delay(1200L) // Let Gemini finish its brief spoken goodbye
                    stopLiveSession()
                }
            }

            GeminiLiveProtocol.TOOL_ASK_HERMES,
            GeminiLiveProtocol.TOOL_STEER_HERMES,
            GeminiLiveProtocol.TOOL_CANCEL_HERMES,
            -> executeHermesToolCall(call)

            else -> {
                sendLoggedToolResponse(call, "error", "Unsupported tool: ${call.name}")
            }
        }
    }

    private fun executeHermesToolCall(call: GeminiToolCall) {
        val config = _uiState.value.config
        if (!config.isHermesBridgeEnabled) {
            geminiClient.sendToolResponse(
                callId = call.id,
                toolName = call.name,
                response = HermesBridgeClient.errorResponse("Hermes Bridge is not configured."),
            )
            return
        }

        appendSystemNote("Delegating to Hermes (${call.name})...")
        val generation = hermesSessionGate.snapshot()
        val job = viewModelScope.launch(Dispatchers.IO) {
            val response = hermesBridgeClient.invoke(
                baseUrl = config.hermesBridgeUrl,
                bearerToken = config.hermesBridgeToken,
                toolName = call.name,
                argsJson = call.argsJson,
            )
            if (!hermesSessionGate.isCurrent(generation)) {
                Log.i(TAG, "Dropping stale Hermes toolResponse for ${call.name} after session change")
                return@launch
            }
            Log.i(TAG, "Voice tool ${call.name} -> ${response.optString("status", "ok")}: ${response.optString("result").ifBlank { response.optString("error") }.take(180)}")
            val sent = geminiClient.sendToolResponse(
                callId = call.id,
                toolName = call.name,
                response = response,
            )
            if (!sent) {
                Log.w(TAG, "Failed to send Hermes toolResponse for ${call.name}")
            }
            appendSystemNote(hermesCompletionNote(call.name, response))
        }
        hermesJobs += job
        job.invokeOnCompletion { hermesJobs -= job }
    }

    private fun hermesCompletionNote(toolName: String, response: JSONObject): String {
        val status = response.optString("status")
        val error = response.optString("error")
        return when {
            status.equals("error", ignoreCase = true) || error.isNotBlank() ->
                "Hermes $toolName failed: ${error.ifBlank { status.ifBlank { "error" } }}"
            status.isNotBlank() -> "Hermes $toolName: $status"
            else -> "Hermes $toolName finished."
        }
    }

    private fun invalidateHermesSession(cancelRemoteTask: Boolean) {
        val hadHermesWork = hermesBridgeClient.hasInFlight() || hermesJobs.isNotEmpty()
        hermesSessionGate.bump()
        hermesJobs.forEach { job -> job.cancel() }
        hermesJobs.clear()
        val config = _uiState.value.config
        if (cancelRemoteTask && config.isHermesBridgeEnabled && hadHermesWork) {
            viewModelScope.launch(Dispatchers.IO) {
                hermesBridgeClient.cancelHermesBestEffort(
                    baseUrl = config.hermesBridgeUrl,
                    bearerToken = config.hermesBridgeToken,
                )
            }
        }
        hermesBridgeClient.cancelInFlight()
    }

    private fun upsertTranscript(role: SpeakerRole, chunk: String, finished: Boolean) {
        if (chunk.isEmpty() && !finished) return
        _uiState.update { state ->
            val current = state.transcript.toMutableList()
            val last = current.lastOrNull()
            if (last != null && last.role == role && last.isPartial) {
                current[current.lastIndex] = last.copy(
                    text = (last.text + chunk).trimStart(),
                    isPartial = !finished,
                )
            } else if (chunk.isNotBlank()) {
                current += TranscriptEntry(
                    id = nextEntryId.getAndIncrement(),
                    role = role,
                    text = chunk.trimStart(),
                    isPartial = !finished,
                )
            }
            val trimmed = if (current.size > 60) current.takeLast(60) else current
            state.copy(transcript = trimmed)
        }
    }

    private fun finalizeOpenTranscripts() {
        _uiState.update { state ->
            state.copy(
                transcript = state.transcript.map { entry ->
                    if (entry.isPartial) entry.copy(isPartial = false) else entry
                },
            )
        }
    }

    private fun appendSystemNote(message: String) {
        _uiState.update { state ->
            val updated = (state.transcript + TranscriptEntry(
                id = nextEntryId.getAndIncrement(),
                role = SpeakerRole.SYSTEM,
                text = message,
                isPartial = false,
            )).takeLast(60)
            state.copy(transcript = updated)
        }
    }

    fun updateConfig(newConfig: GeminiLiveConfig): Boolean {
        val urlError = HermesBridgeUrls.validationError(newConfig.hermesBridgeUrl)
        if (urlError != null) {
            _uiState.update { it.copy(bannerMessage = urlError) }
            return false
        }
        val normalized = newConfig.copy(
            hermesBridgeUrl = HermesBridgeUrls.normalize(newConfig.hermesBridgeUrl),
            hermesBridgeToken = newConfig.hermesBridgeToken.trim(),
        )
        settingsRepository.saveConfig(normalized)
        applyConfigToManagers(normalized)
        _uiState.update {
            it.copy(config = settingsRepository.loadConfig(), bannerMessage = "Settings saved")
        }
        return true
    }

    fun setRecordingAudioMode(mode: RecordingAudioMode) {
        settingsRepository.saveRecordingAudioMode(mode)
        galleryVideoRecorder.setAudioMode(mode)
        _uiState.update { it.copy(recordingAudioMode = mode) }
    }

    fun setGlassesStreamSettings(quality: VideoQuality, streamFps: Int) {
        settingsRepository.saveGlassesVideoQuality(quality)
        settingsRepository.saveGlassesStreamFps(streamFps)
        glassesManager.videoQuality = quality
        glassesManager.streamFrameRate = streamFps
        _uiState.update { it.copy(videoQuality = quality, glassesStreamFps = streamFps) }
    }

    private fun applyConfigToManagers(config: GeminiLiveConfig) {
        if (_uiState.value.meetingPreviewActive) {
            glassesManager.videoQuality = _uiState.value.meetingVideoQuality
            glassesManager.streamFrameRate = _uiState.value.meetingStreamFps
        } else {
            glassesManager.videoQuality = _uiState.value.videoQuality
            glassesManager.streamFrameRate = _uiState.value.glassesStreamFps
        }
        glassesManager.geminiFrameIntervalMs = config.minFrameIntervalMs
        glassesManager.geminiMaxDimension = config.maxVideoDimension
        glassesManager.geminiJpegQuality = config.jpegQuality
        handsFreeTrigger.customWakePhrase = config.customWakePhrase
    }

    fun registerWithMetaAi(activity: Activity) {
        glassesManager.startRegistration(activity)
    }

    fun unregisterFromMetaAi(activity: Activity) {
        glassesManager.startUnregistration(activity)
    }

    fun onDatCameraPermissionResult(granted: Boolean, errorMessage: String? = null) {
        glassesManager.onPermissionResult(granted, errorMessage)
        if (granted) {
            appendSystemNote("Meta glasses camera permission granted.")
        }
    }

    fun onDatCameraPermissionRequestFailed(error: PermissionError) {
        glassesManager.onPermissionRequestFailed(error)
    }

    fun enableMockModeWithPhoneCamera(facing: CameraFacing = CameraFacing.BACK) {
        glassesManager.stopStreaming()
        mockController.enableMockRayBanWithPhoneCamera(facing)
            .onSuccess {
                glassesManager.refreshCameraPermissionStatus()
                VoiceInvocationCoordinator.ensureStreamStarted()
                _uiState.update {
                    it.copy(bannerMessage = "Mock Ray-Ban Meta enabled (using phone camera)")
                }
                appendSystemNote("Mock Ray-Ban Meta paired using phone camera.")
            }
            .onFailure { err ->
                _uiState.update { it.copy(bannerMessage = err.message ?: "Failed to enable mock glasses") }
            }
    }

    fun simulateMetaVoiceLaunch() {
        VoiceInvocationCoordinator.ensureStreamStarted()
        mockController.simulateVoiceLaunch()
            .onSuccess {
                _uiState.update { it.copy(bannerMessage = "Simulated \"Hey Meta\" voice launch sent!") }
            }
            .onFailure { err ->
                _uiState.update { it.copy(bannerMessage = err.message ?: "Mock voice launch failed") }
            }
    }

    fun disableMockMode() {
        glassesManager.stopStreaming()
        mockController.disableMockMode()
        _uiState.update { it.copy(bannerMessage = "Mock mode disabled — using real Meta glasses") }
    }

    fun toggleHandsFreeVoiceStandby() {
        val currentEnabled = _uiState.value.voiceStandby.isEnabled
        if (currentEnabled) {
            handsFreeTrigger.stopStandbyListening()
            if (!_uiState.value.isSessionActive) {
                bluetoothAudioRouter.stopVoiceRouting()
            }
            appendSystemNote("Hands-free voice standby disabled.")
        } else {
            // Route glasses Bluetooth mic so the user can say "Hey Gemini" / "Start live capture"
            bluetoothAudioRouter.startVoiceRouting()
            if (_uiState.value.isSessionActive) {
                // Will activate automatically once the current session ends
                handsFreeTrigger.startStandbyListening()
                handsFreeTrigger.pauseForActiveSession()
            } else {
                handsFreeTrigger.startStandbyListening()
            }
            val custom = _uiState.value.config.customWakePhrase.takeIf { it.isNotBlank() }
            val hint = custom ?: "Hey Gemini\" or \"Start live capture"
            appendSystemNote("Voice standby listening — say \"$hint\" to start live capture hands-free.")
        }
    }

    fun attachMeetingPreviewSurface(surface: android.view.Surface?) {
        hevcPreviewDecoder.setSurface(surface)
        if (surface != null) {
            val quality = _uiState.value.meetingVideoQuality
            val (width, height) = meetingPreviewSize(quality)
            hevcPreviewDecoder.start(width, height)
        }
    }

    fun reportMeetingPreviewPermissionDenied() {
        _uiState.update {
            it.copy(bannerMessage = "Bluetooth permission is required for Meeting Preview.")
        }
    }

    fun startMeetingPreview() {
        val state = _uiState.value
        if (state.meetingPreviewActive) return
        if (state.isSessionActive && !state.meetingPreviewActive) {
            stopLiveSession()
        }

        handsFreeTrigger.pauseForActiveSession()
        bluetoothAudioRouter.stopVoiceRouting()
        glassesManager.clearError()
        glassesManager.sessionMode = GlassesSessionMode.MEETING_PREVIEW
        glassesManager.compressVideo = true
        glassesManager.sendVideoToGeminiEnabled = false
        glassesManager.videoQuality = state.meetingVideoQuality
        glassesManager.streamFrameRate = state.meetingStreamFps

        if (!LiveSessionService.start(getApplication(), LiveSessionService.MODE_MEETING)) {
            _uiState.update {
                it.copy(bannerMessage = "Bluetooth permission is required for Meeting Preview.")
            }
            return
        }
        meetingHevcCsd.reset()
        meetingAvcCsd.reset()
        val (width, height) = meetingPreviewSize(state.meetingVideoQuality)
        hevcPreviewDecoder.start(width, height)
        _uiState.update { it.copy(meetingPreviewActive = true, bannerMessage = null) }

        val isRegistered = state.glasses.registrationState == RegistrationState.REGISTERED ||
            state.mockDevice.isPaired
        if (isRegistered) {
            viewModelScope.launch {
                prepareCameraPermissionForStart("meeting-preview")
                glassesManager.startStreaming()
            }
        } else {
            _uiState.update {
                it.copy(bannerMessage = "Register glasses or enable Mock Mode before Meeting Preview.")
            }
        }
    }

    fun stopMeetingPreview() {
        stopUsbStream()
        hevcPreviewDecoder.stop()
        meetingHevcCsd.reset()
        meetingAvcCsd.reset()
        glassesManager.stopStreaming()
        glassesManager.sessionMode = GlassesSessionMode.GEMINI_LIVE
        glassesManager.compressVideo = false
        glassesManager.sendVideoToGeminiEnabled = true
        glassesManager.videoQuality = _uiState.value.videoQuality
        glassesManager.streamFrameRate = _uiState.value.glassesStreamFps
        LiveSessionService.stop(getApplication())
        _uiState.update {
            it.copy(
                meetingPreviewActive = false,
                usbStreamEnabled = false,
                usbStream = it.usbStream.copy(isRunning = false, clientCount = 0),
            )
        }
        if (_uiState.value.voiceStandby.isEnabled) {
            handsFreeTrigger.resumeAfterSessionIfEnabled()
        }
    }

    fun setMeetingPreviewPreset(quality: VideoQuality, fps: Int) {
        settingsRepository.saveMeetingVideoQuality(quality)
        settingsRepository.saveMeetingStreamFps(fps)
        _uiState.update { it.copy(meetingVideoQuality = quality, meetingStreamFps = fps) }
        if (_uiState.value.meetingPreviewActive) {
            glassesManager.videoQuality = quality
            glassesManager.streamFrameRate = fps
            glassesManager.compressVideo = true
            meetingHevcCsd.reset()
            meetingAvcCsd.reset()
            val (width, height) = meetingPreviewSize(quality)
            hevcPreviewDecoder.resetForRestart(width, height)
            viewModelScope.launch {
                glassesManager.restartStreamingAwaitingStop()
            }
        }
    }

    fun toggleUsbStream() {
        if (_uiState.value.usbStreamEnabled) {
            stopUsbStream()
        } else {
            startUsbStream()
        }
    }

    private fun startUsbStream() {
        if (!_uiState.value.meetingPreviewActive) return
        val port = settingsRepository.loadUsbStreamPort()
        val server = UsbVideoStreamServer(port)
        val started = server.start()
        if (started.isFailure) {
            _uiState.update {
                it.copy(bannerMessage = started.exceptionOrNull()?.message ?: "USB stream failed to bind")
            }
            return
        }
        meetingHevcCsd.complete()?.let { server.seedHevcCsd(it) }
        meetingAvcCsd.complete()?.let { server.seedAvcCsd(it) }
        usbStreamServer = server
        _uiState.update { it.copy(usbStreamEnabled = true, usbStream = server.snapshot.value) }
        usbSnapshotJob?.cancel()
        usbSnapshotJob = viewModelScope.launch {
            server.snapshot.collect { snap ->
                _uiState.update { it.copy(usbStream = snap, usbStreamEnabled = snap.isRunning) }
            }
        }
    }

    private fun stopUsbStream() {
        usbSnapshotJob?.cancel()
        usbSnapshotJob = null
        yuvH264Encoder?.stop()
        yuvH264Encoder = null
        usbStreamServer?.stop()
        usbStreamServer = null
        _uiState.update {
            it.copy(
                usbStreamEnabled = false,
                usbStream = it.usbStream.copy(isRunning = false, clientCount = 0, framesSent = 0),
            )
        }
    }

    private fun handleMeetingHevcFrame(frame: CompressedHevcFrame) {
        meetingHevcCsd.offer(frame.data)
        hevcPreviewDecoder.decode(frame.data, frame.presentationTimeUs, frame.isCodecConfig)
        usbStreamServer?.offerHevc(frame.data, frame.isCodecConfig)
    }

    private fun handleMeetingYuvFrame(i420: ByteArray, width: Int, height: Int, presentationTimeUs: Long) {
        val server = usbStreamServer ?: return
        val encoder = yuvH264Encoder ?: YuvH264Encoder { encoded, isConfig ->
            meetingAvcCsd.offer(encoded)
            server.offerH264(encoded, isConfig)
        }.also { yuvH264Encoder = it }
        encoder.encodeI420(i420, width, height, presentationTimeUs)
    }

    private fun meetingPreviewSize(quality: VideoQuality): Pair<Int, Int> {
        return when (quality) {
            VideoQuality.HIGH -> 720 to 1280
            VideoQuality.LOW -> 360 to 640
            else -> 504 to 896
        }
    }

    fun startLiveSession() {
        val state = _uiState.value
        if (state.meetingPreviewActive) {
            stopMeetingPreview()
        }
        if (state.config.apiKey.isBlank()) {
            _uiState.update {
                it.copy(bannerMessage = "Add your Gemini API key in Settings first.")
            }
            return
        }

        // Suspend standby SpeechRecognizer so VoiceAudioEngine has exclusive mic access
        handsFreeTrigger.pauseForActiveSession()

        _uiState.update { it.copy(bannerMessage = null) }
        glassesManager.clearError()
        glassesManager.sessionMode = GlassesSessionMode.GEMINI_LIVE
        glassesManager.compressVideo = false
        glassesManager.sendVideoToGeminiEnabled = true
        glassesManager.liveRecordingEnabled = false
        glassesManager.videoQuality = _uiState.value.videoQuality
        glassesManager.streamFrameRate = _uiState.value.glassesStreamFps
        _uiState.update {
            it.copy(
                isVideoToGeminiEnabled = true,
                isCameraReleased = false,
                isVideoRecording = false,
                recordingElapsedMs = 0L,
            )
        }

        // 0. Start foreground service + partial wake lock so screen-off won't kill mic or sockets
        LiveSessionService.start(getApplication())

        // 1. Route voice audio through paired Meta glasses (Bluetooth HFP/SCO) or phone fallback
        bluetoothAudioRouter.startVoiceRouting()

        // 2. Start Meta glasses camera stream if registered (or mock-paired)
        val isRegistered = state.glasses.registrationState == RegistrationState.REGISTERED ||
            state.mockDevice.isPaired
        if (isRegistered) {
            viewModelScope.launch {
                prepareCameraPermissionForStart("go-live")
                glassesManager.startStreaming()
            }
        } else {
            appendSystemNote("Meta glasses not registered yet — starting voice-only Gemini session. Open Glasses menu to connect or enable Mock Mode.")
        }

        // 3. Connect Gemini Live WebSocket
        hermesSessionGate.bump()
        geminiClient.connect(state.config)

        // 4. Start full-duplex 16kHz mic capture & 24kHz speaker playback
        voiceEngine.start().onFailure { err ->
            _uiState.update {
                it.copy(bannerMessage = "Audio error: ${err.message}")
            }
        }
    }

    fun stopLiveSession() {
        if (_uiState.value.meetingPreviewActive) {
            stopMeetingPreview()
            return
        }
        LiveSessionService.stop(getApplication())
        invalidateHermesSession(cancelRemoteTask = true)
        voiceEngine.stop()
        geminiClient.disconnect()
        glassesManager.liveRecordingEnabled = false
        viewModelScope.launch {
            stopVideoRecordingInternal(RecordingFinalizeReason.STOP_LIVE_SESSION)
            cameraController.onStopLiveSession()
        }
        glassesManager.stopStreaming()
        _uiState.update {
            it.copy(
                isVideoToGeminiEnabled = true,
                isCameraReleased = false,
                isVideoRecording = false,
                recordingElapsedMs = 0L,
            )
        }
        finalizeOpenTranscripts()
        appendSystemNote("Live session stopped.")

        if (_uiState.value.voiceStandby.isEnabled) {
            // Keep Bluetooth audio routed for standby wake-phrase listening
            handsFreeTrigger.resumeAfterSessionIfEnabled()
        } else {
            bluetoothAudioRouter.stopVoiceRouting()
        }
    }

    fun toggleMute() {
        val nextMuted = !_uiState.value.isMicMuted
        voiceEngine.setMuted(nextMuted)
        if (nextMuted && geminiClient.isReady) {
            geminiClient.sendAudioStreamEnd()
        }
    }

    fun toggleVideoToGemini() {
        val next = !_uiState.value.isVideoToGeminiEnabled || _uiState.value.isCameraReleased
        viewModelScope.launch {
            applyVideoStreaming(next, source = "HUD")
        }
    }

    fun toggleVideoRecording() {
        if (_uiState.value.isVideoRecording) {
            stopVideoRecordingFromUi()
        } else {
            startVideoRecordingFromUi()
        }
    }

    fun startVideoRecordingFromUi() {
        viewModelScope.launch {
            val result = startVideoRecordingInternal()
            appendSystemNote(result.message)
            if (!result.ok) {
                _uiState.update { it.copy(bannerMessage = result.message) }
            }
        }
    }

    fun stopVideoRecordingFromUi() {
        viewModelScope.launch {
            val result = stopVideoRecordingInternal(RecordingFinalizeReason.USER_STOP)
            appendSystemNote(result.message)
            if (!result.ok) {
                _uiState.update { it.copy(bannerMessage = result.message) }
            }
        }
    }

    fun sendTextPrompt(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (!geminiClient.isReady) {
            _uiState.update { it.copy(bannerMessage = "Start a Live Session before sending prompts.") }
            return
        }
        val sent = geminiClient.sendTextPrompt(trimmed)
        if (sent) {
            upsertTranscript(SpeakerRole.USER, trimmed, finished = true)
        }
    }

    fun captureAndAskAboutView() {
        val blocked = cameraController.captureBlockedReason()
        if (blocked != null) {
            _uiState.update { it.copy(bannerMessage = blocked) }
            appendSystemNote(blocked)
            return
        }
        capturePhotoAndSaveToGallery { result ->
            result.onSuccess { saved ->
                _uiState.update { it.copy(bannerMessage = saved.uiMessage) }
                appendSystemNote(saved.uiMessage)
                if (geminiClient.isReady) {
                    geminiClient.sendTextPrompt("Describe what I'm looking at in this high-resolution snapshot.")
                    upsertTranscript(SpeakerRole.USER, "[HD Snapshot] What am I looking at?", finished = true)
                }
            }.onFailure { err ->
                _uiState.update { it.copy(bannerMessage = err.message ?: "Snapshot failed") }
            }
        }
    }

    fun clearTranscript() {
        _uiState.update { it.copy(transcript = emptyList()) }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(bannerMessage = null) }
        glassesManager.clearError()
    }

    fun onAppForegrounded() {
        val registered = _uiState.value.glasses.registrationState == RegistrationState.REGISTERED ||
            _uiState.value.mockDevice.isPaired
        if (registered) {
            Log.i(TAG, "App returned to foreground; refreshing glasses camera permission")
            glassesManager.refreshCameraPermission(reason = "foreground")
        }
    }

    fun teardownForProcessExit(reason: String) {
        val ran = exitTeardown.run {
            Log.i(TAG, "Exit teardown starting ($reason)")
            stopUsbStream()
            hevcPreviewDecoder.stop()
            glassesManager.liveRecordingEnabled = false
            glassesManager.stopStreaming()
            LiveSessionService.stop(getApplication())
            if (::voiceEngine.isInitialized) {
                voiceEngine.stop()
            }
            if (::geminiClient.isInitialized) {
                geminiClient.disconnect()
            }
            bluetoothAudioRouter.stopVoiceRouting()
            Log.i(TAG, "Exit teardown finished ($reason)")
        }
        if (!ran) {
            Log.i(TAG, "Exit teardown already in progress; ignoring duplicate ($reason)")
        }
    }

    private suspend fun prepareCameraPermissionForStart(reason: String) {
        glassesManager.ensureCameraPermissionChecked(reason)
        val permission = glassesManager.snapshot.value.cameraPermissionState
        if (permission == CameraPermissionState.DENIED) {
            val message = "Glasses camera permission is not granted. Open the Glasses menu and tap Request Glasses Camera Permission."
            _uiState.update { it.copy(bannerMessage = message) }
            appendSystemNote(message)
        } else if (permission == CameraPermissionState.UNKNOWN) {
            Log.w(TAG, "Camera permission still UNKNOWN before $reason; starting stream without treating it as denied")
        }
    }

    override fun onCleared() {
        super.onCleared()
        DatSessionExitRegistry.unregister(exitTeardownHandler)
        teardownForProcessExit("viewmodel-cleared")
        VoiceInvocationCoordinator.onLaunchAppRequested = null
        handsFreeTrigger.release()
        invalidateHermesSession(cancelRemoteTask = false)
        hermesBridgeClient.release()
        recordingTickerJob?.cancel()
        voiceEngine.release()
        geminiClient.release()
        glassesManager.onUnexpectedCameraLoss = null
        kotlinx.coroutines.runBlocking {
            galleryVideoRecorder.release()
        }
        glassesManager.release()
        mockController.disableMockMode()
    }

    private fun sendLoggedToolResponse(call: GeminiToolCall, status: String, message: String) {
        Log.i(TAG, "Voice tool ${call.name} -> $status: ${message.take(180)}")
        geminiClient.sendToolResponse(
            callId = call.id,
            toolName = call.name,
            status = status,
            message = message,
        )
    }

    private fun isGeminiLiveSessionActive(): Boolean {
        val state = _uiState.value
        if (state.meetingPreviewActive) return false
        return state.geminiState == GeminiConnectionState.CONNECTING ||
            state.geminiState == GeminiConnectionState.CONFIGURING ||
            state.geminiState == GeminiConnectionState.READY ||
            state.geminiState == GeminiConnectionState.RECONNECTING ||
            state.isAudioRunning
    }

    private data class SavedCaptureUi(
        val toolMessage: String,
        val uiMessage: String,
    )

    private fun capturePhotoAndSaveToGallery(onResult: (Result<SavedCaptureUi>) -> Unit) {
        glassesManager.captureHighResSnapshot { result ->
            result.onSuccess { captured ->
                viewModelScope.launch(Dispatchers.IO) {
                    val saved = saveCapturedPhoto(captured)
                    withContext(Dispatchers.Main) {
                        onResult(Result.success(saved))
                    }
                }
            }.onFailure { err ->
                onResult(Result.failure(err))
            }
        }
    }

    private fun saveCapturedPhoto(captured: CapturedGlassesPhoto): SavedCaptureUi {
        val save = galleryPhotoSaver.savePhoto(
            originalBytes = captured.galleryBytes,
            fallbackJpegBytes = captured.jpegFallbackBytes,
            preferredMimeType = captured.galleryMimeType,
        )
        val galleryNote = save.userMessage()
        val prefix = if (captured.usedLiveFrameFallback) {
            val reason = captured.captureFailureReason ?: "DAT high-res photo timed out or failed"
            "$reason. Saved the latest live video frame to Pictures/MetaGlasses as a fallback and sent it to Gemini."
        } else {
            "High-resolution photo captured from Meta glasses and streamed into the session."
        }
        return SavedCaptureUi(
            toolMessage = "$prefix $galleryNote",
            uiMessage = if (captured.usedLiveFrameFallback) {
                "DAT photo timed out/failed; saved latest live frame to Gallery. $galleryNote"
            } else if (save.saved) {
                "HD snapshot sent to Gemini. $galleryNote"
            } else {
                "HD snapshot sent to Gemini. $galleryNote"
            },
        )
    }

    private suspend fun applyVideoStreaming(
        enabled: Boolean,
        source: String,
    ): com.metagemini.live.glasses.CameraStreamingResult {
        if (!enabled) {
            glassesManager.sendVideoToGeminiEnabled = false
        }
        val outcome = cameraController.setVideoStreaming(enabled)
        val videoEnabled = outcome.ok && outcome.enabled
        glassesManager.sendVideoToGeminiEnabled = videoEnabled
        if (!videoEnabled) {
            glassesManager.liveRecordingEnabled = false
            stopRecordingTicker()
        }
        _uiState.update {
            it.copy(
                isVideoToGeminiEnabled = videoEnabled,
                isCameraReleased = isGeminiLiveSessionActive() && !outcome.cameraHeld,
                isVideoRecording = galleryVideoRecorder.isRecording,
                recordingElapsedMs = if (galleryVideoRecorder.isRecording) {
                    galleryVideoRecorder.elapsedMs
                } else {
                    0L
                },
            )
        }
        appendSystemNote("$source -> ${outcome.message}")
        return outcome
    }

    private suspend fun startVideoRecordingInternal(): com.metagemini.live.gallery.RecordingCommandResult {
        galleryVideoRecorder.setAudioMode(_uiState.value.recordingAudioMode)
        val result = cameraController.startRecording()
        glassesManager.liveRecordingEnabled = galleryVideoRecorder.isRecording
        _uiState.update {
            it.copy(
                isVideoRecording = galleryVideoRecorder.isRecording,
                recordingElapsedMs = if (galleryVideoRecorder.isRecording) 0L else it.recordingElapsedMs,
            )
        }
        if (galleryVideoRecorder.isRecording) {
            startRecordingTicker()
        }
        return result
    }

    private suspend fun stopVideoRecordingInternal(
        reason: RecordingFinalizeReason,
    ): com.metagemini.live.gallery.RecordingCommandResult {
        glassesManager.liveRecordingEnabled = false
        val result = if (reason == RecordingFinalizeReason.USER_STOP) {
            cameraController.stopRecording()
        } else {
            cameraController.finalizeRecording(reason)
        }
        stopRecordingTicker()
        _uiState.update {
            it.copy(isVideoRecording = false, recordingElapsedMs = 0L)
        }
        return result
    }

    private suspend fun handleUnexpectedCameraLoss() {
        if (!isGeminiLiveSessionActive()) return
        if (_uiState.value.isCameraReleased && !galleryVideoRecorder.isRecording) return
        glassesManager.liveRecordingEnabled = false
        val recordingResult = if (galleryVideoRecorder.isRecording) {
            cameraController.onUnexpectedCameraLoss()
        } else {
            null
        }
        stopRecordingTicker()
        glassesManager.sendVideoToGeminiEnabled = false
        _uiState.update {
            it.copy(
                isVideoToGeminiEnabled = false,
                isCameraReleased = true,
                isVideoRecording = false,
                recordingElapsedMs = 0L,
                bannerMessage = recordingResult?.message
                    ?: "Glasses camera disconnected unexpectedly. Voice conversation stays active.",
            )
        }
        appendSystemNote(
            recordingResult?.message
                ?: "Glasses camera disconnected unexpectedly. Voice conversation stays active.",
        )
    }

    private fun startRecordingTicker() {
        recordingTickerJob?.cancel()
        recordingTickerJob = viewModelScope.launch {
            while (galleryVideoRecorder.isRecording) {
                _uiState.update { it.copy(recordingElapsedMs = galleryVideoRecorder.elapsedMs) }
                delay(500L)
            }
        }
    }

    private fun stopRecordingTicker() {
        recordingTickerJob?.cancel()
        recordingTickerJob = null
    }

    companion object {
        private const val TAG = "MainViewModel"
    }
}
