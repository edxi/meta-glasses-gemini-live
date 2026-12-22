package com.metagemini.live.streaming

import com.metagemini.live.glasses.HevcNalParser

/**
 * Per-client join logic for a raw HEVC/H.264 Annex-B TCP stream.
 * A newly connected Mac player must receive codec config, then wait for a keyframe.
 */
class UsbStreamClientGate {
    @Volatile
    var waitingForKeyframe: Boolean = true
        private set

    fun onClientConnected() {
        waitingForKeyframe = true
    }

    fun shouldSend(frame: ByteArray, isCodecConfig: Boolean, isKeyframe: Boolean): Boolean {
        if (frame.isEmpty()) return false
        if (isCodecConfig || HevcNalParser.extractParameterSets(frame) != null &&
            !HevcNalParser.containsIrap(frame)
        ) {
            return true
        }
        if (waitingForKeyframe) {
            if (!isKeyframe && !HevcNalParser.containsIrap(frame)) return false
            waitingForKeyframe = false
        }
        return true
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
