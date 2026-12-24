package com.metagemini.live.glasses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class SessionExitTeardownTest {

    @Test
    fun `teardown runs once while a previous call is in flight`() {
        val teardown = SessionExitTeardown()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val runs = AtomicInteger(0)

        val first = thread {
            teardown.run {
                runs.incrementAndGet()
                started.countDown()
                release.await(2, TimeUnit.SECONDS)
            }
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        val skipped = teardown.run { runs.incrementAndGet() }
        assertFalse(skipped)
        release.countDown()
        first.join(2_000L)
        assertEquals(1, runs.get())

        val second = teardown.run { runs.incrementAndGet() }
        assertTrue(second)
        assertEquals(2, runs.get())
    }

    @Test
    fun `registry teardown is a no-op until a handler is registered and ignores stale unregister`() {
        val calls = mutableListOf<String>()
        val handler: (String) -> Unit = { reason -> calls += reason }
        DatSessionExitRegistry.teardown("before-register")
        DatSessionExitRegistry.register(handler)
        DatSessionExitRegistry.teardown("task-removed")
        DatSessionExitRegistry.unregister { }
        DatSessionExitRegistry.teardown("activity-destroy")
        DatSessionExitRegistry.unregister(handler)
        DatSessionExitRegistry.teardown("after-unregister")
        assertEquals(listOf("task-removed", "activity-destroy"), calls)
    }

    @Test
    fun `stop helper stays safe when invoked from multiple exit hooks`() {
        val teardown = SessionExitTeardown()
        var stopCount = 0
        var sessionOpen = true
        fun stopStreaming() {
            if (!sessionOpen) return
            sessionOpen = false
            stopCount += 1
        }

        assertTrue(teardown.run { stopStreaming() })
        assertTrue(teardown.run { stopStreaming() })
        assertTrue(teardown.run { stopStreaming() })
        assertEquals(1, stopCount)
        assertFalse(sessionOpen)
    }
}
