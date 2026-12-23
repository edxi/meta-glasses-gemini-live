package com.metagemini.live.adapter

import com.metagemini.live.gemini.GeminiConnectionState
import com.metagemini.live.gemini.GeminiLiveConfig
import com.metagemini.live.gemini.GeminiLiveProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class GeminiLiveAdapterTest {

    private lateinit var scope: CoroutineScope
    private val collected = CopyOnWriteArrayList<AdapterEvent>()
    private var collectJob: kotlinx.coroutines.Job? = null

    @Before
    fun setUp() {
        scope = newTestScope()
        collected.clear()
    }

    @After
    fun tearDown() {
        collectJob?.cancel()
        scope.cancel()
    }

    @Test
    fun `mapState covers every Gemini connection state`() {
        assertEquals(AdapterConnectionState.DISCONNECTED, GeminiLiveAdapter.mapState(GeminiConnectionState.DISCONNECTED))
        assertEquals(AdapterConnectionState.CONNECTING, GeminiLiveAdapter.mapState(GeminiConnectionState.CONNECTING))
        assertEquals(AdapterConnectionState.CONFIGURING, GeminiLiveAdapter.mapState(GeminiConnectionState.CONFIGURING))
        assertEquals(AdapterConnectionState.READY, GeminiLiveAdapter.mapState(GeminiConnectionState.READY))
        assertEquals(AdapterConnectionState.RECONNECTING, GeminiLiveAdapter.mapState(GeminiConnectionState.RECONNECTING))
        assertEquals(AdapterConnectionState.ERROR, GeminiLiveAdapter.mapState(GeminiConnectionState.ERROR))
    }

    @Test
    fun `capabilities follow Gemini Live config`() {
        val caps = GeminiLiveAdapter.capabilitiesFrom(
            GeminiLiveConfig(videoFps = 2.0f, jpegQuality = 80, maxVideoDimension = 640, enableVoiceTools = false),
        )
        assertEquals(2.0f, caps.maxVideoFps)
        assertEquals(80, caps.jpegQuality)
        assertEquals(640, caps.maxVideoDimension)
        assertFalse(caps.supportsToolCalling)
        assertTrue(caps.supportsAudio)
        assertEquals(VideoSamplingMode.THROTTLED_JPEG, caps.videoSamplingMode)
        assertEquals(500L, caps.minFrameIntervalMs)
    }

    @Test
    fun `blank api key maps to error event and error state`() = runBlocking {
        val adapter = GeminiLiveAdapter()
        collect(adapter)
        try {
            adapter.connect(BackendCredentials(apiKey = "  "))
            waitUntil { adapter.connectionState.value == AdapterConnectionState.ERROR }
            waitUntil { collected.any { it is AdapterEvent.Error } }
            assertTrue(adapter.lastError.value!!.contains("API key"))
            assertEquals(1, collected.filterIsInstance<AdapterEvent.Error>().size)
            assertFalse(adapter.isReady)
        } finally {
            adapter.release()
        }
    }

    @Test
    fun `protocol mapping emits transcripts model text tools turn complete and goAway`() = runBlocking {
        val adapter = GeminiLiveAdapter()
        collect(adapter)
        try {
            injectGeminiJson(adapter, """{"setupComplete":{}}""")
            waitUntil { adapter.isReady }

            injectGeminiJson(
                adapter,
                """
                {
                  "serverContent": {
                    "inputTranscription": { "text": "What is this?", "finished": true },
                    "outputTranscription": { "text": "A mug.", "finished": false },
                    "modelTurn": { "parts": [ { "text": "Looks ceramic." } ] },
                    "turnComplete": true
                  }
                }
                """.trimIndent(),
            )
            injectGeminiJson(
                adapter,
                """{"toolCall":{"functionCalls":[{"id":"call-7","name":"capture_high_res_photo","args":{}}]}}""",
            )
            injectGeminiJson(adapter, """{"goAway":{"timeLeft":"12s"}}""")

            waitUntil { collected.any { it is AdapterEvent.GoAway } }
            assertTrue(collected.contains(AdapterEvent.Transcript(TranscriptRole.USER, "What is this?", true)))
            assertTrue(collected.contains(AdapterEvent.Transcript(TranscriptRole.ASSISTANT, "A mug.", false)))
            assertTrue(collected.contains(AdapterEvent.ModelText("Looks ceramic.")))
            assertTrue(collected.contains(AdapterEvent.TurnComplete))
            val tool = collected.filterIsInstance<AdapterEvent.ToolCall>().single()
            assertEquals("call-7", tool.id)
            assertEquals(GeminiLiveProtocol.TOOL_CAPTURE_HIGH_RES_PHOTO, tool.name)
            assertEquals(AdapterEvent.GoAway("12s"), collected.filterIsInstance<AdapterEvent.GoAway>().single())

            val summary = adapter.exportContextSummary()
            assertTrue(summary.summary.contains("What is this?"))
            assertTrue(summary.asHandoffPrompt().contains("A mug."))
        } finally {
            adapter.release()
        }
    }

    @Test
    fun `barge-in interrupted server content emits Interrupted once`() = runBlocking {
        val adapter = GeminiLiveAdapter()
        collect(adapter)
        try {
            injectGeminiJson(adapter, """{"setupComplete":{}}""")
            waitUntil { adapter.isReady }
            injectGeminiJson(adapter, """{"serverContent":{"interrupted":true}}""")
            waitUntil { collected.any { it is AdapterEvent.Interrupted } }
            assertEquals(1, collected.count { it is AdapterEvent.Interrupted })
        } finally {
            adapter.release()
        }
    }

    @Test
    fun `media and tool APIs refuse traffic before setup completes`() = runBlocking {
        val adapter = GeminiLiveAdapter()
        try {
            assertFalse(adapter.pushAudioChunk(AudioChunkPayload(byteArrayOf(1, 2, 3))))
            assertFalse(adapter.pushVideoFrame(VideoFramePayload(byteArrayOf(9), 2, 2)))
            assertFalse(adapter.pushVideoFrame(VideoFramePayload(ByteArray(0), 2, 2)))
            assertFalse(adapter.sendTextPrompt("hello"))
            assertFalse(
                adapter.submitToolResult(
                    ToolResult("c1", GeminiLiveProtocol.TOOL_SET_VIDEO_STREAMING, "ok", "paused"),
                ),
            )
            adapter.disconnect()
            assertEquals(AdapterConnectionState.DISCONNECTED, adapter.connectionState.value)
        } finally {
            adapter.release()
        }
    }

    @Test
    fun `websocket handshake maps setup tool calls barge-in and tool results`() {
        val server = MockWebServer()
        val received = CopyOnWriteArrayList<String>()
        val setupSeen = CountDownLatch(1)
        val toolResponseSeen = CountDownLatch(1)
        val textSeen = CountDownLatch(1)
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        received += text
                        val json = JSONObject(text)
                        if (json.has("setup")) {
                            setupSeen.countDown()
                            webSocket.send("""{"setupComplete":{}}""")
                            webSocket.send(
                                """{"toolCall":{"functionCalls":[{"id":"call-1","name":"set_video_streaming","args":{"enabled":false}}]}}""",
                            )
                            webSocket.send("""{"serverContent":{"interrupted":true}}""")
                        }
                        if (json.has("toolResponse")) {
                            toolResponseSeen.countDown()
                        }
                        if (json.optJSONObject("realtimeInput")?.has("text") == true) {
                            textSeen.countDown()
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                    }
                },
            ),
        )
        server.start()
        val adapter = GeminiLiveAdapter(
            initialConfig = GeminiLiveConfig(apiKey = "test-key"),
            buildSocketUrl = { _ -> server.url("/gemini").toString() },
        )
        collect(adapter)
        try {
            runBlocking {
                adapter.connect(BackendCredentials(apiKey = "test-key"))
                assertTrue(setupSeen.await(5, TimeUnit.SECONDS))
                waitUntil { adapter.isReady }
                waitUntil { collected.any { it is AdapterEvent.ToolCall } }
                waitUntil { collected.any { it is AdapterEvent.Interrupted } }
                assertTrue(adapter.sendTextPrompt("Continue this live glasses conversation."))
                assertTrue(textSeen.await(5, TimeUnit.SECONDS))
                assertTrue(
                    adapter.submitToolResult(
                        ToolResult("call-1", "set_video_streaming", "ok", "Camera video stream paused."),
                    ),
                )
                assertTrue(toolResponseSeen.await(5, TimeUnit.SECONDS))
            }
            val tool = collected.filterIsInstance<AdapterEvent.ToolCall>().first()
            assertEquals("set_video_streaming", tool.name)
            assertTrue(received.any { it.contains("setup") })
            runBlocking {
                adapter.disconnect()
                waitUntil { adapter.connectionState.value == AdapterConnectionState.DISCONNECTED }
            }
        } finally {
            adapter.release()
            runCatching { server.close() }
        }
    }

    @Test
    fun `http 401 is treated as a non retryable error`() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized"))
        server.start()
        val adapter = GeminiLiveAdapter(
            buildSocketUrl = { _ -> server.url("/gemini").toString() },
        )
        collect(adapter)
        try {
            runBlocking {
                adapter.connect(BackendCredentials(apiKey = "bad-key"))
                waitUntil(5_000) { adapter.connectionState.value == AdapterConnectionState.ERROR }
                waitUntil(5_000) { collected.any { it is AdapterEvent.Error } }
            }
            assertTrue(adapter.lastError.value!!.contains("401") || adapter.lastError.value!!.contains("failed"))
            assertEquals(1, collected.filterIsInstance<AdapterEvent.Error>().size)
        } finally {
            adapter.release()
            runCatching { server.close() }
        }
    }

    @Test
    fun `unexpected socket drop reconnects and returns to ready`() {
        val server = MockWebServer()
        val connections = AtomicInteger()
        val firstReady = CountDownLatch(1)
        val secondReady = CountDownLatch(1)
        val liveSocket = AtomicReference<WebSocket>()
        repeat(2) {
            server.enqueue(
                MockResponse().withWebSocketUpgrade(
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            connections.incrementAndGet()
                            liveSocket.set(webSocket)
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            if (JSONObject(text).has("setup")) {
                                webSocket.send("""{"setupComplete":{}}""")
                                if (connections.get() == 1) {
                                    firstReady.countDown()
                                } else {
                                    secondReady.countDown()
                                }
                            }
                        }
                    },
                ),
            )
        }
        server.start()
        val adapter = GeminiLiveAdapter(
            buildSocketUrl = { _ -> server.url("/gemini").toString() },
        )
        collect(adapter)
        try {
            runBlocking {
                adapter.connect(BackendCredentials(apiKey = "recover-key"))
                assertTrue(firstReady.await(5, TimeUnit.SECONDS))
                waitUntil { adapter.isReady }
            }
            liveSocket.get().close(1011, "server drop")
            runBlocking {
                waitUntil(5_000) {
                    adapter.connectionState.value == AdapterConnectionState.RECONNECTING ||
                        adapter.connectionState.value == AdapterConnectionState.CONNECTING ||
                        adapter.connectionState.value == AdapterConnectionState.CONFIGURING
                }
                assertTrue(secondReady.await(8, TimeUnit.SECONDS))
                waitUntil(5_000) { adapter.isReady }
            }
            assertTrue(connections.get() >= 2)
        } finally {
            runBlocking { adapter.disconnect() }
            adapter.release()
            runCatching { liveSocket.get()?.cancel() }
            runCatching { server.close() }
        }
    }

    @Test
    fun `release cancels collectors and Gemini reconnect threads`() {
        val before = geminiReconnectThreadCount()
        val adapter = GeminiLiveAdapter()
        collect(adapter)
        injectGeminiJson(adapter, """{"setupComplete":{}}""")
        runBlocking { waitUntil { adapter.isReady } }
        adapter.release()
        runBlocking {
            waitUntil(3_000) { geminiReconnectThreadCount() <= before }
        }
        collected.clear()
        injectGeminiJson(adapter, """{"serverContent":{"interrupted":true}}""")
        Thread.sleep(80)
        assertTrue(collected.none { it is AdapterEvent.Interrupted })
    }

    private fun collect(adapter: GeminiLiveAdapter) {
        collectJob?.cancel()
        collectJob = scope.launch {
            adapter.events.collect { collected += it }
        }
    }
}
