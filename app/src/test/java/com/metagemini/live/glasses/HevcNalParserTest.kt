package com.metagemini.live.glasses

import com.metagemini.live.streaming.UsbStreamClientGate
import com.metagemini.live.streaming.UsbVideoStreamServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HevcNalParserTest {

    @Test
    fun `normalize keeps Annex-B frames unchanged`() {
        val annexB = annexBNal(32, 0x40) + annexBNal(33, 0x42) + annexBNal(34, 0x44)
        assertTrue(HevcNalParser.looksLikeAnnexB(annexB))
        assertArrayEquals(annexB, HevcNalParser.normalizeToAnnexB(annexB))
    }

    @Test
    fun `length-prefixed NALs convert to Annex-B`() {
        val vps = byteArrayOf(0x40, 0x01, 0x0C)
        val lengthPrefixed = byteArrayOf(0, 0, 0, vps.size.toByte()) + vps
        val annexB = HevcNalParser.normalizeToAnnexB(lengthPrefixed)
        assertTrue(HevcNalParser.looksLikeAnnexB(annexB))
        assertArrayEquals(byteArrayOf(0, 0, 0, 1) + vps, annexB)
    }

    @Test
    fun `extractParameterSets collects VPS SPS PPS`() {
        val frame = annexBNal(32, 0x40) + annexBNal(33, 0x42) + annexBNal(34, 0x44) + annexBNal(19, 0x26)
        val csd = HevcNalParser.extractParameterSets(frame)
        assertNotNull(csd)
        assertTrue(HevcNalParser.containsIrap(frame))
        val collector = HevcParameterSetCollector()
        collector.offer(annexBNal(32, 0x40))
        collector.offer(annexBNal(33, 0x42))
        assertTrue(collector.complete() == null)
        collector.offer(annexBNal(34, 0x44))
        assertNotNull(collector.complete())
    }

    @Test
    fun `double start code before VPS still parses`() {
        val frame = byteArrayOf(0, 0, 0, 1) + annexBNal(32, 0x40)
        val csd = HevcNalParser.extractParameterSets(frame)
        assertNotNull(csd)
    }

    @Test
    fun `usb client waits for keyframe after connect`() {
        val gate = UsbStreamClientGate()
        val config = annexBNal(32, 0x40)
        val delta = annexBNal(1, 0x02)
        val key = annexBNal(19, 0x26)
        assertTrue(gate.shouldSend(config, isCodecConfig = true, isKeyframe = false))
        assertFalse(gate.shouldSend(delta, isCodecConfig = false, isKeyframe = false))
        assertTrue(gate.shouldSend(key, isCodecConfig = false, isKeyframe = true))
        assertTrue(gate.shouldSend(delta, isCodecConfig = false, isKeyframe = false))
        gate.onClientConnected()
        assertFalse(gate.shouldSend(delta, isCodecConfig = false, isKeyframe = false))
    }

    @Test
    fun `avc IDR detection finds nal type 5`() {
        val idr = byteArrayOf(0, 0, 0, 1, 0x65, 0x11)
        val p = byteArrayOf(0, 0, 0, 1, 0x41, 0x11)
        assertTrue(UsbVideoStreamServer.looksLikeAvcIdr(idr))
        assertFalse(UsbVideoStreamServer.looksLikeAvcIdr(p))
    }

    @Test
    fun `avc collector caches SPS and PPS`() {
        val collector = com.metagemini.live.streaming.AvcParameterSetCollector()
        collector.offer(byteArrayOf(0, 0, 0, 1, 0x67, 0x11))
        assertTrue(collector.complete() == null)
        collector.offer(byteArrayOf(0, 0, 0, 1, 0x68, 0x11))
        assertNotNull(collector.complete())
    }

    private fun annexBNal(type: Int, header: Int): ByteArray {
        val nalHeader = ((type shl 1) and 0x7E) or (header and 0x81)
        return byteArrayOf(0, 0, 0, 1, nalHeader.toByte(), 0x01)
    }
}
