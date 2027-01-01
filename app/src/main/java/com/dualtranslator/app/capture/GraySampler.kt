package com.dualtranslator.app.capture

import java.nio.ByteBuffer

object GraySampler {
    private const val GRID_SIZE = 64
    private const val SUB_SAMPLES = 2
    private const val SUB_DIVISOR = GRID_SIZE * SUB_SAMPLES * 2
    private const val CONTENT_START_ROW = 6
    private const val CONTENT_END_ROW = 57
    private const val DARK_PIXEL_MAX = 4

    fun sample(
        buf: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
    ): ByteArray {
        require(width > 0 && height > 0) { "Invalid frame size: ${width}x$height" }
        require(pixelStride >= 4 && rowStride >= width * pixelStride) {
            "Invalid strides: rowStride=$rowStride, pixelStride=$pixelStride, width=$width"
        }

        val out = ByteArray(GRID_SIZE * GRID_SIZE)
        val xCoords = IntArray(GRID_SIZE * SUB_SAMPLES)
        for (gx in 0 until GRID_SIZE) {
            for (sx in 0 until SUB_SAMPLES) {
                val numer = (gx * SUB_SAMPLES * 2 + (sx * 2 + 1)) * width
                xCoords[gx * SUB_SAMPLES + sx] = (numer / SUB_DIVISOR).coerceIn(0, width - 1)
            }
        }

        var outIndex = 0
        for (gy in 0 until GRID_SIZE) {
            val y0 = (((gy * SUB_SAMPLES * 2 + 1) * height) / SUB_DIVISOR).coerceIn(0, height - 1)
            val y1 = (((gy * SUB_SAMPLES * 2 + 3) * height) / SUB_DIVISOR).coerceIn(0, height - 1)
            val rowOffset0 = y0 * rowStride
            val rowOffset1 = y1 * rowStride

            for (gx in 0 until GRID_SIZE) {
                val x0 = xCoords[gx * SUB_SAMPLES]
                val x1 = xCoords[gx * SUB_SAMPLES + 1]
                val lumSum =
                    pixelLuminance(buf, rowOffset0 + x0 * pixelStride) +
                        pixelLuminance(buf, rowOffset0 + x1 * pixelStride) +
                        pixelLuminance(buf, rowOffset1 + x0 * pixelStride) +
                        pixelLuminance(buf, rowOffset1 + x1 * pixelStride)
                out[outIndex++] = ((lumSum + 2) shr 2).toByte()
            }
        }
        return out
    }

    fun isBlack(gray: ByteArray): Boolean {
        if (gray.size < GRID_SIZE * GRID_SIZE) return false
        var darkCount = 0
        val total = (CONTENT_END_ROW - CONTENT_START_ROW + 1) * GRID_SIZE
        for (row in CONTENT_START_ROW..CONTENT_END_ROW) {
            val rowBase = row * GRID_SIZE
            for (col in 0 until GRID_SIZE) {
                val value = gray[rowBase + col].toInt() and 0xFF
                if (value <= DARK_PIXEL_MAX) {
                    darkCount++
                }
            }
        }
        // 상·하단 시스템 바 영역을 제외한 본문 영역의 98% 이상이 어두울 때 보호 화면으로 본다.
        return darkCount * 100 >= total * 98
    }

    private fun pixelLuminance(buf: ByteBuffer, offset: Int): Int {
        val r = buf.get(offset).toInt() and 0xFF
        val g = buf.get(offset + 1).toInt() and 0xFF
        val b = buf.get(offset + 2).toInt() and 0xFF
        return (77 * r + 150 * g + 29 * b) shr 8
    }
}
