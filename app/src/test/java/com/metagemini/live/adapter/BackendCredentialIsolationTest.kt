package com.metagemini.live.adapter

import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BackendCredentialIsolationTest {

    private lateinit var scope: kotlinx.coroutines.CoroutineScope
    private lateinit var router: SessionRouter
    private lateinit var gemini: RecordingBackendAdapter
    private lateinit var openai: RecordingBackendAdapter
    private lateinit var credentials: InMemoryCredentialStore

    @Before
    fun setUp() {
        scope = newTestScope()
        val registry = AdapterRegistry()
        gemini = RecordingBackendAdapter(BackendId.GEMINI_LIVE, "Gemini Live")
        openai = RecordingBackendAdapter(BackendId.OPENAI_REALTIME, "OpenAI Realtime")
        registry.register(gemini)
        registry.register(openai)
        credentials = InMemoryCredentialStore().apply {
            put(BackendId.GEMINI_LIVE, "gemini-only-key")
            put(BackendId.OPENAI_REALTIME, "openai-only-key")
            put(BackendId.GROK_BOT, "grok-only-key")
        }
        router = SessionRouter(
            registry = registry,
            sampler = MediaFrameSampler { _, _ -> byteArrayOf(1) },
            credentialStore = credentials.reader(),
            scope = scope,
        )
    }

    @After
    fun tearDown() {
        router.release()
        scope.cancel()
    }

    @Test
    fun `storage keys never collide across backends`() {
        val keys = BackendId.entries.map { BackendCredentialStore.storageKey(it, "api_key") }
        assertEquals(keys.size, keys.toSet().size)
        BackendId.entries.forEach { id ->
            assertEquals("${id.wireValue}.api_key", BackendCredentialStore.storageKey(id, "api_key"))
        }
        assertNotEquals(
            BackendCredentialStore.storageKey(BackendId.GEMINI_LIVE, "api_key"),
            BackendCredentialStore.storageKey(BackendId.OPENAI_REALTIME, "api_key"),
        )
    }

    @Test
    fun `connectActive reads only the active backend secret`() = runBlocking {
        router.connectActive()
        assertEquals(listOf(BackendId.GEMINI_LIVE), credentials.requested.toList())
        assertEquals("gemini-only-key", gemini.lastApiKey)
        assertEquals("", openai.lastApiKey)
    }

    @Test
    fun `hot switch authenticates the destination with its own secret`() = runBlocking {
        router.connectActive()
        router.switchTo(BackendId.OPENAI_REALTIME, reconnectIfLive = true)
        assertEquals("gemini-only-key", gemini.lastApiKey)
        assertEquals("openai-only-key", openai.lastApiKey)
        assertTrue(credentials.requested.contains(BackendId.GEMINI_LIVE))
        assertTrue(credentials.requested.contains(BackendId.OPENAI_REALTIME))
        assertFalse(openai.lastApiKey == gemini.lastApiKey)
        assertFalse(credentials.requested.contains(BackendId.GROK_BOT))
    }

    @Test
    fun `missing destination secret does not reuse the previous backend key`() = runBlocking {
        credentials.put(BackendId.OPENAI_REALTIME, "")
        router.connectActive()
        router.switchTo(BackendId.OPENAI_REALTIME, reconnectIfLive = true)
        assertEquals("gemini-only-key", gemini.lastApiKey)
        assertEquals("", openai.lastApiKey)
    }
}
