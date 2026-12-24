package com.metagemini.live.gallery

import java.nio.ByteBuffer

/**
 * Copies planar I420 into encoder Image planes while honoring row/pixel strides.
 * Used when MediaTek/Xiaomi H.264 encoders expose COLOR_FormatYUV420Flexible.
 */
object Yuv420PlaneCopy {
    fun copyI420ToPlanes(
        i420: ByteArray,
        width: Int,
        height: Int,
        yPlane: ByteBuffer,
        yRowStride: Int,
        yPixelStride: Int,
        uPlane: ByteBuffer,
        uRowStride: Int,
        uPixelStride: Int,
        vPlane: ByteBuffer,
        vRowStride: Int,
        vPixelStride: Int,
    ) {
        val frameSize = width * height
        val chromaWidth = width / 2
        val chromaHeight = height / 2
        require(i420.size >= frameSize * 3 / 2) { "I420 buffer too small" }
        copyPlane(
            src = i420,
            srcOffset = 0,
            srcRowStride = width,
            width = width,
            height = height,
            dst = yPlane,
            dstRowStride = yRowStride,
            dstPixelStride = yPixelStride,
        )
        copyPlane(
            src = i420,
            srcOffset = frameSize,
            srcRowStride = chromaWidth,
            width = chromaWidth,
            height = chromaHeight,
            dst = uPlane,
            dstRowStride = uRowStride,
            dstPixelStride = uPixelStride,
        )
        copyPlane(
            src = i420,
            srcOffset = frameSize + frameSize / 4,
            srcRowStride = chromaWidth,
            width = chromaWidth,
            height = chromaHeight,
            dst = vPlane,
            dstRowStride = vRowStride,
            dstPixelStride = vPixelStride,
        )
    }

    fun copyPlane(
        src: ByteArray,
        srcOffset: Int,
        srcRowStride: Int,
        width: Int,
        height: Int,
        dst: ByteBuffer,
        dstRowStride: Int,
        dstPixelStride: Int,
    ) {
        val dstDup = dst.duplicate()
        for (row in 0 until height) {
            val srcRow = srcOffset + row * srcRowStride
            val dstRow = row * dstRowStride
            if (dstPixelStride == 1) {
                dstDup.position(dstRow)
                dstDup.put(src, srcRow, width)
            } else {
                for (col in 0 until width) {
                    dstDup.put(dstRow + col * dstPixelStride, src[srcRow + col])
                }
            }
        }
    }
}
