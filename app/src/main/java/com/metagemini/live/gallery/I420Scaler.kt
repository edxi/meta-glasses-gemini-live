package com.metagemini.live.gallery

/**
 * Nearest-neighbor I420 scaler that reuses caller-provided destination buffers.
 * Used to keep a locked H.264 track size when DAT changes resolution mid-recording.
 */
object I420Scaler {
    fun requiredSize(width: Int, height: Int): Int = width * height * 3 / 2

    fun scaleI420(
        src: ByteArray,
        srcW: Int,
        srcH: Int,
        dst: ByteArray,
        dstW: Int,
        dstH: Int,
    ) {
        require(srcW > 0 && srcH > 0 && dstW > 0 && dstH > 0) { "Invalid I420 dimensions" }
        require(srcW % 2 == 0 && srcH % 2 == 0 && dstW % 2 == 0 && dstH % 2 == 0) {
            "I420 dimensions must be even"
        }
        require(src.size >= requiredSize(srcW, srcH)) { "Source I420 buffer too small" }
        require(dst.size >= requiredSize(dstW, dstH)) { "Destination I420 buffer too small" }

        if (srcW == dstW && srcH == dstH) {
            System.arraycopy(src, 0, dst, 0, requiredSize(dstW, dstH))
            return
        }

        scalePlane(src, 0, srcW, srcH, dst, 0, dstW, dstH)
        val srcY = srcW * srcH
        val dstY = dstW * dstH
        val srcCW = srcW / 2
        val srcCH = srcH / 2
        val dstCW = dstW / 2
        val dstCH = dstH / 2
        scalePlane(src, srcY, srcCW, srcCH, dst, dstY, dstCW, dstCH)
        scalePlane(src, srcY + srcCW * srcCH, srcCW, srcCH, dst, dstY + dstCW * dstCH, dstCW, dstCH)
    }

    private fun scalePlane(
        src: ByteArray,
        srcOffset: Int,
        srcW: Int,
        srcH: Int,
        dst: ByteArray,
        dstOffset: Int,
        dstW: Int,
        dstH: Int,
    ) {
        for (y in 0 until dstH) {
            val srcY = (y * srcH) / dstH
            val srcRow = srcOffset + srcY * srcW
            val dstRow = dstOffset + y * dstW
            for (x in 0 until dstW) {
                val srcX = (x * srcW) / dstW
                dst[dstRow + x] = src[srcRow + srcX]
            }
        }
    }
}
