package com.metagemini.live.adapter

import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class AdapterReleaseLeakTest {

    @Test
    fun `gemini adapter release stops reconnect threads created by the client`() {
        val before = geminiReconnectThreadCount()
        val adapters = List(3) { GeminiLiveAdapter() }
        adapters.forEach { it.release() }
        runBlocking {
            waitUntil(3_000) { geminiReconnectThreadCount() <= before }
        }
        assertTrue(geminiReconnectThreadCount() <= before)
    }

    @Test
    fun `session router release does not leave adapter observation jobs running`() = runBlocking {
        val scope = newTestScope()
        val registry = AdapterRegistry()
        val gemini = RecordingBackendAdapter(BackendId.GEMINI_LIVE, "Gemini Live")
        registry.register(gemini)
        val router = SessionRouter(
            registry = registry,
            sampler = MediaFrameSampler { _, _ -> byteArrayOf(1) },
            credentialStore = { BackendCredentials(apiKey = "k") },
            scope = scope,
        )
        val seen = CopyOnWriteArrayList<AdapterEvent>()
        val job = scope.launch { router.events.collect { seen += it } }
        try {
            router.connectActive()
            gemini.emit(AdapterEvent.TurnComplete)
            waitUntil { seen.any { it is AdapterEvent.TurnComplete } }
            router.release()
            seen.clear()
            gemini.emit(AdapterEvent.Interrupted)
            Thread.sleep(60)
            assertTrue(seen.isEmpty())
            assertTrue(gemini.released)
            assertEquals(AdapterConnectionState.DISCONNECTED, gemini.connectionState.value)
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `stub backend connect reports a clear unimplemented error`() = runBlocking {
        val stub = StubBackendAdapter(BackendId.QWEN_DOUBAO, "Qwen / Doubao")
        val events = CopyOnWriteArrayList<AdapterEvent>()
        val scope = newTestScope()
        val job = scope.launch { stub.events.collect { events += it } }
        try {
            stub.connect(BackendCredentials(apiKey = "unused"))
            waitUntil { events.any { it is AdapterEvent.Error } }
            assertEquals(AdapterConnectionState.ERROR, stub.connectionState.value)
            assertTrue(stub.lastError.value!!.contains("not implemented"))
            stub.release()
            assertEquals(AdapterConnectionState.DISCONNECTED, stub.connectionState.value)
        } finally {
            job.cancel()
            scope.cancel()
        }
    }
}
