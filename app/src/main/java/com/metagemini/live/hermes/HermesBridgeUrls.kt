package com.metagemini.live.hermes

import java.net.URI

/**
 * Normalizes and validates user-configured Hermes Tool Bridge base URLs.
 * Kept free of Android framework types so JVM unit tests can cover it.
 */
object HermesBridgeUrls {

    fun normalize(raw: String?): String {
        return raw.orEmpty().trim().trimEnd('/')
    }

    fun isEnabled(raw: String?): Boolean = isValid(raw)

    fun isValid(raw: String?): Boolean {
        val normalized = normalize(raw)
        if (normalized.isEmpty()) return false
        val uri = runCatching { URI(normalized) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        if (uri.host.isNullOrBlank()) return false
        if (!uri.userInfo.isNullOrBlank()) return false
        return true
    }

    fun endpoint(baseUrl: String, toolName: String): String {
        return "${normalize(baseUrl)}/tools/$toolName"
    }
}
