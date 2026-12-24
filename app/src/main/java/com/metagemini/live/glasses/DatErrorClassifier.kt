package com.metagemini.live.glasses

/**
 * Classifies DAT SDK error names and descriptions without depending on Android
 * runtime types, so permission and reconnect policy can be unit-tested.
 */
object DatErrorClassifier {

    fun isTransientPermissionFailure(errorName: String?, description: String?): Boolean {
        val haystack = combined(errorName, description)
        if (haystack.isEmpty()) return false
        return TRANSIENT_PERMISSION_MARKERS.any { haystack.contains(it) }
    }

    fun isStuckGlassesDatService(errorName: String?, description: String?): Boolean {
        val haystack = combined(errorName, description)
        if (haystack.isEmpty()) return false
        return STUCK_SERVICE_MARKERS.any { haystack.contains(it) }
    }

    fun stuckGlassesServiceMessage(): String {
        return "Glasses DAT service is stuck (DWA_UNAVAILABLE / SERVICE_NOT_FOUND). " +
            "Toggle the glasses left-temple power switch off and on, then try again. " +
            "This is a glasses-side DAT service problem, not a missing camera permission."
    }

    private fun combined(errorName: String?, description: String?): String {
        return listOfNotNull(errorName, description)
            .joinToString(" ")
            .uppercase()
    }

    private val TRANSIENT_PERMISSION_MARKERS = listOf(
        "NO_DEVICE_WITH_CONNECTION",
        "NO_DEVICE",
        "LEASE_ACQUIRE",
        "PERSISTENTLOW",
        "CONNECTION_ERROR",
        "REQUEST_IN_PROGRESS",
        "REQUEST_TIMEOUT",
        "INTERNAL_ERROR",
        "POWERED OFF OR DISCONNECTED",
        "NOT REACHABLE",
    )

    private val STUCK_SERVICE_MARKERS = listOf(
        "DWA_UNAVAILABLE",
        "START_ERROR_DWA_UNAVAILABLE",
        "SERVICE_NOT_FOUND",
        "0XC001",
    )
}
