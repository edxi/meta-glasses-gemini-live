package com.metagemini.live.gallery

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class Yuv420PlaneCopyTest {

    @Test
    fun `copies I420 into strided flexible planes`() {
        val i420 = byteArrayOf(
            1, 2, 3, 4,
            10, 20,
        )
        val y = ByteBuffer.allocate(8)
        val u = ByteBuffer.allocate(4)
        val v = ByteBuffer.allocate(4)
        Yuv420PlaneCopy.copyI420ToPlanes(
            i420 = i420,
            width = 2,
            height = 2,
            yPlane = y,
            yRowStride = 4,
            yPixelStride = 1,
            uPlane = u,
            uRowStride = 2,
            uPixelStride = 2,
            vPlane = v,
            vRowStride = 2,
            vPixelStride = 2,
        )
        assertEquals(1, y.get(0).toInt())
        assertEquals(2, y.get(1).toInt())
        assertEquals(3, y.get(4).toInt())
        assertEquals(4, y.get(5).toInt())
        assertEquals(10, u.get(0).toInt())
        assertEquals(20, v.get(0).toInt())
    }
}
