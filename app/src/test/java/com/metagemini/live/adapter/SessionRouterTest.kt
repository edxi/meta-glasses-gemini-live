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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay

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

    @Test
    fun `connectActive refuses an unimplemented initial backend`() = runBlocking {
        router.release()
        val stubRegistry = AdapterRegistry()
        val stub = StubBackendAdapter(BackendId.GROK_BOT, "GrokBot")
        stubRegistry.register(stub)
        val stubRouter = SessionRouter(
            registry = stubRegistry,
            sampler = MediaFrameSampler { _, _ -> byteArrayOf(1) },
            credentialStore = { BackendCredentials(apiKey = "unused") },
            scope = scope,
            initialBackend = BackendId.GROK_BOT,
        )
        try {
            stubRouter.connectActive()
            assertFalse(stubRouter.isReady)
            assertTrue(stubRouter.lastError.value!!.contains("not implemented"))
        } finally {
            stubRouter.release()
        }
    }

    @Test
    fun `disconnectActive tears down only the AI adapter`() = runBlocking {
        router.connectActive()
        router.disconnectActive()
        assertTrue(gemini.disconnected)
        assertFalse(gemini.connected)
        assertFalse(router.isReady)
    }

    @Test
    fun `switching to the already active backend is a no-op`() = runBlocking {
        router.connectActive()
        val result = router.switchTo(BackendId.GEMINI_LIVE, reconnectIfLive = true)
        assertEquals(BackendId.GEMINI_LIVE, result.active)
        assertFalse(result.handedOffContext)
        assertTrue(gemini.connected)
        assertFalse(gemini.disconnected)
        assertFalse(other.connected)
    }

    @Test
    fun `switching to an unregistered backend leaves the active adapter in place`() = runBlocking {
        router.connectActive()
        val result = router.switchTo(BackendId.QWEN_DOUBAO, reconnectIfLive = true)
        assertEquals(BackendId.GEMINI_LIVE, result.active)
        assertTrue(result.errorMessage!!.contains("No adapter registered"))
        assertTrue(gemini.connected)
        assertFalse(other.connected)
    }

    @Test
    fun `hot switch without a live session does not reconnect or hand off context`() = runBlocking {
        gemini.contextSummary = "user: hello"
        val result = router.switchTo(BackendId.OPENAI_REALTIME, reconnectIfLive = false)
        assertEquals(BackendId.OPENAI_REALTIME, result.active)
        assertFalse(result.handedOffContext)
        assertFalse(result.connected)
        assertTrue(gemini.disconnected)
        assertFalse(other.connected)
        assertEquals("", other.lastPrompt)
        assertEquals(BackendId.OPENAI_REALTIME, router.activeBackendId.value)
    }

    @Test
    fun `pending handoff is flushed once the destination becomes ready`() = runBlocking {
        router.release()
        val delayedRegistry = AdapterRegistry()
        val source = FakeAdapter(BackendId.GEMINI_LIVE, "Gemini Live", implemented = true)
        val destination = FakeAdapter(
            BackendId.OPENAI_REALTIME,
            "OpenAI Realtime",
            implemented = true,
            readyOnConnect = false,
        )
        delayedRegistry.register(source)
        delayedRegistry.register(destination)
        val delayedRouter = SessionRouter(
            registry = delayedRegistry,
            sampler = MediaFrameSampler { _, _ -> byteArrayOf(3) },
            credentialStore = { BackendCredentials(apiKey = "k") },
            scope = scope,
            initialBackend = BackendId.GEMINI_LIVE,
        )
        try {
            delayedRouter.connectActive()
            source.contextSummary = "assistant: a red mug"
            val result = delayedRouter.switchTo(BackendId.OPENAI_REALTIME, reconnectIfLive = true)
            assertFalse(result.handedOffContext)
            assertFalse(destination.isReady)
            destination.markReady()
            delayedRouter.flushPendingHandoffIfReady()
            assertTrue(destination.lastPrompt.contains("a red mug"))
        } finally {
            delayedRouter.release()
        }
    }

    @Test
    fun `audio video text and tool results go only to the active adapter after a switch`() = runBlocking {
        router.connectActive()
        router.pushAudioChunk(AudioChunkPayload(byteArrayOf(1, 2)))
        router.sendTextPrompt("look")
        router.submitToolResult(ToolResult("c1", "capture_high_res_photo", "ok", "done"))
        router.sendAudioStreamEnd()
        assertEquals(1, gemini.audioChunks)
        assertEquals("look", gemini.lastPrompt)
        assertEquals(1, gemini.toolResults)

        router.switchTo(BackendId.OPENAI_REALTIME, reconnectIfLive = true)
        other.markReady()
        router.pushAudioChunk(AudioChunkPayload(byteArrayOf(3, 4)))
        router.pushVideoFrame(
            VideoFramePayload(jpegBytes = byteArrayOf(9), width = 2, height = 2, isKeyframe = true),
        )
        router.sendTextPrompt("continue")
        assertEquals(1, gemini.audioChunks)
        assertEquals(1, other.audioChunks)
        assertEquals(1, other.videoFrames)
        assertEquals("continue", other.lastPrompt)
        assertEquals(0, gemini.videoFrames)
    }

    @Test
    fun `router multiplexes active adapter events and ignores the previous backend`() = runBlocking {
        val collected = mutableListOf<AdapterEvent>()
        val job = scope.launchCollect(router) { collected += it }
        try {
            router.connectActive()
            gemini.emit(AdapterEvent.Interrupted)
            waitUntil { collected.any { it is AdapterEvent.Interrupted } }

            router.switchTo(BackendId.OPENAI_REALTIME, reconnectIfLive = true)
            collected.clear()
            gemini.emit(AdapterEvent.ModelText("stale"))
            other.emit(AdapterEvent.ToolCall("id-9", "set_video_streaming", """{"enabled":false}"""))
            waitUntil { collected.any { it is AdapterEvent.ToolCall } }
            assertTrue(collected.none { it is AdapterEvent.ModelText && it.text == "stale" })
            val tool = collected.filterIsInstance<AdapterEvent.ToolCall>().single()
            assertEquals("set_video_streaming", tool.name)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `hot switch applies destination sampler capabilities`() = runBlocking {
        other.capabilitiesOverride = BackendCapabilities.STUB_PLACEHOLDER.copy(
            maxVideoFps = 2.0f,
            videoSamplingMode = VideoSamplingMode.ON_DEMAND_KEYFRAMES,
        )
        router.connectActive()
        router.switchTo(BackendId.OPENAI_REALTIME, reconnectIfLive = false)
        assertEquals(VideoSamplingMode.ON_DEMAND_KEYFRAMES, sampler.capabilities.videoSamplingMode)
        val frame = RawGlassesFrame(ByteArray(8), 2, 2, capturedAtMs = 50L)
        assertEquals(null, router.sampleAndPush(frame))
        sampler.requestKeyframe()
        val keyed = router.sampleAndPush(frame)
        assertTrue(keyed!!.isKeyframe)
        assertEquals(0, gemini.videoFrames)
        assertEquals(1, other.videoFrames)
    }

    @Test
    fun `release disconnects registered adapters and stops event observation`() = runBlocking {
        router.connectActive()
        router.release()
        assertTrue(gemini.released)
        assertTrue(other.released)
        gemini.emit(AdapterEvent.Interrupted)
        delay(40)
        assertEquals(AdapterConnectionState.DISCONNECTED, gemini.connectionState.value)
    }

    private class FakeAdapter(
        override val backendId: BackendId,
        override val displayName: String,
        override val implemented: Boolean,
        private val readyOnConnect: Boolean = true,
    ) : AiBackendAdapter {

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
        var audioChunks = 0
        var toolResults = 0
        var released = false
        var contextSummary: String = ""
        var capabilitiesOverride: BackendCapabilities? = null

        override val capabilities: BackendCapabilities
            get() = capabilitiesOverride ?: BackendCapabilities.GEMINI_LIVE_DEFAULT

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
            disconnected = true
            connected = false
            _connectionState.value = AdapterConnectionState.DISCONNECTED
        }

        override fun pushVideoFrame(frame: VideoFramePayload): Boolean {
            videoFrames++
            return true
        }

        override fun pushAudioChunk(chunk: AudioChunkPayload): Boolean {
            audioChunks++
            return true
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
            disconnectBlocking()
        }

        private fun disconnectBlocking() {
            connected = false
            _connectionState.value = AdapterConnectionState.DISCONNECTED
        }
    }
}

private fun CoroutineScope.launchCollect(
    router: SessionRouter,
    onEvent: (AdapterEvent) -> Unit,
): Job {
    return launch {
        router.events.collect { onEvent(it) }
    }
}
