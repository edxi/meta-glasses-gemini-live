package com.metagemini.live.adapter

import com.metagemini.live.gemini.GeminiLiveClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList

internal class RecordingBackendAdapter(
    override val backendId: BackendId,
    override val displayName: String,
    override val implemented: Boolean = true,
    override val capabilities: BackendCapabilities = BackendCapabilities.GEMINI_LIVE_DEFAULT,
    private val readyOnConnect: Boolean = true,
) : AiBackendAdapter {
    private val _events = MutableSharedFlow<AdapterEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<AdapterEvent> = _events.asSharedFlow()

    private val _connectionState = MutableStateFlow(AdapterConnectionState.DISCONNECTED)
    override val connectionState: StateFlow<AdapterConnectionState> = _connectionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _stats = MutableStateFlow(AdapterStreamStats())
    override val stats: StateFlow<AdapterStreamStats> = _stats.asStateFlow()

    var connected = false
        private set
    var disconnected = false
        private set
    var released = false
        private set
    var lastApiKey: String = ""
        private set
    var lastPrompt: String = ""
        private set
    var videoFrames = 0
        private set
    var audioChunks = 0
        private set
    var toolResults = 0
        private set
    var contextSummary: String = ""
    var connectCount = 0
        private set
    var disconnectCount = 0
        private set

    override val isReady: Boolean
        get() = _connectionState.value == AdapterConnectionState.READY

    fun markReady() {
        _connectionState.value = AdapterConnectionState.READY
        _events.tryEmit(AdapterEvent.StateChanged(AdapterConnectionState.READY))
    }

    fun emit(event: AdapterEvent) {
        _events.tryEmit(event)
    }

    override suspend fun connect(credentials: BackendCredentials) {
        connectCount++
        connected = true
        disconnected = false
        lastApiKey = credentials.apiKey
        if (readyOnConnect) {
            markReady()
        } else {
            _connectionState.value = AdapterConnectionState.CONFIGURING
            _events.tryEmit(AdapterEvent.StateChanged(AdapterConnectionState.CONFIGURING))
        }
    }

    override suspend fun disconnect() {
        disconnectCount++
        disconnected = true
        connected = false
        _connectionState.value = AdapterConnectionState.DISCONNECTED
        _events.tryEmit(AdapterEvent.StateChanged(AdapterConnectionState.DISCONNECTED))
    }

    override fun pushVideoFrame(frame: VideoFramePayload): Boolean {
        videoFrames++
        return true
    }

    override fun pushAudioChunk(chunk: AudioChunkPayload): Boolean {
        audioChunks++
        return capabilities.supportsAudio
    }

    override fun sendTextPrompt(text: String): Boolean {
        lastPrompt = text
        return isReady
    }

    override suspend fun exportContextSummary(): SessionContext {
        return SessionContext(backendId = backendId, summary = contextSummary)
    }

    override fun submitToolResult(result: ToolResult): Boolean {
        toolResults++
        return true
    }

    override fun sendAudioStreamEnd(): Boolean = true

    override fun release() {
        released = true
        connected = false
        _connectionState.value = AdapterConnectionState.DISCONNECTED
    }
}

internal class FakeDatSession {
    var streaming: Boolean = false
        private set
    var startCount: Int = 0
        private set
    var stopCount: Int = 0
        private set

    fun start() {
        startCount++
        streaming = true
    }

    fun stop() {
        stopCount++
        streaming = false
    }
}

internal class InMemoryCredentialStore {
    private val secrets = mutableMapOf<BackendId, String>()
    val requested = CopyOnWriteArrayList<BackendId>()

    fun put(backendId: BackendId, apiKey: String) {
        secrets[backendId] = apiKey
    }

    fun reader(): SessionRouter.CredentialReader {
        return SessionRouter.CredentialReader { backendId ->
            requested += backendId
            BackendCredentials(apiKey = secrets[backendId].orEmpty())
        }
    }
}

internal fun newTestScope(): CoroutineScope {
    return CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
}

internal suspend fun waitUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean) {
    withTimeout(timeoutMs) {
        while (!condition()) {
            delay(15)
        }
    }
}

internal fun injectGeminiJson(adapter: GeminiLiveAdapter, json: String) {
    val clientField = GeminiLiveAdapter::class.java.getDeclaredField("client")
    clientField.isAccessible = true
    val client = clientField.get(adapter) as GeminiLiveClient
    val handle = GeminiLiveClient::class.java.getDeclaredMethod(
        "handleIncomingJson",
        String::class.java,
    )
    handle.isAccessible = true
    handle.invoke(client, json)
}

internal fun geminiReconnectThreads(): List<Thread> {
    return Thread.getAllStackTraces().keys.filter { thread ->
        thread.name == "GeminiReconnect" && thread.isAlive
    }
}

internal fun geminiReconnectThreadCount(): Int = geminiReconnectThreads().size
