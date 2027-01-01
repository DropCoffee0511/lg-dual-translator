package com.dualtranslator.app.capture

import java.nio.ByteBuffer
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GraySamplerTest {

    @Test
    fun whiteBufferWithRowPaddingSamplesToAll255() {
        val width = 128
        val height = 128
        val pixelStride = 4
        val padding = 64
        val rowStride = width * pixelStride + padding
        val buf = ByteBuffer.allocate(rowStride * height)

        for (y in 0 until height) {
            val rowStart = y * rowStride
            for (x in 0 until width) {
                val p = rowStart + x * pixelStride
                buf.put(p, 255.toByte())
                buf.put(p + 1, 255.toByte())
                buf.put(p + 2, 255.toByte())
                buf.put(p + 3, 255.toByte())
            }
            for (pad in (width * pixelStride) until rowStride) {
                buf.put(rowStart + pad, 0.toByte())
            }
        }

        val gray = GraySampler.sample(buf, width, height, rowStride, pixelStride)
        assertEquals(4096, gray.size)
        for (i in gray.indices) {
            val v = gray[i].toInt() and 0xFF
            assertTrue("Expected 255(±1) at index $i but got $v", abs(v - 255) <= 1)
        }
    }

    @Test
    fun leftHalfWhiteProduces32WhiteAnd32BlackPerRow() {
        val width = 128
        val height = 128
        val pixelStride = 4
        val rowStride = width * pixelStride + 48
        val buf = ByteBuffer.allocate(rowStride * height)

        for (y in 0 until height) {
            val rowStart = y * rowStride
            for (x in 0 until width) {
                val p = rowStart + x * pixelStride
                val c = if (x < 64) 255.toByte() else 0.toByte()
                buf.put(p, c)
                buf.put(p + 1, c)
                buf.put(p + 2, c)
                buf.put(p + 3, 255.toByte())
            }
            for (pad in (width * pixelStride) until rowStride) {
                buf.put(rowStart + pad, 255.toByte())
            }
        }

        val gray = GraySampler.sample(buf, width, height, rowStride, pixelStride)
        assertEquals(4096, gray.size)
        for (gy in 0 until 64) {
            for (gx in 0 until 32) {
                val v = gray[gy * 64 + gx].toInt() and 0xFF
                assertTrue("Row $gy col $gx expected 255(±1) but got $v", abs(v - 255) <= 1)
            }
            for (gx in 32 until 64) {
                val v = gray[gy * 64 + gx].toInt() and 0xFF
                assertEquals("Row $gy col $gx expected 0", 0, v)
            }
        }
    }

    @Test
    fun garbageInRowStridePaddingDoesNotLeakIntoOutput() {
        val width = 128
        val height = 128
        val pixelStride = 4
        val rowStride = width * pixelStride + 96
        // 마지막 행 뒤에 패딩이 없는 실제 ImageReader 버퍼 크기도 정상 처리해야 한다.
        val buf = ByteBuffer.allocate((height - 1) * rowStride + width * pixelStride)

        for (y in 0 until height) {
            val rowStart = y * rowStride
            for (x in 0 until width) {
                val p = rowStart + x * pixelStride
                buf.put(p, 0.toByte())
                buf.put(p + 1, 0.toByte())
                buf.put(p + 2, 0.toByte())
                buf.put(p + 3, 255.toByte())
            }
            if (y < height - 1) {
                for (pad in (width * pixelStride) until rowStride) {
                    buf.put(rowStart + pad, 255.toByte())
                }
            }
        }

        val gray = GraySampler.sample(buf, width, height, rowStride, pixelStride)
        for (i in gray.indices) {
            assertEquals("Garbage leaked at index $i", 0, gray[i].toInt() and 0xFF)
        }
    }

    @Test
    fun isBlackIgnoresSystemBarRowsAndDetectsProtectedCenter() {
        val gray = ByteArray(64 * 64)
        for (row in 0..5) {
            for (col in 0 until 64) {
                gray[row * 64 + col] = 255.toByte()
            }
        }
        for (row in 6..57) {
            for (col in 0 until 64) {
                gray[row * 64 + col] = 4.toByte()
            }
        }
        for (row in 58..63) {
            for (col in 0 until 64) {
                gray[row * 64 + col] = 255.toByte()
            }
        }

        assertTrue(GraySampler.isBlack(gray))

        // 가운데(52 * 64 = 3328픽셀)의 약 5%(167개)를 흰색으로 바꾸면 거짓이어야 한다.
        val centerStart = 6 * 64
        val fivePercentCount = (52 * 64 * 5) / 100 + 1
        for (i in 0 until fivePercentCount) {
            gray[centerStart + i] = 255.toByte()
        }
        assertFalse(GraySampler.isBlack(gray))
    }

    @Test
    fun isBlackHonors98PercentBoundaryAndPreservesBufferPosition() {
        val gray = ByteArray(64 * 64)
        val centerStart = 6 * 64
        // 3328픽셀 중 66개만 밝으면 3262 / 3328 = 98.0168% >= 98% → 참
        for (i in 0 until 66) {
            gray[centerStart + i] = 200.toByte()
        }
        assertTrue(GraySampler.isBlack(gray))

        // 67개가 밝으면 3261 / 3328 = 97.9867% < 98% → 거짓
        gray[centerStart + 66] = 200.toByte()
        assertFalse(GraySampler.isBlack(gray))

        val buf = ByteBuffer.allocate(64 * 64 * 4)
        buf.position(12)
        GraySampler.sample(buf, 64, 64, 64 * 4, 4)
        assertEquals(12, buf.position())
    }
}
