package com.metagemini.live.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.types.RegistrationState
import com.meta.wearable.dat.mockdevice.api.camera.CameraFacing
import com.metagemini.live.adapter.AdapterConnectionState
import com.metagemini.live.adapter.AdapterEvent
import com.metagemini.live.adapter.AdapterRegistry
import com.metagemini.live.adapter.AdapterStreamStats
import com.metagemini.live.adapter.AudioChunkPayload
import com.metagemini.live.adapter.BackendCredentialStore
import com.metagemini.live.adapter.BackendCredentials
import com.metagemini.live.adapter.BackendDescriptor
import com.metagemini.live.adapter.BackendId
import com.metagemini.live.adapter.GeminiLiveAdapter
import com.metagemini.live.adapter.MediaFrameSampler
import com.metagemini.live.adapter.RawGlassesFrame
import com.metagemini.live.adapter.SessionRouter
import com.metagemini.live.adapter.StubBackendAdapter
import com.metagemini.live.adapter.ToolResult
import com.metagemini.live.adapter.TranscriptRole
import com.metagemini.live.adapter.VideoFramePayload
import com.metagemini.live.audio.AudioRouteState
import com.metagemini.live.audio.BluetoothAudioRouter
import com.metagemini.live.audio.VoiceAudioEngine
import com.metagemini.live.data.SettingsRepository
import com.metagemini.live.gemini.GeminiLiveConfig
import com.metagemini.live.gemini.GeminiLiveProtocol
import com.metagemini.live.glasses.CompressedHevcFrame
import com.metagemini.live.glasses.GlassesSessionManager
import com.metagemini.live.glasses.GlassesSessionMode
import com.metagemini.live.glasses.GlassesStreamSnapshot
import com.metagemini.live.glasses.HevcParameterSetCollector
import com.metagemini.live.glasses.HevcPreviewDecoder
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
import java.util.concurrent.atomic.AtomicLong

data class LiveUiState(
    val config: GeminiLiveConfig = GeminiLiveConfig(),
    val glasses: GlassesStreamSnapshot = GlassesStreamSnapshot(),
    val mockDevice: MockDeviceUiState = MockDeviceUiState(),
    val adapterState: AdapterConnectionState = AdapterConnectionState.DISCONNECTED,
    val adapterError: String? = null,
    val adapterStats: AdapterStreamStats = AdapterStreamStats(),
    val activeBackendId: BackendId = BackendId.GEMINI_LIVE,
    val activeBackendName: String = "Gemini Live",
    val availableBackends: List<BackendDescriptor> = emptyList(),
    val audioRoute: AudioRouteState = AudioRouteState(),
    val voiceStandby: HandsFreeTriggerState = HandsFreeTriggerState(),
    val voiceInvocation: VoiceInvocationStatus = VoiceInvocationStatus(),
    val isAudioRunning: Boolean = false,
    val isMicMuted: Boolean = false,
    val micLevel: Float = 0f,
    val isModelSpeaking: Boolean = false,
    val isVideoToGeminiEnabled: Boolean = true,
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
    val geminiState: AdapterConnectionState
        get() = adapterState

    val geminiError: String?
        get() = adapterError

    val geminiStats: AdapterStreamStats
        get() = adapterStats

    val isSessionActive: Boolean
        get() = adapterState == AdapterConnectionState.CONNECTING ||
            adapterState == AdapterConnectionState.CONFIGURING ||
            adapterState == AdapterConnectionState.READY ||
            adapterState == AdapterConnectionState.RECONNECTING ||
            glasses.isStreaming ||
            isAudioRunning ||
            meetingPreviewActive
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val credentialStore = BackendCredentialStore(application)
    private val settingsRepository = SettingsRepository(application, credentialStore)
    private val bluetoothAudioRouter = BluetoothAudioRouter(application)
    private val mockController = MockGlassesController(application)

    private val nextEntryId = AtomicLong(1L)

    private lateinit var voiceEngine: VoiceAudioEngine
    private lateinit var glassesManager: GlassesSessionManager
    private lateinit var handsFreeTrigger: HandsFreeVoiceTrigger
    private val hevcPreviewDecoder = HevcPreviewDecoder()
    private val meetingHevcCsd = HevcParameterSetCollector()
    private val meetingAvcCsd = AvcParameterSetCollector()
    private var usbStreamServer: UsbVideoStreamServer? = null
    private var usbSnapshotJob: Job? = null
    private var yuvH264Encoder: YuvH264Encoder? = null

    private val mediaFrameSampler = MediaFrameSampler()
    private val adapterRegistry = AdapterRegistry()
    private lateinit var geminiAdapter: GeminiLiveAdapter
    private lateinit var sessionRouter: SessionRouter

    private val _uiState = MutableStateFlow(
        LiveUiState(
            config = settingsRepository.loadConfig(),
            videoQuality = settingsRepository.loadGlassesVideoQuality(),
            glassesStreamFps = settingsRepository.loadGlassesStreamFps(),
            meetingVideoQuality = settingsRepository.loadMeetingVideoQuality(),
            meetingStreamFps = settingsRepository.loadMeetingStreamFps(),
            usbStream = UsbStreamSnapshot(port = settingsRepository.loadUsbStreamPort()),
            activeBackendId = settingsRepository.loadActiveBackendId(),
        ),
    )
    val uiState: StateFlow<LiveUiState> = _uiState.asStateFlow()

    val previewBitmap: StateFlow<Bitmap?>
        get() = glassesManager.previewBitmap

    init {
        geminiAdapter = GeminiLiveAdapter(settingsRepository.loadConfig())
        adapterRegistry.register(
            geminiAdapter,
            BackendDescriptor(
                id = BackendId.GEMINI_LIVE,
                displayName = "Gemini Live",
                shortLabel = "Gemini",
                implemented = true,
                capabilities = geminiAdapter.capabilities,
            ),
        )
        AdapterRegistry.upcomingDescriptors().forEach { descriptor ->
            adapterRegistry.register(
                StubBackendAdapter(
                    backendId = descriptor.id,
                    displayName = descriptor.displayName,
                    capabilities = descriptor.capabilities,
                ),
                descriptor,
            )
        }

        val persistedBackend = settingsRepository.loadActiveBackendId()
        val initialBackend = if (adapterRegistry.descriptor(persistedBackend)?.implemented == true) {
            persistedBackend
        } else {
            BackendId.GEMINI_LIVE
        }

        sessionRouter = SessionRouter(
            registry = adapterRegistry,
            sampler = mediaFrameSampler,
            credentialStore = { backendId ->
                BackendCredentials(apiKey = credentialStore.getSecret(backendId))
            },
            scope = viewModelScope,
            initialBackend = initialBackend,
        )

        voiceEngine = VoiceAudioEngine(
            onMicPcm16kChunk = { pcm16k ->
                if (sessionRouter.isReady) {
                    sessionRouter.pushAudioChunk(AudioChunkPayload(pcm16k, 16_000))
                }
            },
        )

        glassesManager = GlassesSessionManager(
            onLiveRawFrame = { i420, width, height ->
                val payload = sessionRouter.sampleAndPush(
                    RawGlassesFrame(i420 = i420, width = width, height = height),
                )
                if (payload != null) {
                    glassesManager.noteBackendFrameSent(mediaFrameSampler.lastSentFrameKb)
                }
            },
            onHdSnapshotJpeg = { jpegBytes ->
                if (sessionRouter.isReady) {
                    sessionRouter.pushVideoFrame(
                        VideoFramePayload(
                            jpegBytes = jpegBytes,
                            width = 0,
                            height = 0,
                            isKeyframe = true,
                        ),
                    )
                }
            },
            onCompressedHevcFrame = { frame -> handleMeetingHevcFrame(frame) },
            onMeetingYuvFrame = { i420, width, height, pts ->
                handleMeetingYuvFrame(i420, width, height, pts)
            },
        )

        handsFreeTrigger = HandsFreeVoiceTrigger(
            context = application,
            onCommandMatched = { action -> handleHandsFreeVoiceAction(action) },
        )

        applyConfigToManagers(_uiState.value.config)
        _uiState.update {
            it.copy(
                activeBackendId = sessionRouter.activeBackendId.value,
                activeBackendName = sessionRouter.activeDescriptor.displayName,
                availableBackends = adapterRegistry.descriptors(),
            )
        }
        wireMetaVoiceInvocations()
        observeFlows()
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
            sessionRouter.connectionState.collect { state ->
                _uiState.update { it.copy(adapterState = state) }
                if (state == AdapterConnectionState.READY) {
                    sessionRouter.flushPendingHandoffIfReady()
                    appendSystemNote(
                        "Connected to ${_uiState.value.activeBackendName} (${_uiState.value.config.model}). Start speaking!",
                    )
                }
            }
        }
        viewModelScope.launch {
            sessionRouter.lastError.collect { err ->
                _uiState.update { it.copy(adapterError = err) }
            }
        }
        viewModelScope.launch {
            sessionRouter.stats.collect { stats ->
                _uiState.update { it.copy(adapterStats = stats) }
            }
        }
        viewModelScope.launch {
            sessionRouter.activeBackendId.collect { id ->
                val descriptor = adapterRegistry.descriptor(id)
                _uiState.update {
                    it.copy(
                        activeBackendId = id,
                        activeBackendName = descriptor?.displayName ?: id.wireValue,
                    )
                }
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
            sessionRouter.events.collect { event ->
                handleAdapterEvent(event)
            }
        }
    }

    private fun handleAdapterEvent(event: AdapterEvent) {
        when (event) {
            is AdapterEvent.AudioChunk -> {
                if (event.sampleRateHz == 24_000) {
                    voiceEngine.enqueuePlaybackPcm24k(event.pcm)
                }
            }

            is AdapterEvent.Transcript -> {
                upsertTranscript(
                    role = if (event.role == TranscriptRole.USER) SpeakerRole.USER else SpeakerRole.GEMINI,
                    chunk = event.text,
                    finished = event.finished,
                )
            }

            is AdapterEvent.ModelText -> {
                upsertTranscript(
                    role = SpeakerRole.GEMINI,
                    chunk = event.text,
                    finished = false,
                )
            }

            is AdapterEvent.ToolCall -> executeVoiceToolCall(event)

            is AdapterEvent.Interrupted -> {
                voiceEngine.flushPlayback()
                finalizeOpenTranscripts()
                appendSystemNote("Interrupted — listening...")
            }

            is AdapterEvent.TurnComplete -> finalizeOpenTranscripts()

            is AdapterEvent.GoAway -> {
                appendSystemNote(
                    "AI session expiring soon (${event.timeLeft ?: "reconnect recommended"}).",
                )
            }

            is AdapterEvent.Error -> {
                if (event.message.isNotBlank()) {
                    _uiState.update { it.copy(bannerMessage = event.message) }
                }
            }

            is AdapterEvent.StateChanged -> Unit
        }
    }

    private fun executeVoiceToolCall(call: AdapterEvent.ToolCall) {
        when (call.name) {
            GeminiLiveProtocol.TOOL_CAPTURE_HIGH_RES_PHOTO -> {
                appendSystemNote("Voice command -> capturing full-resolution glasses photo...")
                glassesManager.captureHighResSnapshot { result ->
                    result.onSuccess {
                        sessionRouter.submitToolResult(
                            ToolResult(
                                callId = call.id,
                                toolName = call.name,
                                status = "ok",
                                message = "High-resolution photo captured from Meta glasses and streamed into the session.",
                            ),
                        )
                    }.onFailure { err ->
                        sessionRouter.submitToolResult(
                            ToolResult(
                                callId = call.id,
                                toolName = call.name,
                                status = "error",
                                message = err.message ?: "Camera stream is not active.",
                            ),
                        )
                    }
                }
            }

            GeminiLiveProtocol.TOOL_SET_VIDEO_STREAMING -> {
                val enabled = runCatching {
                    JSONObject(call.argsJson).optBoolean("enabled", true)
                }.getOrDefault(true)
                glassesManager.sendVideoToBackendEnabled = enabled
                mediaFrameSampler.setVideoEnabled(enabled)
                _uiState.update { it.copy(isVideoToGeminiEnabled = enabled) }
                appendSystemNote(
                    if (enabled) "Voice command -> resumed live camera video." else "Voice command -> paused camera video.",
                )
                sessionRouter.submitToolResult(
                    ToolResult(
                        callId = call.id,
                        toolName = call.name,
                        status = "ok",
                        message = if (enabled) "Camera video stream resumed." else "Camera video stream paused.",
                    ),
                )
            }

            GeminiLiveProtocol.TOOL_STOP_LIVE_SESSION -> {
                appendSystemNote("Voice command -> ending live capture session.")
                sessionRouter.submitToolResult(
                    ToolResult(
                        callId = call.id,
                        toolName = call.name,
                        status = "ok",
                        message = "Stopping live capture session now.",
                    ),
                )
                viewModelScope.launch {
                    delay(1200L)
                    stopLiveSession()
                }
            }

            else -> {
                sessionRouter.submitToolResult(
                    ToolResult(
                        callId = call.id,
                        toolName = call.name,
                        status = "error",
                        message = "Unsupported tool: ${call.name}",
                    ),
                )
            }
        }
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

    fun updateConfig(newConfig: GeminiLiveConfig) {
        settingsRepository.saveConfig(newConfig)
        geminiAdapter.applyConfig(newConfig)
        applyConfigToManagers(newConfig)
        _uiState.update { it.copy(config = newConfig, bannerMessage = "Settings saved") }
    }

    fun selectBackend(backendId: BackendId) {
        val descriptor = adapterRegistry.descriptor(backendId)
        if (descriptor == null) {
            _uiState.update { it.copy(bannerMessage = "Unknown AI backend.") }
            return
        }
        if (!descriptor.implemented) {
            _uiState.update {
                it.copy(bannerMessage = "${descriptor.displayName} is coming soon. Gemini Live stays active.")
            }
            return
        }
        if (backendId == _uiState.value.activeBackendId) return

        val liveAiSession = _uiState.value.adapterState == AdapterConnectionState.READY ||
            _uiState.value.adapterState == AdapterConnectionState.CONNECTING ||
            _uiState.value.adapterState == AdapterConnectionState.CONFIGURING ||
            _uiState.value.adapterState == AdapterConnectionState.RECONNECTING

        viewModelScope.launch {
            val result = sessionRouter.switchTo(backendId, reconnectIfLive = liveAiSession)
            if (result.errorMessage != null) {
                _uiState.update { it.copy(bannerMessage = result.errorMessage) }
                return@launch
            }
            settingsRepository.saveActiveBackendId(result.active)
            mediaFrameSampler.applyCapabilities(sessionRouter.currentAdapter().capabilities)
            appendSystemNote("Switched AI backend to ${descriptor.displayName}. Glasses camera stays live.")
        }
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
        glassesManager.previewJpegQuality = config.jpegQuality
        geminiAdapter.applyConfig(config)
        mediaFrameSampler.applyCapabilities(sessionRouter.currentAdapter().capabilities)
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
            bluetoothAudioRouter.startVoiceRouting()
            if (_uiState.value.isSessionActive) {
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
        glassesManager.sendVideoToBackendEnabled = false
        mediaFrameSampler.setVideoEnabled(false)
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
            glassesManager.startStreaming()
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
        glassesManager.sendVideoToBackendEnabled = true
        mediaFrameSampler.setVideoEnabled(true)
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

        handsFreeTrigger.pauseForActiveSession()

        _uiState.update { it.copy(bannerMessage = null) }
        glassesManager.clearError()
        glassesManager.sessionMode = GlassesSessionMode.GEMINI_LIVE
        glassesManager.compressVideo = false
        glassesManager.sendVideoToBackendEnabled = true
        mediaFrameSampler.setVideoEnabled(true)
        glassesManager.videoQuality = _uiState.value.videoQuality
        glassesManager.streamFrameRate = _uiState.value.glassesStreamFps
        geminiAdapter.applyConfig(state.config)
        mediaFrameSampler.applyCapabilities(sessionRouter.currentAdapter().capabilities)

        LiveSessionService.start(getApplication())
        bluetoothAudioRouter.startVoiceRouting()

        val isRegistered = state.glasses.registrationState == RegistrationState.REGISTERED ||
            state.mockDevice.isPaired
        if (isRegistered) {
            glassesManager.startStreaming()
        } else {
            appendSystemNote("Meta glasses not registered yet — starting voice-only Gemini session. Open Glasses menu to connect or enable Mock Mode.")
        }

        viewModelScope.launch {
            sessionRouter.connectActive()
        }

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
        voiceEngine.stop()
        viewModelScope.launch {
            sessionRouter.disconnectActive()
        }
        glassesManager.stopStreaming()
        finalizeOpenTranscripts()
        appendSystemNote("Live session stopped.")

        if (_uiState.value.voiceStandby.isEnabled) {
            handsFreeTrigger.resumeAfterSessionIfEnabled()
        } else {
            bluetoothAudioRouter.stopVoiceRouting()
        }
    }

    fun toggleMute() {
        val nextMuted = !_uiState.value.isMicMuted
        voiceEngine.setMuted(nextMuted)
        if (nextMuted && sessionRouter.isReady) {
            sessionRouter.sendAudioStreamEnd()
        }
    }

    fun toggleVideoToGemini() {
        val next = !_uiState.value.isVideoToGeminiEnabled
        glassesManager.sendVideoToBackendEnabled = next
        mediaFrameSampler.setVideoEnabled(next)
        _uiState.update { it.copy(isVideoToGeminiEnabled = next) }
        appendSystemNote(
            if (next) "Live glasses video resumed to ${_uiState.value.activeBackendName}." else "Video paused to ${_uiState.value.activeBackendName} (audio only).",
        )
    }

    fun sendTextPrompt(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (!sessionRouter.isReady) {
            _uiState.update { it.copy(bannerMessage = "Start a Live Session before sending prompts.") }
            return
        }
        val sent = sessionRouter.sendTextPrompt(trimmed)
        if (sent) {
            upsertTranscript(SpeakerRole.USER, trimmed, finished = true)
        }
    }

    fun captureAndAskAboutView() {
        glassesManager.captureHighResSnapshot { result ->
            result.onSuccess {
                _uiState.update { it.copy(bannerMessage = "HD snapshot sent to ${_uiState.value.activeBackendName}") }
                if (sessionRouter.isReady) {
                    sessionRouter.sendTextPrompt("Describe what I'm looking at in this high-resolution snapshot.")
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

    override fun onCleared() {
        super.onCleared()
        stopUsbStream()
        hevcPreviewDecoder.stop()
        LiveSessionService.stop(getApplication())
        VoiceInvocationCoordinator.onLaunchAppRequested = null
        handsFreeTrigger.release()
        voiceEngine.release()
        sessionRouter.release()
        glassesManager.release()
        bluetoothAudioRouter.stopVoiceRouting()
        mockController.disableMockMode()
    }
}
