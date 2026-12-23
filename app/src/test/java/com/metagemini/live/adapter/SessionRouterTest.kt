package com.metagemini.live.adapter

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SessionRouterTest {

    private lateinit var scope: CoroutineScope
    private lateinit var registry: AdapterRegistry
    private lateinit var sampler: MediaFrameSampler
    private lateinit var gemini: FakeAdapter
    private lateinit var other: FakeAdapter
    private lateinit var router: SessionRouter

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        registry = AdapterRegistry()
        sampler = MediaFrameSampler { _, _ -> byteArrayOf(7) }
        gemini = FakeAdapter(BackendId.GEMINI_LIVE, "Gemini Live", implemented = true)
        other = FakeAdapter(BackendId.OPENAI_REALTIME, "OpenAI Realtime", implemented = true)
        registry.register(gemini)
        registry.register(other)
        registry.register(StubBackendAdapter(BackendId.GROK_BOT, "GrokBot"))
        router = SessionRouter(
            registry = registry,
            sampler = sampler,
            credentialStore = { BackendCredentials(apiKey = "test-key") },
            scope = scope,
            initialBackend = BackendId.GEMINI_LIVE,
        )
    }

    @After
    fun tearDown() {
        router.release()
        scope.cancel()
    }

    @Test
    fun `connectActive uses isolated credentials and marks ready`() = runBlocking {
        router.connectActive()
        assertTrue(gemini.connected)
        assertEquals("test-key", gemini.lastApiKey)
        assertTrue(router.isReady)
    }

    @Test
    fun `hot switch disconnects previous backend and hands off context`() = runBlocking {
        router.connectActive()
        gemini.contextSummary = "user: hello"

        val result = router.switchTo(BackendId.OPENAI_REALTIME, reconnectIfLive = true)

        assertEquals(BackendId.GEMINI_LIVE, result.previous)
        assertEquals(BackendId.OPENAI_REALTIME, result.active)
        assertTrue(gemini.disconnected)
        assertTrue(other.connected)
        assertTrue(result.handedOffContext)
        assertTrue(other.lastPrompt.contains("hello"))
        assertEquals(BackendId.OPENAI_REALTIME, router.activeBackendId.value)
    }

    @Test
    fun `switching to an unimplemented stub leaves the active backend unchanged`() = runBlocking {
        router.connectActive()
        val result = router.switchTo(BackendId.GROK_BOT, reconnectIfLive = true)
        assertEquals(BackendId.GEMINI_LIVE, result.active)
        assertFalse(result.errorMessage.isNullOrBlank())
        assertTrue(gemini.connected)
        assertFalse(gemini.disconnected)
    }

    @Test
    fun `sampled frames route only to the active adapter`() {
        gemini.markReady()
        val payload = router.sampleAndPush(
            RawGlassesFrame(i420 = ByteArray(8), width = 2, height = 2, capturedAtMs = 10L),
        )
        assertEquals(1, gemini.videoFrames)
        assertEquals(0, other.videoFrames)
        assertEquals(1, payload!!.jpegBytes.size)
    }

    private class FakeAdapter(
        override val backendId: BackendId,
        override val displayName: String,
        override val implemented: Boolean,
    ) : AiBackendAdapter {
        override val capabilities: BackendCapabilities = BackendCapabilities.GEMINI_LIVE_DEFAULT

        private val _events = MutableSharedFlow<AdapterEvent>(extraBufferCapacity = 16)
        override val events: SharedFlow<AdapterEvent> = _events.asSharedFlow()

        private val _connectionState = MutableStateFlow(AdapterConnectionState.DISCONNECTED)
        override val connectionState: StateFlow<AdapterConnectionState> = _connectionState.asStateFlow()

        private val _lastError = MutableStateFlow<String?>(null)
        override val lastError: StateFlow<String?> = _lastError.asStateFlow()

        private val _stats = MutableStateFlow(AdapterStreamStats())
        override val stats: StateFlow<AdapterStreamStats> = _stats.asStateFlow()

        var connected = false
        var disconnected = false
        var lastApiKey: String = ""
        var lastPrompt: String = ""
        var videoFrames = 0
        var contextSummary: String = ""

        override val isReady: Boolean
            get() = _connectionState.value == AdapterConnectionState.READY

        fun markReady() {
            _connectionState.value = AdapterConnectionState.READY
        }

        override suspend fun connect(credentials: BackendCredentials) {
            connected = true
            disconnected = false
            lastApiKey = credentials.apiKey
            _connectionState.value = AdapterConnectionState.READY
            _events.tryEmit(AdapterEvent.StateChanged(AdapterConnectionState.READY))
        }

        override suspend fun disconnect() {
            disconnected = true
            connected = false
            _connectionState.value = AdapterConnectionState.DISCONNECTED
        }

        override fun pushVideoFrame(frame: VideoFramePayload): Boolean {
            videoFrames++
            return true
        }

        override fun pushAudioChunk(chunk: AudioChunkPayload): Boolean = true

        override fun sendTextPrompt(text: String): Boolean {
            lastPrompt = text
            return isReady
        }

        override suspend fun exportContextSummary(): SessionContext {
            return SessionContext(backendId = backendId, summary = contextSummary)
        }

        override fun submitToolResult(result: ToolResult): Boolean = true

        override fun release() {
            disconnectBlocking()
        }

        private fun disconnectBlocking() {
            connected = false
            _connectionState.value = AdapterConnectionState.DISCONNECTED
        }
    }
}
