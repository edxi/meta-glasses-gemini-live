package com.metagemini.live.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AudioRouteState(
    val isBluetoothRouted: Boolean = false,
    val activeDeviceLabel: String = "Phone Audio",
)

/**
 * Routes bidirectional voice audio (mic + open-ear speakers) to paired Meta smart glasses
 * via Bluetooth HFP/SCO or BLE Audio when available, falling back cleanly to the phone.
 */
class BluetoothAudioRouter(context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _routeState = MutableStateFlow(AudioRouteState())
    val routeState: StateFlow<AudioRouteState> = _routeState.asStateFlow()

    private var active = false

    fun startVoiceRouting() {
        active = true
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val commDevices = audioManager.availableCommunicationDevices
            val btDevice = commDevices.firstOrNull { device ->
                device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }
            if (btDevice != null) {
                val ok = audioManager.setCommunicationDevice(btDevice)
                if (ok) {
                    val label = btDevice.productName?.toString()?.takeIf { it.isNotBlank() }
                        ?: "Meta Glasses (Bluetooth)"
                    _routeState.value = AudioRouteState(
                        isBluetoothRouted = true,
                        activeDeviceLabel = label,
                    )
                    Log.i(TAG, "Routed voice audio to Bluetooth device: $label")
                    return
                }
            }
            // Fallback to phone speakerphone if no BT communication headset is connected
            val speaker = commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (speaker != null) {
                audioManager.setCommunicationDevice(speaker)
            }
            _routeState.value = AudioRouteState(
                isBluetoothRouted = false,
                activeDeviceLabel = "Phone Speaker & Mic",
            )
        } else {
            @Suppress("DEPRECATION")
            if (audioManager.isBluetoothScoAvailableOffCall) {
                audioManager.startBluetoothSco()
                audioManager.isBluetoothScoOn = true
                _routeState.value = AudioRouteState(
                    isBluetoothRouted = true,
                    activeDeviceLabel = "Bluetooth Glasses (SCO)",
                )
            } else {
                audioManager.isSpeakerphoneOn = true
                _routeState.value = AudioRouteState(
                    isBluetoothRouted = false,
                    activeDeviceLabel = "Phone Speaker & Mic",
                )
            }
        }
    }

    fun stopVoiceRouting() {
        if (!active) return
        active = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            run {
                audioManager.isBluetoothScoOn = false
                audioManager.stopBluetoothSco()
                audioManager.isSpeakerphoneOn = false
            }
        }
        audioManager.mode = AudioManager.MODE_NORMAL
        _routeState.value = AudioRouteState(
            isBluetoothRouted = false,
            activeDeviceLabel = "Idle",
        )
    }

    companion object {
        private const val TAG = "BluetoothAudioRouter"
    }
}
