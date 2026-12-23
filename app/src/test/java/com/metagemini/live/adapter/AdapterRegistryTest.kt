package com.metagemini.live.adapter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdapterRegistryTest {

    @Test
    fun `upcoming descriptors cover grok openai and qwen stubs`() {
        val upcoming = AdapterRegistry.upcomingDescriptors()
        assertEquals(
            listOf(BackendId.GROK_BOT, BackendId.OPENAI_REALTIME, BackendId.QWEN_DOUBAO),
            upcoming.map { it.id },
        )
        assertTrue(upcoming.all { !it.implemented })
        assertEquals(
            VideoSamplingMode.ON_DEMAND_KEYFRAMES,
            upcoming.first { it.id == BackendId.OPENAI_REALTIME }.capabilities.videoSamplingMode,
        )
    }

    @Test
    fun `register and require return the same adapter instance`() {
        val registry = AdapterRegistry()
        val stub = StubBackendAdapter(BackendId.GROK_BOT, "GrokBot")
        registry.register(
            stub,
            BackendDescriptor(
                id = BackendId.GROK_BOT,
                displayName = "GrokBot",
                shortLabel = "Grok",
                implemented = false,
                capabilities = stub.capabilities,
            ),
        )

        assertEquals(stub, registry.require(BackendId.GROK_BOT))
        assertNotNull(registry.descriptor(BackendId.GROK_BOT))
        assertTrue(registry.implementedDescriptors().isEmpty())
        registry.releaseAll()
        assertEquals(null, registry.get(BackendId.GROK_BOT))
    }

    @Test
    fun `credential storage keys stay isolated per backend`() {
        val gemini = BackendCredentialStore.storageKey(BackendId.GEMINI_LIVE, "api_key")
        val grok = BackendCredentialStore.storageKey(BackendId.GROK_BOT, "api_key")
        assertEquals("gemini_live.api_key", gemini)
        assertEquals("grok_bot.api_key", grok)
        assertFalse(gemini == grok)
    }

    @Test
    fun `session context builds a handoff prompt`() {
        val context = SessionContext(
            backendId = BackendId.GEMINI_LIVE,
            summary = "user: What is this?\nassistant: A mug.",
        )
        assertTrue(context.asHandoffPrompt().contains("A mug."))
        assertTrue(SessionContext(BackendId.GEMINI_LIVE, "").asHandoffPrompt().isEmpty())
    }
}
