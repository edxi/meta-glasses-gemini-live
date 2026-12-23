package com.metagemini.live.hermes

import java.util.concurrent.atomic.AtomicInteger

/**
 * Session generation token used to drop late Hermes tool responses after reconnect or stop.
 */
class HermesSessionGate {
    private val generation = AtomicInteger(0)

    fun bump(): Int = generation.incrementAndGet()

    fun snapshot(): Int = generation.get()

    fun isCurrent(token: Int): Boolean = token == generation.get()
}
