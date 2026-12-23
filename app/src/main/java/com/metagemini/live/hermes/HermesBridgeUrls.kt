package com.metagemini.live.hermes

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Normalizes and validates user-configured Hermes Tool Bridge base URLs with OkHttp [HttpUrl],
 * so validation matches the HTTP client that later POSTs to the bridge.
 */
object HermesBridgeUrls {

    fun normalize(raw: String?): String {
        val parsed = parse(raw) ?: return raw.orEmpty().trim().trimEnd('/')
        return canonicalize(parsed)
    }

    fun isEnabled(raw: String?): Boolean = isValid(raw)

    fun isValid(raw: String?): Boolean = parse(raw) != null

    fun isCleartext(raw: String?): Boolean = parse(raw)?.scheme == "http"

    fun validationError(raw: String?): String? {
        val trimmed = raw.orEmpty().trim()
        if (trimmed.isEmpty()) return null
        return if (parse(trimmed) == null) {
            "Enter a valid http:// or https:// Hermes Bridge URL without query, fragment, user info, or an out-of-range port."
        } else {
            null
        }
    }

    fun parse(raw: String?): HttpUrl? {
        val trimmed = raw.orEmpty().trim()
        if (trimmed.isEmpty()) return null
        val url = trimmed.toHttpUrlOrNull() ?: return null
        if (url.scheme != "http" && url.scheme != "https") return null
        if (url.host.isBlank()) return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (url.querySize > 0) return null
        if (url.fragment != null) return null
        if (url.port !in 1..65535) return null
        return url
    }

    fun endpoint(baseUrl: String, toolName: String): HttpUrl? {
        val base = parse(baseUrl) ?: return null
        val builder = base.newBuilder()
        val segments = base.pathSegments.filter { it.isNotEmpty() }
        builder.encodedPath("/")
        segments.forEach { builder.addPathSegment(it) }
        builder.addPathSegment("tools")
        builder.addPathSegment(toolName)
        return builder.build()
    }

    private fun canonicalize(url: HttpUrl): String {
        val segments = url.pathSegments.filter { it.isNotEmpty() }
        val builder = url.newBuilder().encodedPath("/")
        segments.forEach { builder.addPathSegment(it) }
        return builder.build().toString().trimEnd('/')
    }
}
