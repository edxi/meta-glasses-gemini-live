package com.metagemini.live.data

import com.metagemini.live.gemini.GeminiLiveConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRepositoryTest {

    @Test
    fun `blank Hermes settings persist as disabled defaults`() {
        val repo = SettingsRepository(InMemorySharedPreferences(), defaultApiKey = "")
        val loaded = repo.loadConfig()
        assertEquals("", loaded.hermesBridgeUrl)
        assertEquals("", loaded.hermesBridgeToken)
        assertFalse(loaded.isHermesBridgeEnabled)
        assertEquals(GeminiLiveConfig.DEFAULT_MODEL, loaded.model)
    }

    @Test
    fun `Hermes URL is normalized and token is persisted locally`() {
        val prefs = InMemorySharedPreferences()
        val repo = SettingsRepository(prefs, defaultApiKey = "")
        repo.saveConfig(
            GeminiLiveConfig(
                apiKey = "test-key",
                hermesBridgeUrl = "  https://bridge.example/hermes/  ",
                hermesBridgeToken = "  local-token  ",
            ),
        )

        val loaded = repo.loadConfig()
        assertEquals("https://bridge.example/hermes", loaded.hermesBridgeUrl)
        assertEquals("local-token", loaded.hermesBridgeToken)
        assertTrue(loaded.isHermesBridgeEnabled)
        assertEquals("https://bridge.example/hermes", prefs.getString("hermes_bridge_url", null))
        assertEquals("local-token", prefs.getString("hermes_bridge_token", null))
    }

    @Test
    fun `invalid Hermes URL is stored but does not enable the bridge`() {
        val repo = SettingsRepository(InMemorySharedPreferences(), defaultApiKey = "")
        repo.saveConfig(
            GeminiLiveConfig(
                hermesBridgeUrl = "ftp://bridge.example/",
                hermesBridgeToken = "token",
            ),
        )
        val loaded = repo.loadConfig()
        assertEquals("ftp://bridge.example", loaded.hermesBridgeUrl)
        assertFalse(loaded.isHermesBridgeEnabled)
    }
}
