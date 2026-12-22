package com.metagemini.live.streaming

import com.metagemini.live.glasses.HevcNalParser

enum class UsbStreamCodec {
    HEVC,
    AVC,
}

/**
 * Per-client join logic for a raw HEVC/H.264 Annex-B TCP stream.
 * Codec config is injected by the server first; this gate then waits for a keyframe.
 */
class UsbStreamClientGate(
    private val codec: UsbStreamCodec = UsbStreamCodec.HEVC,
) {
    @Volatile
    var waitingForKeyframe: Boolean = true
        private set

    fun onClientConnected() {
        waitingForKeyframe = true
    }

    fun shouldSend(frame: ByteArray, isCodecConfig: Boolean, isKeyframe: Boolean): Boolean {
        if (frame.isEmpty()) return false
        if (isCodecConfig || isParameterSetOnly(frame)) {
            return true
        }
        if (waitingForKeyframe) {
            if (!isKeyframe && !isKeyframeFrame(frame)) return false
            waitingForKeyframe = false
        }
        return true
    }

    private fun isParameterSetOnly(frame: ByteArray): Boolean {
        return when (codec) {
            UsbStreamCodec.HEVC ->
                HevcNalParser.extractParameterSets(frame) != null && !HevcNalParser.containsIrap(frame)
            UsbStreamCodec.AVC ->
                AvcNalParser.extractSpsPps(frame) != null && !AvcNalParser.containsIdr(frame)
        }
    }

    private fun isKeyframeFrame(frame: ByteArray): Boolean {
        return when (codec) {
            UsbStreamCodec.HEVC -> HevcNalParser.containsIrap(frame)
            UsbStreamCodec.AVC -> AvcNalParser.containsIdr(frame)
        }
    }
}

data class UsbStreamSnapshot(
    val isRunning: Boolean = false,
    val port: Int = DEFAULT_USB_STREAM_PORT,
    val clientCount: Int = 0,
    val codecLabel: String = "HEVC",
    val framesSent: Long = 0,
    val lastError: String? = null,
) {
    companion object {
        const val DEFAULT_USB_STREAM_PORT = 18554
    }
}
