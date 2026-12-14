package com.metagemini.live.glasses

import android.content.Context
import android.util.Log
import com.meta.wearable.dat.mockdevice.MockDeviceKit
import com.meta.wearable.dat.mockdevice.api.GlassesModel
import com.meta.wearable.dat.mockdevice.api.MockGlasses
import com.meta.wearable.dat.mockdevice.api.camera.CameraFacing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MockDeviceUiState(
    val isEnabled: Boolean = false,
    val isPaired: Boolean = false,
    val isUsingPhoneCameraFeed: Boolean = false,
    val statusMessage: String? = null,
)

/**
 * Wraps Meta Wearables MockDeviceKit so developers and users can test the full
 * Ray-Ban Meta -> Gemini Live pipeline on any Android phone using the handset camera
 * even before pairing physical Meta glasses.
 */
class MockGlassesController(context: Context) {

    private val mockDeviceKit = MockDeviceKit.getInstance(context.applicationContext)
    private var mockGlasses: MockGlasses? = null

    private val _state = MutableStateFlow(MockDeviceUiState())
    val state: StateFlow<MockDeviceUiState> = _state.asStateFlow()

    /**
     * Enables MockDeviceKit, pairs a simulated Ray-Ban Meta glasses device,
     * powers it on, unfolds it, dons it, and binds the phone's back camera as the live feed.
     * Note: Requires Android runtime CAMERA permission before calling.
     */
    fun enableMockRayBanWithPhoneCamera(facing: CameraFacing = CameraFacing.BACK): Result<Unit> {
        return runCatching {
            if (!mockDeviceKit.isEnabled) {
                mockDeviceKit.enable()
            }
            val device = mockGlasses ?: mockDeviceKit.pairGlasses(GlassesModel.RAYBAN_META).fold(
                onSuccess = { it },
                onFailure = { error, _ ->
                    throw IllegalStateException("Mock pair failed: ${error.description}")
                },
            )
            mockGlasses = device
            device.powerOn()
            device.unfold()
            device.don()
            device.services.camera.setCameraFeed(facing)

            _state.value = MockDeviceUiState(
                isEnabled = true,
                isPaired = true,
                isUsingPhoneCameraFeed = true,
                statusMessage = "Mock Ray-Ban Meta active (phone ${facing.name.lowercase()} camera)",
            )
            Log.i(TAG, "Mock Ray-Ban Meta device ready with phone camera feed ($facing)")
            Unit
        }.onFailure { err ->
            Log.e(TAG, "Failed to enable mock glasses", err)
            _state.value = _state.value.copy(statusMessage = err.message)
        }
    }

    /**
     * Simulates a "Hey Meta, open <App>" LaunchApp voice invocation from the mock glasses.
     */
    fun simulateVoiceLaunch(): Result<String> {
        val device = mockGlasses
            ?: return Result.failure(IllegalStateException("Enable Mock Ray-Ban Meta first."))
        return runCatching {
            val actionId = device.services.voiceInvocation.simulateLaunchAppAction() ?: "simulated"
            Log.i(TAG, "Simulated Meta glasses LaunchApp voice invocation (id=$actionId)")
            actionId
        }
    }

    fun disableMockMode() {
        runCatching {
            mockGlasses?.doff()
            mockGlasses?.fold()
            mockGlasses?.powerOff()
            mockGlasses = null
            if (mockDeviceKit.isEnabled) {
                mockDeviceKit.disable()
            }
        }
        _state.value = MockDeviceUiState()
    }

    companion object {
        private const val TAG = "MockGlassesController"
    }
}
