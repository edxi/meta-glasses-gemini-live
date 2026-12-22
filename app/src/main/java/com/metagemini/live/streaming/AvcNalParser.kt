package com.metagemini.live.streaming

/**
 * Minimal H.264 Annex-B helpers for the YUV fallback USB stream.
 */
object AvcNalParser {
    const val NAL_IDR = 5
    const val NAL_SPS = 7
    const val NAL_PPS = 8

    fun containsIdr(data: ByteArray): Boolean {
        var found = false
        forEachNalUnit(data) { _, type, _ ->
            if (type == NAL_IDR) found = true
        }
        return found
    }

    fun extractSpsPps(data: ByteArray): ByteArray? {
        val chunks = mutableListOf<ByteArray>()
        forEachNalUnit(data) { start, type, end ->
            if (type == NAL_SPS || type == NAL_PPS) {
                chunks += data.copyOfRange(start, end)
            }
        }
        if (chunks.isEmpty()) return null
        val total = chunks.sumOf { it.size }
        val out = ByteArray(total)
        var offset = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, out, offset, chunk.size)
            offset += chunk.size
        }
        return out
    }

    inline fun forEachNalUnit(
        data: ByteArray,
        action: (startCodeOffset: Int, nalType: Int, nextNalOffset: Int) -> Unit,
    ) {
        val nalStarts = mutableListOf<Pair<Int, Int>>()
        var i = 0
        while (i < data.size - 3) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                val startCodeLen = when {
                    data[i + 2] == 1.toByte() -> 3
                    i + 3 < data.size && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte() -> 4
                    else -> {
                        i++
                        continue
                    }
                }
                val header = i + startCodeLen
                if (header < data.size) {
                    nalStarts.add(i to (data[header].toInt() and 0x1F))
                }
                i = header
            } else {
                i++
            }
        }
        for (idx in nalStarts.indices) {
            val (offset, type) = nalStarts[idx]
            val next = if (idx + 1 < nalStarts.size) nalStarts[idx + 1].first else data.size
            action(offset, type, next)
        }
    }
}

class AvcParameterSetCollector {
    private val lock = Any()
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null

    fun offer(frame: ByteArray) {
        synchronized(lock) {
            AvcNalParser.forEachNalUnit(frame) { start, type, end ->
                when (type) {
                    AvcNalParser.NAL_SPS -> sps = frame.copyOfRange(start, end)
                    AvcNalParser.NAL_PPS -> pps = frame.copyOfRange(start, end)
                }
            }
        }
    }

    fun complete(): ByteArray? {
        synchronized(lock) {
            val currentSps = sps ?: return null
            val currentPps = pps ?: return null
            return currentSps + currentPps
        }
    }

    fun reset() {
        synchronized(lock) {
            sps = null
            pps = null
        }
    }
}
