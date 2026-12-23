package com.metagemini.live.adapter

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Registry placeholder for backends that are not implemented yet. Connect fails
 * with a clear error so Settings can list the backend without pretending it works.
 */
class StubBackendAdapter(
    override val backendId: BackendId,
    override val displayName: String,
    override val capabilities: BackendCapabilities = BackendCapabilities.STUB_PLACEHOLDER,
) : AiBackendAdapter {

    override val implemented: Boolean = false

    private val _events = MutableSharedFlow<AdapterEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<AdapterEvent> = _events.asSharedFlow()

    private val _connectionState = MutableStateFlow(AdapterConnectionState.DISCONNECTED)
    override val connectionState: StateFlow<AdapterConnectionState> = _connectionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _stats = MutableStateFlow(AdapterStreamStats())
    override val stats: StateFlow<AdapterStreamStats> = _stats.asStateFlow()

    override suspend fun connect(credentials: BackendCredentials) {
        val message = "$displayName is registered but not implemented yet. Stay on Gemini Live."
        _lastError.value = message
        _connectionState.value = AdapterConnectionState.ERROR
        _events.tryEmit(AdapterEvent.Error(message))
        _events.tryEmit(AdapterEvent.StateChanged(AdapterConnectionState.ERROR))
    }

    override suspend fun disconnect() {
        _connectionState.value = AdapterConnectionState.DISCONNECTED
        _lastError.value = null
        _events.tryEmit(AdapterEvent.StateChanged(AdapterConnectionState.DISCONNECTED))
    }

    override fun pushVideoFrame(frame: VideoFramePayload): Boolean = false

    override fun pushAudioChunk(chunk: AudioChunkPayload): Boolean = false

    override fun sendTextPrompt(text: String): Boolean = false

    override suspend fun exportContextSummary(): SessionContext {
        return SessionContext(backendId = backendId, summary = "")
    }

    override fun submitToolResult(result: ToolResult): Boolean = false

    override fun release() {
        _connectionState.value = AdapterConnectionState.DISCONNECTED
    }
}
