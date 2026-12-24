package com.metagemini.live.gallery

import org.junit.Assert.assertEquals
import org.junit.Test

class I420ScalerTest {

    @Test
    fun `scales 504x896 to 720x1280 with correct plane sizes`() {
        val src = filledI420(504, 896, y = 40, u = 80, v = 120)
        val dst = ByteArray(I420Scaler.requiredSize(720, 1280))
        I420Scaler.scaleI420(src, 504, 896, dst, 720, 1280)
        assertEquals(720 * 1280 * 3 / 2, dst.size)
        assertEquals(40, dst[0].toInt() and 0xFF)
        assertEquals(80, dst[720 * 1280].toInt() and 0xFF)
        assertEquals(120, dst[720 * 1280 + (720 * 1280) / 4].toInt() and 0xFF)
    }

    @Test
    fun `scales 720x1280 to 504x896 and preserves constant pixels`() {
        val src = filledI420(720, 1280, y = 17, u = 33, v = 49)
        val dst = ByteArray(I420Scaler.requiredSize(504, 896))
        I420Scaler.scaleI420(src, 720, 1280, dst, 504, 896)
        assertEquals(504 * 896 * 3 / 2, dst.size)
        assertEquals(17, dst[10].toInt() and 0xFF)
        assertEquals(33, dst[504 * 896 + 3].toInt() and 0xFF)
        assertEquals(49, dst[504 * 896 + (504 * 896) / 4 + 3].toInt() and 0xFF)
    }

    @Test
    fun `same-size scale copies pixels unchanged`() {
        val src = filledI420(4, 4, y = 9, u = 8, v = 7)
        src[1] = 11
        val dst = ByteArray(I420Scaler.requiredSize(4, 4))
        I420Scaler.scaleI420(src, 4, 4, dst, 4, 4)
        assertEquals(11, dst[1].toInt() and 0xFF)
        assertEquals(9, dst[0].toInt() and 0xFF)
    }

    private fun filledI420(width: Int, height: Int, y: Int, u: Int, v: Int): ByteArray {
        val frame = width * height
        val out = ByteArray(frame * 3 / 2)
        out.fill(y.toByte(), 0, frame)
        out.fill(u.toByte(), frame, frame + frame / 4)
        out.fill(v.toByte(), frame + frame / 4, out.size)
        return out
    }
}
