package com.metagemini.live.adapter

/**
 * Portable conversation snapshot used when hot-switching backends. The DAT camera
 * session stays up; only the AI backend is replaced, then this summary is injected
 * into the destination adapter as a text prompt.
 */
data class SessionContext(
    val backendId: BackendId,
    val summary: String,
    val transcriptExcerpt: String = "",
    val exportedAtMs: Long = System.currentTimeMillis(),
) {
    val isBlank: Boolean
        get() = summary.isBlank() && transcriptExcerpt.isBlank()

    fun asHandoffPrompt(): String {
        val body = summary.ifBlank { transcriptExcerpt }.trim()
        if (body.isEmpty()) return ""
        return "Continue this live glasses conversation. Prior context:\n$body"
    }
}

data class VideoFramePayload(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
    val capturedAtMs: Long = System.currentTimeMillis(),
    val isKeyframe: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VideoFramePayload) return false
        return width == other.width &&
            height == other.height &&
            capturedAtMs == other.capturedAtMs &&
            isKeyframe == other.isKeyframe &&
            jpegBytes.contentEquals(other.jpegBytes)
    }

    override fun hashCode(): Int {
        var result = jpegBytes.contentHashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + capturedAtMs.hashCode()
        result = 31 * result + isKeyframe.hashCode()
        return result
    }
}

data class AudioChunkPayload(
    val pcm16le: ByteArray,
    val sampleRateHz: Int = 16_000,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioChunkPayload) return false
        return sampleRateHz == other.sampleRateHz && pcm16le.contentEquals(other.pcm16le)
    }

    override fun hashCode(): Int = 31 * pcm16le.contentHashCode() + sampleRateHz
}

data class ToolResult(
    val callId: String,
    val toolName: String,
    val status: String,
    val message: String,
)

data class BackendCredentials(
    val apiKey: String = "",
    val extras: Map<String, String> = emptyMap(),
)

/**
 * Registry metadata shown in Settings / HUD. Upcoming backends ship as stubs
 * with [implemented] = false until a concrete adapter lands.
 */
data class BackendDescriptor(
    val id: BackendId,
    val displayName: String,
    val shortLabel: String,
    val implemented: Boolean,
    val credentialKeyName: String = "api_key",
    val capabilities: BackendCapabilities,
)
