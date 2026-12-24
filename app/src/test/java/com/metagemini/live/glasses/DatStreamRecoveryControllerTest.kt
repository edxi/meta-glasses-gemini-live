package com.metagemini.live.glasses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DatStreamRecoveryControllerTest {

    @Test
    fun `classifies DWA_UNAVAILABLE and SERVICE_NOT_FOUND as stuck glasses service`() {
        assertTrue(
            DatErrorClassifier.isStuckGlassesDatService(
                errorName = "DWA_UNAVAILABLE",
                description = "The DAT Wearables App on the glasses did not become reachable",
            ),
        )
        assertTrue(
            DatErrorClassifier.isStuckGlassesDatService(
                errorName = null,
                description = "Protocol error Error(0xc001: SERVICE_NOT_FOUND)",
            ),
        )
        assertTrue(
            DatErrorClassifier.isStuckGlassesDatService(
                errorName = "START_ERROR_DWA_UNAVAILABLE",
                description = null,
            ),
        )
        assertFalse(
            DatErrorClassifier.isStuckGlassesDatService(
                errorName = "NO_DEVICE_WITH_CONNECTION",
                description = "All discovered devices are powered off or disconnected.",
            ),
        )
        assertFalse(
            DatErrorClassifier.isStuckGlassesDatService(
                errorName = "CAPABILITY_DENIED",
                description = "The device denied the requested capability.",
            ),
        )
    }

    @Test
    fun `stuck service errors retry twice then recover sdk once then surface power-cycle guidance`() {
        val controller = DatStreamRecoveryController()

        val first = controller.onStartFailure("DWA_UNAVAILABLE", "DWA unavailable")
        assertTrue(first is DatStreamRecoveryAction.Retry)
        assertEquals(1_000L, (first as DatStreamRecoveryAction.Retry).delayMs)
        assertEquals(1, first.attempt)

        val second = controller.onStartFailure("SERVICE_NOT_FOUND", "0xc001: SERVICE_NOT_FOUND")
        assertTrue(second is DatStreamRecoveryAction.Retry)
        assertEquals(2_000L, (second as DatStreamRecoveryAction.Retry).delayMs)
        assertEquals(2, second.attempt)

        val recover = controller.onStartFailure("DWA_UNAVAILABLE", "START_ERROR_DWA_UNAVAILABLE")
        assertEquals(DatStreamRecoveryAction.RecoverSdk, recover)

        val stuck = controller.onStartFailure("SERVICE_NOT_FOUND", "0xc001")
        assertEquals(DatStreamRecoveryAction.Stuck, stuck)
        assertTrue(DatErrorClassifier.stuckGlassesServiceMessage().contains("left-temple power switch"))
        assertTrue(DatErrorClassifier.stuckGlassesServiceMessage().contains("not a missing camera permission"))
    }

    @Test
    fun `non stuck errors pass through without consuming recovery budget`() {
        val controller = DatStreamRecoveryController()
        val action = controller.onStartFailure(
            errorName = "CAPABILITY_DENIED",
            description = "camera permission missing",
        )
        assertEquals(DatStreamRecoveryAction.PassThrough, action)
        assertEquals(0, controller.shortRetriesUsed)
        assertFalse(controller.sdkRecoveryUsed)
    }

    @Test
    fun `resetForNewStart restores retry and sdk recovery budget`() {
        val controller = DatStreamRecoveryController()
        controller.onStartFailure("DWA_UNAVAILABLE", null)
        controller.onStartFailure("DWA_UNAVAILABLE", null)
        controller.onStartFailure("DWA_UNAVAILABLE", null)
        controller.resetForNewStart()
        val action = controller.onStartFailure("DWA_UNAVAILABLE", null)
        assertTrue(action is DatStreamRecoveryAction.Retry)
        assertEquals(0, controller.shortRetriesUsed - 1)
        assertFalse(controller.sdkRecoveryUsed)
    }
}
