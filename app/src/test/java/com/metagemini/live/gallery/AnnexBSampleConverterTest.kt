package com.metagemini.live.gallery

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnexBSampleConverterTest {

    @Test
    fun `muxer samples keep Annex-B start codes and can drop AVC parameter sets`() {
        val sps = byteArrayOf(0x67, 0x42)
        val pps = byteArrayOf(0x68, 0xCE.toByte())
        val idr = byteArrayOf(0x65, 0x11, 0x22)
        val annexB = startCode() + sps + startCode() + pps + startCode() + idr
        val converted = AnnexBSampleConverter.toMuxerAnnexBSample(annexB, dropParameterSets = true, isHevc = false)
        val expected = startCode() + idr
        assertArrayEquals(expected, converted)
        assertTrue(converted[0] == 0.toByte() && converted[3] == 1.toByte())
        assertEquals(3, AnnexBSampleConverter.splitNals(annexB).size)
    }

    @Test
    fun `HEVC muxer samples keep start codes after dropping VPS SPS PPS`() {
        val vps = byteArrayOf(0x40, 0x01)
        val sps = byteArrayOf(0x42, 0x01)
        val pps = byteArrayOf(0x44, 0x01)
        val irap = byteArrayOf(0x26, 0x11)
        val annexB = startCode() + vps + startCode() + sps + startCode() + pps + startCode() + irap
        val converted = AnnexBSampleConverter.toMuxerAnnexBSample(annexB, dropParameterSets = true, isHevc = true)
        assertArrayEquals(startCode() + irap, converted)
    }

    private fun startCode(): ByteArray = byteArrayOf(0, 0, 0, 1)
}
