package com.metagemini.live.adapter

import com.metagemini.live.streaming.UsbStreamSnapshot
import com.metagemini.live.streaming.UsbVideoStreamServer
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

class SessionRouterHotSwitchIntegrationTest {

    private lateinit var scope: kotlinx.coroutines.CoroutineScope
    private lateinit var registry: AdapterRegistry
    private lateinit var sampler: MediaFrameSampler
    private lateinit var gemini: RecordingBackendAdapter
    private lateinit var openai: RecordingBackendAdapter
    private lateinit var credentials: InMemoryCredentialStore
    private lateinit var router: SessionRouter
    private lateinit var datSession: FakeDatSession
    private var usbServer: UsbVideoStreamServer? = null

    @Before
    fun setUp() {
        scope = newTestScope()
        registry = AdapterRegistry()
        sampler = MediaFrameSampler { _, _ -> byteArrayOf(1, 2, 3) }
        gemini = RecordingBackendAdapter(BackendId.GEMINI_LIVE, "Gemini Live")
        openai = RecordingBackendAdapter(
            backendId = BackendId.OPENAI_REALTIME,
            displayName = "OpenAI Realtime",
            capabilities = BackendCapabilities.GEMINI_LIVE_DEFAULT.copy(
                maxVideoFps = 2.0f,
                videoSamplingMode = VideoSamplingMode.THROTTLED_JPEG,
            ),
        )
        registry.register(gemini)
        registry.register(openai)
        registry.register(StubBackendAdapter(BackendId.GROK_BOT, "GrokBot"))
        credentials = InMemoryCredentialStore().apply {
            put(BackendId.GEMINI_LIVE, "gemini-secret")
            put(BackendId.OPENAI_REALTIME, "openai-secret")
        }
        router = SessionRouter(
            registry = registry,
            sampler = sampler,
            credentialStore = credentials.reader(),
            scope = scope,
            initialBackend = BackendId.GEMINI_LIVE,
        )
        datSession = FakeDatSession()
    }

    @After
    fun tearDown() {
        usbServer?.stop()
        usbServer = null
        router.release()
        scope.cancel()
    }

    @Test
    fun `hot switch keeps DAT session and USB 18554 running`() = runBlocking {
        datSession.start()
        val usb = startUsbPreferringDefaultPort()
        usbServer = usb
        assertTrue(usb.snapshot.value.isRunning)
        assertTrue(usb.boundAddress!!.isLoopbackAddress)

        router.connectActive()
        gemini.contextSummary = "user: keep the camera up"
        Socket().use { socket ->
            socket.connect(
                InetSocketAddress(InetAddress.getByName("127.0.0.1"), usb.boundPort),
                1_000,
            )
            assertTrue(socket.isConnected)

            val result = router.switchTo(BackendId.OPENAI_REALTIME, reconnectIfLive = true)

            assertEquals(BackendId.OPENAI_REALTIME, result.active)
            assertTrue(result.handedOffContext)
            assertTrue(gemini.disconnected)
            assertTrue(openai.connected)
            assertEquals("openai-secret", openai.lastApiKey)
            assertEquals("gemini-secret", gemini.lastApiKey)
            assertTrue(openai.lastPrompt.contains("keep the camera up"))

            assertTrue("DAT session must stay streaming across a backend switch", datSession.streaming)
            assertEquals(0, datSession.stopCount)
            assertEquals(1, datSession.startCount)
            assertTrue("USB server must stay bound across a backend switch", usb.snapshot.value.isRunning)
            assertTrue(socket.isConnected)
            Socket().use { second ->
                second.connect(
                    InetSocketAddress(InetAddress.getByName("127.0.0.1"), usb.boundPort),
                    1_000,
                )
                assertTrue(second.isConnected)
            }
        }

        assertEquals(18554, usb.boundPort)
        assertEquals(UsbStreamSnapshot.DEFAULT_USB_STREAM_PORT, usb.boundPort)
    }

    @Test
    fun `session router source never references DAT or USB teardown APIs`() {
        val source = File("src/main/java/com/metagemini/live/adapter/SessionRouter.kt")
            .takeIf { it.exists() }
            ?: File("app/src/main/java/com/metagemini/live/adapter/SessionRouter.kt")
        val text = source.readText()
        assertFalse(text.contains("UsbVideoStreamServer"))
        assertFalse(text.contains("GlassesSessionManager"))
        assertFalse(text.contains("stopStreaming"))
        assertFalse(text.contains("18554"))
        assertTrue(text.contains("only the AI backend"))
    }

    @Test
    fun `unimplemented stub switch does not stop DAT or USB`() = runBlocking {
        datSession.start()
        val usb = startUsbPreferringDefaultPort()
        usbServer = usb
        router.connectActive()

        val result = router.switchTo(BackendId.GROK_BOT, reconnectIfLive = true)
        assertEquals(BackendId.GEMINI_LIVE, result.active)
        assertTrue(datSession.streaming)
        assertEquals(0, datSession.stopCount)
        assertTrue(usb.snapshot.value.isRunning)
        assertEquals(18554, usb.boundPort)
        assertFalse(gemini.disconnected)
    }

    private fun startUsbPreferringDefaultPort(): UsbVideoStreamServer {
        val server = UsbVideoStreamServer(port = UsbStreamSnapshot.DEFAULT_USB_STREAM_PORT)
        val started = server.start()
        assertTrue(
            "USB stream must bind 127.0.0.1:18554: ${started.exceptionOrNull()?.message}",
            started.isSuccess,
        )
        assertEquals(18554, server.boundPort)
        return server
    }
}
