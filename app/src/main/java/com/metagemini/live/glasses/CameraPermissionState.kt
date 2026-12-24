package com.metagemini.live.glasses

/**
 * Explicit glasses camera permission model. A transient DAT connectivity failure
 * must stay [UNKNOWN] so the UI never treats it as a denial.
 */
enum class CameraPermissionState {
    UNKNOWN,
    GRANTED,
    DENIED,
    ;

    val isGranted: Boolean
        get() = this == GRANTED

    fun displayLabel(connectedDeviceCount: Int): String {
        return when (this) {
            GRANTED -> "Granted"
            DENIED -> "Not granted"
            UNKNOWN -> if (connectedDeviceCount > 0) {
                "Checking..."
            } else {
                "Waiting for glasses connection..."
            }
        }
    }
}
