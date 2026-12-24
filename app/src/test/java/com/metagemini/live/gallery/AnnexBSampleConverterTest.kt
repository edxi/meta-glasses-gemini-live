package com.metagemini.live.gallery

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class AnnexBSampleConverterTest {

    @Test
    fun `converts Annex-B NALs to length-prefixed samples and can drop AVC parameter sets`() {
        val sps = byteArrayOf(0x67, 0x42)
        val pps = byteArrayOf(0x68, 0xCE.toByte())
        val idr = byteArrayOf(0x65, 0x11, 0x22)
        val annexB = startCode() + sps + startCode() + pps + startCode() + idr
        val converted = AnnexBSampleConverter.toLengthPrefixed(annexB, dropParameterSets = true, isHevc = false)
        val expected = byteArrayOf(0, 0, 0, idr.size.toByte()) + idr
        assertArrayEquals(expected, converted)
        assertEquals(3, AnnexBSampleConverter.splitNals(annexB).size)
    }

    private fun startCode(): ByteArray = byteArrayOf(0, 0, 0, 1)
}
