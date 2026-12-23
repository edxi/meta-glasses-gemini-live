package com.metagemini.live.adapter

import com.metagemini.live.gemini.GeminiConnectionState
import com.metagemini.live.gemini.GeminiLiveClient
import com.metagemini.live.gemini.GeminiLiveConfig
import com.metagemini.live.gemini.GeminiLiveProtocol
import com.metagemini.live.gemini.GeminiServerEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.ArrayDeque

/**
 * First concrete [AiBackendAdapter]: wraps the existing Gemini Live WebSocket
 * client and maps vendor events onto the unified [AdapterEvent] stream.
 */
class GeminiLiveAdapter(
    initialConfig: GeminiLiveConfig = GeminiLiveConfig(),
    buildSocketUrl: (apiKey: String) -> String = { apiKey ->
        GeminiLiveProtocol.buildWebSocketUrl(apiKey)
    },
) : AiBackendAdapter {

    override val backendId: BackendId = BackendId.GEMINI_LIVE
    override val displayName: String = "Gemini Live"
    override val implemented: Boolean = true

    @Volatile
    private var geminiConfig: GeminiLiveConfig = initialConfig

    override val capabilities: BackendCapabilities
        get() = capabilitiesFrom(geminiConfig)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _events = MutableSharedFlow<AdapterEvent>(extraBufferCapacity = 256)
    override val events: SharedFlow<AdapterEvent> = _events.asSharedFlow()

    private val _connectionState = MutableStateFlow(AdapterConnectionState.DISCONNECTED)
    override val connectionState: StateFlow<AdapterConnectionState> = _connectionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _stats = MutableStateFlow(AdapterStreamStats())
    override val stats: StateFlow<AdapterStreamStats> = _stats.asStateFlow()

    private val transcriptLock = Any()
    private val recentTranscript = ArrayDeque<String>(MAX_TRANSCRIPT_LINES)
    private val errorEmitLock = Any()
    private var lastEmittedError: String? = null

    @Volatile
    private var released = false

    private val client = GeminiLiveClient(
        onAudioOutputPcm24k = { pcm24k ->
            emit(AdapterEvent.AudioChunk(pcm = pcm24k, sampleRateHz = 24_000))
        },
        onInterrupted = {
            emit(AdapterEvent.Interrupted)
        },
        buildSocketUrl = buildSocketUrl,
    )

    private var collectJobs: List<Job> = emptyList()

    init {
        collectJobs = listOf(
            scope.launch {
                client.connectionState.collect { state ->
                    val mapped = mapState(state)
                    _connectionState.value = mapped
                    emit(AdapterEvent.StateChanged(mapped))
                    if (mapped == AdapterConnectionState.ERROR) {
                        emitErrorIfNeeded(client.lastError.value)
                    } else if (mapped == AdapterConnectionState.READY) {
                        synchronized(errorEmitLock) { lastEmittedError = null }
                    }
                }
            },
            scope.launch {
                client.lastError.collect { error ->
                    _lastError.value = error
                    if (client.connectionState.value == GeminiConnectionState.ERROR ||
                        _connectionState.value == AdapterConnectionState.ERROR
                    ) {
                        emitErrorIfNeeded(error)
                    }
                }
            },
            scope.launch {
                client.stats.collect { stats ->
                    _stats.value = AdapterStreamStats(
                        audioChunksSent = stats.audioChunksSent,
                        videoFramesSent = stats.videoFramesSent,
                        audioChunksReceived = stats.audioChunksReceived,
                    )
                }
            },
            scope.launch {
                client.events.collect { event -> mapServerEvent(event) }
            },
        )
    }

    fun applyConfig(config: GeminiLiveConfig) {
        geminiConfig = config
    }

    fun currentConfig(): GeminiLiveConfig = geminiConfig

    override val isReady: Boolean
        get() = client.isReady

    override suspend fun connect(credentials: BackendCredentials) {
        val key = credentials.apiKey.trim().ifBlank { geminiConfig.apiKey.trim() }
        val config = geminiConfig.copy(apiKey = key)
        geminiConfig = config
        client.connect(config)
    }

    override suspend fun disconnect() {
        client.disconnect()
    }

    override fun pushVideoFrame(frame: VideoFramePayload): Boolean {
        if (frame.jpegBytes.isEmpty()) return false
        return client.sendVideoFrameJpeg(frame.jpegBytes)
    }

    override fun pushAudioChunk(chunk: AudioChunkPayload): Boolean {
        if (chunk.pcm16le.isEmpty()) return false
        return client.sendAudioChunk(chunk.pcm16le)
    }

    override fun sendTextPrompt(text: String): Boolean {
        return client.sendTextPrompt(text)
    }

    override suspend fun exportContextSummary(): SessionContext {
        val excerpt = synchronized(transcriptLock) {
            recentTranscript.joinToString(separator = "\n")
        }
        return SessionContext(
            backendId = backendId,
            summary = excerpt,
            transcriptExcerpt = excerpt,
        )
    }

    override fun submitToolResult(result: ToolResult): Boolean {
        return client.sendToolResponse(
            callId = result.callId,
            toolName = result.toolName,
            status = result.status,
            message = result.message,
        )
    }

    override fun sendAudioStreamEnd(): Boolean = client.sendAudioStreamEnd()

    override fun release() {
        released = true
        collectJobs.forEach { it.cancel() }
        collectJobs = emptyList()
        client.release()
        scope.cancel()
    }

    private fun mapServerEvent(event: GeminiServerEvent) {
        when (event) {
            is GeminiServerEvent.InputTranscript -> {
                rememberTranscript("user", event.text, event.finished)
                emit(AdapterEvent.Transcript(TranscriptRole.USER, event.text, event.finished))
            }

            is GeminiServerEvent.OutputTranscript -> {
                rememberTranscript("assistant", event.text, event.finished)
                emit(AdapterEvent.Transcript(TranscriptRole.ASSISTANT, event.text, event.finished))
            }

            is GeminiServerEvent.ModelText -> {
                rememberTranscript("assistant", event.text, finished = false)
                emit(AdapterEvent.ModelText(event.text))
            }

            is GeminiServerEvent.ToolCallRequest -> {
                event.calls.forEach { call ->
                    emit(AdapterEvent.ToolCall(id = call.id, name = call.name, argsJson = call.argsJson))
                }
            }

            is GeminiServerEvent.Interrupted -> {
                // Playback flush is already emitted from the client callback.
            }

            is GeminiServerEvent.TurnComplete -> emit(AdapterEvent.TurnComplete)

            is GeminiServerEvent.GoAway -> emit(AdapterEvent.GoAway(event.timeLeft))

            is GeminiServerEvent.AudioOutput -> {
                // PCM playback is emitted from the client callback after Base64 decode.
            }

            is GeminiServerEvent.SetupComplete -> Unit
        }
    }

    private fun rememberTranscript(role: String, text: String, finished: Boolean) {
        if (text.isBlank()) return
        synchronized(transcriptLock) {
            if (recentTranscript.size >= MAX_TRANSCRIPT_LINES) {
                recentTranscript.removeFirst()
            }
            val suffix = if (finished) "" else "…"
            recentTranscript.addLast("$role: ${text.trim()}$suffix")
        }
    }

    private fun emitErrorIfNeeded(error: String?) {
        if (error.isNullOrBlank()) return
        synchronized(errorEmitLock) {
            if (lastEmittedError == error) return
            lastEmittedError = error
        }
        emit(AdapterEvent.Error(error))
    }

    private fun emit(event: AdapterEvent) {
        if (released) return
        _events.tryEmit(event)
    }

    companion object {
        private const val MAX_TRANSCRIPT_LINES = 24

        fun mapState(state: GeminiConnectionState): AdapterConnectionState {
            return when (state) {
                GeminiConnectionState.DISCONNECTED -> AdapterConnectionState.DISCONNECTED
                GeminiConnectionState.CONNECTING -> AdapterConnectionState.CONNECTING
                GeminiConnectionState.CONFIGURING -> AdapterConnectionState.CONFIGURING
                GeminiConnectionState.READY -> AdapterConnectionState.READY
                GeminiConnectionState.RECONNECTING -> AdapterConnectionState.RECONNECTING
                GeminiConnectionState.ERROR -> AdapterConnectionState.ERROR
            }
        }

        fun capabilitiesFrom(config: GeminiLiveConfig): BackendCapabilities {
            return BackendCapabilities(
                maxVideoFps = config.videoFps,
                maxResolutionWidth = config.maxVideoDimension,
                maxResolutionHeight = config.maxVideoDimension,
                supportsAudio = true,
                supportsToolCalling = config.enableVoiceTools,
                videoSamplingMode = VideoSamplingMode.THROTTLED_JPEG,
                jpegQuality = config.jpegQuality,
            )
        }
    }
}
