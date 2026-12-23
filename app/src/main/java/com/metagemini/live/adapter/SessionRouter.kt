package com.metagemini.live.adapter

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class HotSwitchResult(
    val previous: BackendId,
    val active: BackendId,
    val handedOffContext: Boolean,
    val connected: Boolean,
    val errorMessage: String? = null,
)

/**
 * Routes media and tool traffic to the active adapter. Hot-switching disconnects
 * only the AI backend: the caller must leave the DAT DeviceSession, camera stream,
 * and USB HEVC server running.
 */
class SessionRouter(
    private val registry: AdapterRegistry,
    private val sampler: MediaFrameSampler,
    private val credentialStore: CredentialReader,
    private val scope: CoroutineScope,
    initialBackend: BackendId = BackendId.GEMINI_LIVE,
) {
    fun interface CredentialReader {
        fun credentialsFor(backendId: BackendId): BackendCredentials
    }

    private val mutex = Mutex()

    private val _activeBackendId = MutableStateFlow(initialBackend)
    val activeBackendId: StateFlow<BackendId> = _activeBackendId.asStateFlow()

    private val _events = MutableSharedFlow<AdapterEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<AdapterEvent> = _events.asSharedFlow()

    private val _connectionState = MutableStateFlow(AdapterConnectionState.DISCONNECTED)
    val connectionState: StateFlow<AdapterConnectionState> = _connectionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _stats = MutableStateFlow(AdapterStreamStats())
    val stats: StateFlow<AdapterStreamStats> = _stats.asStateFlow()

    @Volatile
    private var activeAdapter: AiBackendAdapter = registry.require(initialBackend)

    private var observeJobs: List<Job> = emptyList()

    val isReady: Boolean
        get() = activeAdapter.isReady

    val activeDescriptor: BackendDescriptor
        get() = registry.descriptor(activeAdapter.backendId)
            ?: AdapterRegistry.defaultDescriptor(activeAdapter)

    init {
        sampler.applyCapabilities(activeAdapter.capabilities)
        observeActiveAdapter()
    }

    fun currentAdapter(): AiBackendAdapter = activeAdapter

    suspend fun connectActive() {
        mutex.withLock {
            val adapter = activeAdapter
            if (!adapter.implemented) {
                val message = "${adapter.displayName} is not implemented yet."
                _lastError.value = message
                _events.tryEmit(AdapterEvent.Error(message))
                return
            }
            adapter.connect(credentialStore.credentialsFor(adapter.backendId))
        }
    }

    suspend fun disconnectActive() {
        mutex.withLock {
            activeAdapter.disconnect()
        }
    }

    /**
     * Swap the AI backend without touching glasses capture or USB streaming.
     * When [reconnectIfLive] is true, the destination adapter is connected and
     * the previous session summary is injected as a text prompt.
     */
    suspend fun switchTo(
        target: BackendId,
        reconnectIfLive: Boolean,
    ): HotSwitchResult {
        return mutex.withLock {
            val previous = activeAdapter
            if (target == previous.backendId) {
                return@withLock HotSwitchResult(
                    previous = previous.backendId,
                    active = previous.backendId,
                    handedOffContext = false,
                    connected = previous.isReady,
                )
            }

            val next = registry.get(target)
            if (next == null) {
                val message = "No adapter registered for ${target.wireValue}"
                return@withLock HotSwitchResult(
                    previous = previous.backendId,
                    active = previous.backendId,
                    handedOffContext = false,
                    connected = previous.isReady,
                    errorMessage = message,
                )
            }

            if (!next.implemented) {
                val message = "${next.displayName} is registered but not implemented yet."
                _events.tryEmit(AdapterEvent.Error(message))
                return@withLock HotSwitchResult(
                    previous = previous.backendId,
                    active = previous.backendId,
                    handedOffContext = false,
                    connected = previous.isReady,
                    errorMessage = message,
                )
            }

            val context = if (reconnectIfLive) {
                runCatching { previous.exportContextSummary() }.getOrNull()
            } else {
                null
            }

            previous.disconnect()
            activeAdapter = next
            _activeBackendId.value = next.backendId
            sampler.applyCapabilities(next.capabilities)
            observeActiveAdapter()

            var connected = false
            var handedOff = false
            var error: String? = null
            if (reconnectIfLive) {
                next.connect(credentialStore.credentialsFor(next.backendId))
                connected = next.isReady ||
                    next.connectionState.value == AdapterConnectionState.CONNECTING ||
                    next.connectionState.value == AdapterConnectionState.CONFIGURING ||
                    next.connectionState.value == AdapterConnectionState.READY
                val prompt = context?.asHandoffPrompt().orEmpty()
                if (prompt.isNotBlank()) {
                    // Destination may still be configuring; send after a short wait is the
                    // caller's job if the socket is not READY yet. Try immediately first.
                    handedOff = next.sendTextPrompt(prompt)
                    if (!handedOff) {
                        pendingHandoffPrompt = prompt
                    }
                }
            }

            Log.i(TAG, "Hot-switched backend ${previous.backendId} -> ${next.backendId} live=$reconnectIfLive")
            HotSwitchResult(
                previous = previous.backendId,
                active = next.backendId,
                handedOffContext = handedOff,
                connected = connected,
                errorMessage = error,
            )
        }
    }

    @Volatile
    private var pendingHandoffPrompt: String? = null

    fun flushPendingHandoffIfReady() {
        val prompt = pendingHandoffPrompt ?: return
        if (!activeAdapter.isReady) return
        if (activeAdapter.sendTextPrompt(prompt)) {
            pendingHandoffPrompt = null
        }
    }

    fun pushVideoFrame(frame: VideoFramePayload): Boolean = activeAdapter.pushVideoFrame(frame)

    fun pushAudioChunk(chunk: AudioChunkPayload): Boolean {
        if (!activeAdapter.capabilities.supportsAudio) return false
        return activeAdapter.pushAudioChunk(chunk)
    }

    fun sendTextPrompt(text: String): Boolean = activeAdapter.sendTextPrompt(text)

    fun submitToolResult(result: ToolResult): Boolean = activeAdapter.submitToolResult(result)

    fun sendAudioStreamEnd(): Boolean = activeAdapter.sendAudioStreamEnd()

    fun sampleAndPush(frame: RawGlassesFrame): VideoFramePayload? {
        val payload = sampler.sample(frame) ?: return null
        pushVideoFrame(payload)
        return payload
    }

    fun release() {
        observeJobs.forEach { it.cancel() }
        observeJobs = emptyList()
        registry.releaseAll()
    }

    private fun observeActiveAdapter() {
        observeJobs.forEach { it.cancel() }
        val adapter = activeAdapter
        observeJobs = listOf(
            scope.launch {
                adapter.events.collect { event ->
                    _events.tryEmit(event)
                    if (event is AdapterEvent.StateChanged && event.state == AdapterConnectionState.READY) {
                        flushPendingHandoffIfReady()
                    }
                }
            },
            scope.launch {
                adapter.connectionState.collect { state ->
                    _connectionState.value = state
                }
            },
            scope.launch {
                adapter.lastError.collect { error ->
                    _lastError.value = error
                }
            },
            scope.launch {
                adapter.stats.collect { stats ->
                    _stats.value = stats
                }
            },
        )
    }

    companion object {
        private const val TAG = "SessionRouter"
    }
}
