package com.metagemini.live.glasses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraPermissionRefreshControllerTest {

    @Test
    fun `unknown stays unknown through transient errors then becomes granted`() {
        val controller = CameraPermissionRefreshController()
        assertEquals(CameraPermissionState.UNKNOWN, controller.state)

        assertEquals(CameraPermissionState.UNKNOWN, controller.applyTransientFailure())
        assertEquals(
            "Checking...",
            controller.state.displayLabel(connectedDeviceCount = 1),
        )
        assertFalse(controller.state == CameraPermissionState.DENIED)

        assertTrue(
            controller.shouldRetry(
                transientFailure = true,
                devicesPresent = true,
                preGoLive = false,
                attemptIndex = 0,
            ),
        )
        assertEquals(500L, controller.retryDelayMs(0))
        assertEquals(1_000L, controller.retryDelayMs(1))
        assertEquals(2_000L, controller.retryDelayMs(2))
        assertEquals(4_000L, controller.retryDelayMs(3))
        assertEquals(null, controller.retryDelayMs(4))

        assertEquals(CameraPermissionState.GRANTED, controller.applyGranted())
        assertEquals("Granted", controller.state.displayLabel(connectedDeviceCount = 1))
    }

    @Test
    fun `successful denied check is the only path to not granted`() {
        val controller = CameraPermissionRefreshController()
        controller.applyTransientFailure()
        assertEquals(CameraPermissionState.UNKNOWN, controller.state)

        assertEquals(CameraPermissionState.DENIED, controller.applyDenied())
        assertEquals("Not granted", controller.state.displayLabel(connectedDeviceCount = 1))
    }

    @Test
    fun `NO_DEVICE_WITH_CONNECTION never downgrades granted or unknown to denied`() {
        val classifierTransient = DatErrorClassifier.isTransientPermissionFailure(
            errorName = "NO_DEVICE_WITH_CONNECTION",
            description = "All discovered devices are powered off or disconnected.",
        )
        assertTrue(classifierTransient)

        val unknown = CameraPermissionRefreshController()
        unknown.applyTransientFailure()
        assertEquals(CameraPermissionState.UNKNOWN, unknown.state)

        val granted = CameraPermissionRefreshController()
        granted.applyGranted()
        granted.applyTransientFailure()
        assertEquals(CameraPermissionState.GRANTED, granted.state)
    }

    @Test
    fun `lease acquire is treated as a transient connectivity failure`() {
        assertTrue(
            DatErrorClassifier.isTransientPermissionFailure(
                errorName = null,
                description = "LEASE_ACQUIRE=DeviceManager.persistentLow",
            ),
        )
        val controller = CameraPermissionRefreshController()
        controller.applyTransientFailure()
        assertEquals(CameraPermissionState.UNKNOWN, controller.state)
        assertEquals(
            "Waiting for glasses connection...",
            controller.state.displayLabel(connectedDeviceCount = 0),
        )
    }

    @Test
    fun `retries only while devices are present or during pre-go-live`() {
        val controller = CameraPermissionRefreshController()
        assertFalse(
            controller.shouldRetry(
                transientFailure = true,
                devicesPresent = false,
                preGoLive = false,
                attemptIndex = 0,
            ),
        )
        assertTrue(
            controller.shouldRetry(
                transientFailure = true,
                devicesPresent = false,
                preGoLive = true,
                attemptIndex = 0,
            ),
        )
        assertFalse(
            controller.shouldRetry(
                transientFailure = false,
                devicesPresent = true,
                preGoLive = true,
                attemptIndex = 0,
            ),
        )
    }

    @Test
    fun `refresh triggers when devices appear, on foreground, and before go live`() {
        val controller = CameraPermissionRefreshController()
        assertTrue(controller.shouldRefreshWhenDevicesAppear(0, 1, registered = true))
        assertFalse(controller.shouldRefreshWhenDevicesAppear(1, 1, registered = true))
        assertFalse(controller.shouldRefreshWhenDevicesAppear(0, 1, registered = false))
        assertTrue(controller.shouldRefreshWhenLinkBecomesReady(false, true, registered = true))
        assertFalse(controller.shouldRefreshWhenLinkBecomesReady(true, true, registered = true))
        assertFalse(controller.shouldRefreshWhenLinkBecomesReady(false, true, registered = false))
        assertTrue(controller.shouldRefreshOnForeground(registered = true))
        assertFalse(controller.shouldRefreshOnForeground(registered = false))
        assertTrue(controller.shouldRefreshBeforeGoLive())
        controller.applyGranted()
        assertFalse(controller.shouldRefreshBeforeGoLive())
        controller.applyDenied()
        assertTrue(controller.shouldRefreshBeforeGoLive())
    }

    @Test
    fun `concurrent refresh requests are serialized and deduplicated`() {
        val controller = CameraPermissionRefreshController()
        assertTrue(controller.beginRefresh())
        assertFalse(controller.beginRefresh())
        assertTrue(controller.pendingRefresh)
        assertTrue(controller.finishRefresh())
        assertTrue(controller.beginRefresh())
        assertFalse(controller.finishRefresh())
    }
}
