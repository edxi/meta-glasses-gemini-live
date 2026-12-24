package com.metagemini.live.glasses

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Serializes exit teardown so recents-swipe, Activity destroy, and ViewModel
 * clear cannot double-close the DAT session.
 */
class SessionExitTeardown {
    private val inFlight = AtomicBoolean(false)

    fun run(block: () -> Unit): Boolean {
        if (!inFlight.compareAndSet(false, true)) {
            return false
        }
        return try {
            block()
            true
        } finally {
            inFlight.set(false)
        }
    }
}

/**
 * Process-wide hook so [com.metagemini.live.service.LiveSessionService] can stop
 * the DAT session even when it does not own the ViewModel.
 */
object DatSessionExitRegistry {
    @Volatile
    private var handler: ((String) -> Unit)? = null

    fun register(handler: (String) -> Unit) {
        this.handler = handler
    }

    fun unregister(handler: (String) -> Unit) {
        if (this.handler === handler) {
            this.handler = null
        }
    }

    fun teardown(reason: String) {
        handler?.invoke(reason)
    }
}
