package com.metagemini.live.gallery

/**
 * Converts Annex-B access units into length-prefixed NAL samples for MediaMuxer MP4 tracks.
 * Parameter-set NALs can be stripped because they belong in the track CSD.
 */
object AnnexBSampleConverter {

    fun toLengthPrefixed(
        annexB: ByteArray,
        dropParameterSets: Boolean = false,
        isHevc: Boolean = false,
    ): ByteArray {
        val nals = splitNals(annexB)
        if (nals.isEmpty()) return annexB
        val kept = if (!dropParameterSets) {
            nals
        } else {
            nals.filterNot { nal -> isParameterSet(nal, isHevc) }
        }
        if (kept.isEmpty()) return ByteArray(0)
        val total = kept.sumOf { 4 + it.size }
        val out = ByteArray(total)
        var offset = 0
        for (nal in kept) {
            out[offset] = ((nal.size ushr 24) and 0xFF).toByte()
            out[offset + 1] = ((nal.size ushr 16) and 0xFF).toByte()
            out[offset + 2] = ((nal.size ushr 8) and 0xFF).toByte()
            out[offset + 3] = (nal.size and 0xFF).toByte()
            System.arraycopy(nal, 0, out, offset + 4, nal.size)
            offset += 4 + nal.size
        }
        return out
    }

    fun splitNals(data: ByteArray): List<ByteArray> {
        if (data.isEmpty()) return emptyList()
        if (!looksLikeAnnexB(data)) {
            return listOf(data)
        }
        val starts = mutableListOf<Int>()
        var i = 0
        while (i < data.size - 3) {
            val startCodeLen = startCodeLength(data, i)
            if (startCodeLen > 0) {
                starts += i + startCodeLen
                i += startCodeLen
            } else {
                i++
            }
        }
        if (starts.isEmpty()) return emptyList()
        val nals = mutableListOf<ByteArray>()
        for (idx in starts.indices) {
            val start = starts[idx]
            val end = if (idx + 1 < starts.size) {
                nalEndBeforeStartCode(data, starts[idx + 1])
            } else {
                data.size
            }
            if (end > start) {
                nals += data.copyOfRange(start, end)
            }
        }
        return nals
    }

    private fun isParameterSet(nal: ByteArray, isHevc: Boolean): Boolean {
        if (nal.isEmpty()) return false
        return if (isHevc) {
            val type = (nal[0].toInt() and 0x7E) shr 1
            type == 32 || type == 33 || type == 34
        } else {
            val type = nal[0].toInt() and 0x1F
            type == 7 || type == 8
        }
    }

    private fun looksLikeAnnexB(data: ByteArray): Boolean {
        return startCodeLength(data, 0) > 0
    }

    private fun startCodeLength(data: ByteArray, offset: Int): Int {
        if (offset + 2 >= data.size) return 0
        if (data[offset] != 0.toByte() || data[offset + 1] != 0.toByte()) return 0
        if (data[offset + 2] == 1.toByte()) return 3
        return if (offset + 3 < data.size &&
            data[offset + 2] == 0.toByte() &&
            data[offset + 3] == 1.toByte()
        ) {
            4
        } else {
            0
        }
    }

    private fun nalEndBeforeStartCode(data: ByteArray, nextNalStart: Int): Int {
        var end = nextNalStart
        while (end > 0 && data[end - 1] == 0.toByte()) {
            end--
        }
        // nextNalStart already skipped the start code; walk back over 00 00 01 or 00 00 00 01
        val startCodeBegin = when {
            nextNalStart >= 4 &&
                data[nextNalStart - 4] == 0.toByte() &&
                data[nextNalStart - 3] == 0.toByte() &&
                data[nextNalStart - 2] == 0.toByte() &&
                data[nextNalStart - 1] == 1.toByte() -> nextNalStart - 4
            nextNalStart >= 3 &&
                data[nextNalStart - 3] == 0.toByte() &&
                data[nextNalStart - 2] == 0.toByte() &&
                data[nextNalStart - 1] == 1.toByte() -> nextNalStart - 3
            else -> nextNalStart
        }
        return startCodeBegin
    }
}
