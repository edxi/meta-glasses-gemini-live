package com.metagemini.live.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesBridgeUrlsTest {

    @Test
    fun `normalize strips whitespace and trailing slashes`() {
        assertEquals("https://bridge.example", HermesBridgeUrls.normalize("  https://bridge.example/  "))
        assertEquals("http://bridge.example/hermes", HermesBridgeUrls.normalize("http://bridge.example/hermes///"))
        assertEquals("", HermesBridgeUrls.normalize("   "))
        assertEquals("", HermesBridgeUrls.normalize(null))
    }

    @Test
    fun `rejects query fragment userinfo and out of range ports`() {
        assertFalse(HermesBridgeUrls.isValid("https://bridge.example/?x=1"))
        assertFalse(HermesBridgeUrls.isValid("https://bridge.example/#frag"))
        assertFalse(HermesBridgeUrls.isValid("https://user:pass@bridge.example"))
        assertFalse(HermesBridgeUrls.isValid("https://bridge.example:0"))
        assertFalse(HermesBridgeUrls.isValid("https://bridge.example:65536"))
        assertFalse(HermesBridgeUrls.isValid("ftp://bridge.example"))
        assertNotNull(HermesBridgeUrls.validationError("https://bridge.example/?x=1"))
        assertNull(HermesBridgeUrls.validationError(""))
        assertNull(HermesBridgeUrls.validationError("https://bridge.example/"))
    }

    @Test
    fun `accepts valid LAN hostnames and in range ports`() {
        assertTrue(HermesBridgeUrls.isValid("http://hermes-bridge.local:8787"))
        assertTrue(HermesBridgeUrls.isValid("http://my_nas:8080"))
        assertTrue(HermesBridgeUrls.isValid("http://bridge.example:1"))
        assertTrue(HermesBridgeUrls.isValid("https://bridge.example:65535"))
        assertTrue(HermesBridgeUrls.isCleartext("http://hermes-bridge.local:8787"))
        assertFalse(HermesBridgeUrls.isCleartext("https://bridge.example"))
    }

    @Test
    fun `endpoint joins tools path with OkHttp HttpUrl`() {
        val endpoint = HermesBridgeUrls.endpoint("https://bridge.example/hermes/", "ask_hermes")
        assertEquals("https://bridge.example/hermes/tools/ask_hermes", endpoint?.toString())
        assertNull(HermesBridgeUrls.endpoint("https://bridge.example/?x=1", "ask_hermes"))
    }
}
