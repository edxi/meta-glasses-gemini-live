package com.metagemini.live.streaming

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

class UsbVideoStreamServerTest {

    @Test
    fun `server binds to loopback only`() {
        val server = UsbVideoStreamServer(port = 0)
        try {
            assertTrue(server.start().isSuccess)
            val address = server.boundAddress
            assertTrue(address != null && address.isLoopbackAddress)
            Socket().use { socket ->
                socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), server.boundPort), 1000)
                assertTrue(socket.isConnected)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `slow client does not block frame offers`() {
        val server = UsbVideoStreamServer(port = 0)
        val slow = Socket()
        try {
            assertTrue(server.start().isSuccess)
            slow.connect(InetSocketAddress("127.0.0.1", server.boundPort), 1000)
            waitForClients(server, 1)

            val key = hevcNal(19)
            val started = System.nanoTime()
            repeat(80) {
                server.offerHevc(key, isCodecConfig = false)
            }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("offerHevc blocked for ${elapsedMs}ms", elapsedMs < 750)
        } finally {
            runCatching { slow.close() }
            server.stop()
        }
    }

    @Test
    fun `new HEVC client receives seeded CSD before live frames`() {
        val server = UsbVideoStreamServer(port = 0)
        val csd = hevcNal(32) + hevcNal(33) + hevcNal(34)
        val key = hevcNal(19)
        try {
            assertTrue(server.start().isSuccess)
            server.seedHevcCsd(csd)
            Socket().use { socket ->
                socket.soTimeout = 2000
                socket.connect(InetSocketAddress("127.0.0.1", server.boundPort), 1000)
                waitForClients(server, 1)
                val first = readAtLeast(socket, csd.size)
                assertArrayEquals(csd, first.copyOf(csd.size))
                server.offerHevc(hevcNal(1), isCodecConfig = false)
                server.offerHevc(key, isCodecConfig = false)
                val next = readAtLeast(socket, key.size)
                assertTrue(next.isNotEmpty())
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `new H264 client receives cached SPS PPS before IDR`() {
        val server = UsbVideoStreamServer(port = 0)
        val sps = avcNal(7)
        val pps = avcNal(8)
        val idr = avcNal(5)
        try {
            assertTrue(server.start().isSuccess)
            server.offerH264(sps, isCodecConfig = true)
            server.offerH264(pps, isCodecConfig = true)
            Socket().use { socket ->
                socket.soTimeout = 2000
                socket.connect(InetSocketAddress("127.0.0.1", server.boundPort), 1000)
                waitForClients(server, 1)
                val csd = sps + pps
                val first = readAtLeast(socket, csd.size)
                assertArrayEquals(csd, first.copyOf(csd.size))
                server.offerH264(avcNal(1), isCodecConfig = false)
                server.offerH264(idr, isCodecConfig = false)
                val next = readAtLeast(socket, idr.size)
                assertTrue(next.isNotEmpty())
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `USB start mid-stream can be seeded from a stream-scoped collector`() {
        val collector = com.metagemini.live.glasses.HevcParameterSetCollector()
        collector.offer(hevcNal(32))
        collector.offer(hevcNal(33))
        collector.offer(hevcNal(34))
        val csd = collector.complete()
        assertTrue(csd != null)

        val server = UsbVideoStreamServer(port = 0)
        try {
            assertTrue(server.start().isSuccess)
            server.seedHevcCsd(csd!!)
            assertArrayEquals(csd, server.currentHevcCsd())
            Socket().use { socket ->
                socket.soTimeout = 2000
                socket.connect(InetSocketAddress("127.0.0.1", server.boundPort), 1000)
                waitForClients(server, 1)
                val first = readAtLeast(socket, csd.size)
                assertArrayEquals(csd, first.copyOf(csd.size))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `server can stop and restart without leaking the listen socket`() {
        val server = UsbVideoStreamServer(port = 0)
        assertTrue(server.start().isSuccess)
        val firstPort = server.boundPort
        server.stop()
        assertFalse(server.snapshot.value.isRunning)

        val restarted = UsbVideoStreamServer(port = firstPort)
        try {
            assertTrue(restarted.start().isSuccess)
            assertEquals(firstPort, restarted.boundPort)
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", restarted.boundPort), 1000)
                assertTrue(socket.isConnected)
            }
        } finally {
            restarted.stop()
        }
    }

    private fun waitForClients(server: UsbVideoStreamServer, count: Int) {
        val deadline = System.currentTimeMillis() + 2000
        while (System.currentTimeMillis() < deadline) {
            if (server.snapshot.value.clientCount >= count) return
            Thread.sleep(20)
        }
        throw AssertionError("Timed out waiting for $count USB client(s)")
    }

    private fun readAtLeast(socket: Socket, minBytes: Int): ByteArray {
        val input = socket.getInputStream()
        val buffer = ByteArray(minBytes.coerceAtLeast(64) * 4)
        var total = 0
        while (total < minBytes) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read < 0) break
            total += read
        }
        return buffer.copyOf(total)
    }

    private fun hevcNal(type: Int): ByteArray {
        val header = ((type shl 1) and 0x7E)
        return byteArrayOf(0, 0, 0, 1, header.toByte(), 0x01)
    }

    private fun avcNal(type: Int): ByteArray {
        return byteArrayOf(0, 0, 0, 1, type.toByte(), 0x11)
    }
}
