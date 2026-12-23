package com.metagemini.live.hermes

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesSessionGateTest {

    @Test
    fun `bump invalidates the previous generation so stale tool responses can be dropped`() {
        val gate = HermesSessionGate()
        val first = gate.snapshot()
        assertTrue(gate.isCurrent(first))

        val second = gate.bump()
        assertFalse(gate.isCurrent(first))
        assertTrue(gate.isCurrent(second))

        gate.bump()
        assertFalse(gate.isCurrent(second))
    }
}
