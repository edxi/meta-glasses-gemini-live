package com.metagemini.live.glasses

/**
 * Pure-JVM HEVC Annex-B helpers used by Meeting Preview decode and USB passthrough.
 *
 * DAT SDK compressed frames are Annex-B on Android (start-code delimited). Some stacks emit
 * length-prefixed NALs; [normalizeToAnnexB] converts those so ffplay/OBS and MediaCodec can
 * consume a single elementary-stream format.
 */
object HevcNalParser {

    const val NAL_VPS = 32
    const val NAL_SPS = 33
    const val NAL_PPS = 34
    const val NAL_IRAP_FIRST = 16
    const val NAL_IRAP_LAST = 21

    private val START_CODE = byteArrayOf(0, 0, 0, 1)

    fun looksLikeAnnexB(data: ByteArray): Boolean {
        if (data.size < 4) return false
        return startsWithStartCode(data, 0)
    }

    fun nalType(nalHeader: Byte): Int = (nalHeader.toInt() and 0x7E) shr 1

    fun isParameterSet(nalType: Int): Boolean {
        return nalType == NAL_VPS || nalType == NAL_SPS || nalType == NAL_PPS
    }

    fun isIrap(nalType: Int): Boolean = nalType in NAL_IRAP_FIRST..NAL_IRAP_LAST

    fun containsIrap(data: ByteArray): Boolean {
        var found = false
        forEachNalUnit(normalizeToAnnexB(data)) { _, type, _ ->
            if (isIrap(type)) found = true
        }
        return found
    }

    fun extractParameterSets(data: ByteArray): ByteArray? {
        val annexB = normalizeToAnnexB(data)
        val chunks = mutableListOf<ByteArray>()
        forEachNalUnit(annexB) { start, type, end ->
            if (isParameterSet(type)) {
                chunks += annexB.copyOfRange(start, end)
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

    /**
     * Returns Annex-B bytes. Already-Annex-B input is returned unchanged.
     * Length-prefixed (hvc1-style 4-byte big-endian lengths) input is rewritten with start codes.
     */
    fun normalizeToAnnexB(data: ByteArray): ByteArray {
        if (data.isEmpty() || looksLikeAnnexB(data)) return data
        val converted = convertLengthPrefixedToAnnexB(data) ?: return data
        return converted
    }

    fun convertLengthPrefixedToAnnexB(data: ByteArray): ByteArray? {
        if (data.size < 5) return null
        val nals = mutableListOf<ByteArray>()
        var offset = 0
        while (offset + 4 <= data.size) {
            val length = ((data[offset].toInt() and 0xFF) shl 24) or
                ((data[offset + 1].toInt() and 0xFF) shl 16) or
                ((data[offset + 2].toInt() and 0xFF) shl 8) or
                (data[offset + 3].toInt() and 0xFF)
            offset += 4
            if (length <= 0 || offset + length > data.size) return null
            nals += data.copyOfRange(offset, offset + length)
            offset += length
        }
        if (offset != data.size || nals.isEmpty()) return null
        val total = nals.sumOf { START_CODE.size + it.size }
        val out = ByteArray(total)
        var dst = 0
        for (nal in nals) {
            System.arraycopy(START_CODE, 0, out, dst, START_CODE.size)
            dst += START_CODE.size
            System.arraycopy(nal, 0, out, dst, nal.size)
            dst += nal.size
        }
        return out
    }

    fun startsWithStartCode(data: ByteArray, offset: Int): Boolean {
        if (offset + 2 >= data.size) return false
        if (data[offset] != 0.toByte() || data[offset + 1] != 0.toByte()) return false
        if (data[offset + 2] == 1.toByte()) return true
        return offset + 3 < data.size &&
            data[offset + 2] == 0.toByte() &&
            data[offset + 3] == 1.toByte()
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
                val nalHeaderOffset = i + startCodeLen
                // DAT may prefix VPS with a double start code (00000001 00000001 40 01 ...).
                if (nalHeaderOffset < data.size && !startsWithStartCode(data, nalHeaderOffset)) {
                    nalStarts.add(i to nalType(data[nalHeaderOffset]))
                }
                i = nalHeaderOffset
            } else {
                i++
            }
        }
        for (idx in nalStarts.indices) {
            val (offset, type) = nalStarts[idx]
            val nextOffset = if (idx + 1 < nalStarts.size) nalStarts[idx + 1].first else data.size
            action(offset, type, nextOffset)
        }
    }
}

/**
 * Collects the latest VPS/SPS/PPS so a decoder or USB client that joins mid-stream can start.
 */
class HevcParameterSetCollector {
    private val lock = Any()
    private val parameterSets = linkedMapOf<Int, ByteArray>()

    fun offer(frame: ByteArray) {
        val annexB = HevcNalParser.normalizeToAnnexB(frame)
        synchronized(lock) {
            HevcNalParser.forEachNalUnit(annexB) { start, type, end ->
                if (HevcNalParser.isParameterSet(type)) {
                    parameterSets[type] = annexB.copyOfRange(start, end)
                }
            }
        }
    }

    fun complete(): ByteArray? {
        synchronized(lock) {
            val vps = parameterSets[HevcNalParser.NAL_VPS] ?: return null
            val sps = parameterSets[HevcNalParser.NAL_SPS] ?: return null
            val pps = parameterSets[HevcNalParser.NAL_PPS] ?: return null
            return vps + sps + pps
        }
    }

    fun reset() {
        synchronized(lock) { parameterSets.clear() }
    }
}
