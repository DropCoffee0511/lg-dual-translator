package com.dualtranslator.app.ocr

import android.graphics.Bitmap
import com.dualtranslator.app.core.Box
import com.dualtranslator.app.core.OcrLine
import com.dualtranslator.app.core.OcrSymbol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuantityUnitRecoveringOcrEngineTest {

    private fun fakeOcr(block: suspend (Bitmap) -> List<OcrLine>): OcrEngine = object : OcrEngine {
        override suspend fun recognize(bitmap: Bitmap): List<OcrLine> = block(bitmap)
    }

    companion object {
        private fun allocateDummyBitmap(): Bitmap {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
            val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
            return allocate.invoke(unsafe, Bitmap::class.java) as Bitmap
        }
    }

    private class FakeStripCropper(
        private val imageWidth: Int = 1080,
        private val imageHeight: Int = 2340,
        private val reuseOriginalAs1x: Boolean = false,
    ) : QuantityUnitRecoveringOcrEngine.StripCropper {
        val croppedBoxes = mutableListOf<Box>()
        val releasedBitmaps = mutableListOf<Bitmap>()
        var releaseCount = 0

        override fun imageSize(bitmap: Bitmap): Pair<Int, Int> = imageWidth to imageHeight

        override fun crop1xAnd2x(
            bitmap: Bitmap,
            cropBox: Box,
        ): QuantityUnitRecoveringOcrEngine.CroppedStrips {
            croppedBoxes += cropBox
            val bmp1x = if (reuseOriginalAs1x) bitmap else allocateDummyBitmap()
            val bmp2x = allocateDummyBitmap()
            return QuantityUnitRecoveringOcrEngine.CroppedStrips(
                bitmap1x = bmp1x,
                bitmap2x = bmp2x,
                padLeft1x = 0,
                padTop1x = 0,
            )
        }

        override fun release(
            strips: QuantityUnitRecoveringOcrEngine.CroppedStrips,
            bitmap3x: Bitmap?,
            original: Bitmap,
        ) {
            releaseCount++
            if (bitmap3x != null &&
                bitmap3x !== original &&
                bitmap3x !== strips.bitmap1x &&
                bitmap3x !== strips.bitmap2x
            ) {
                releasedBitmaps += bitmap3x
            }
            if (strips.bitmap2x !== original && strips.bitmap2x !== strips.bitmap1x) {
                releasedBitmaps += strips.bitmap2x
            }
            if (strips.bitmap1x !== original) {
                releasedBitmaps += strips.bitmap1x
            }
        }

        override fun scale3x(strips: QuantityUnitRecoveringOcrEngine.CroppedStrips): Bitmap {
            scaled3xCount++
            return allocateDummyBitmap()
        }

        var scaled3xCount = 0
    }

    private fun suspiciousTenPlus(top: Int): OcrLine = OcrLine(
        text = "已售10+",
        box = Box(200, top, 544, top + 80),
        symbols = listOf(
            OcrSymbol("已", Box(200, top, 260, top + 80)),
            OcrSymbol("售", Box(260, top, 321, top + 80)),
            OcrSymbol("1", Box(321, top, 377, top + 80)),
            OcrSymbol("0", Box(377, top, 473, top + 80)),
            OcrSymbol("+", Box(473, top, 544, top + 80)),
        ),
    )

    private fun suspiciousHundredPlus(top: Int): OcrLine = OcrLine(
        text = "月销100+",
        box = Box(70, top, 206, top + 26),
        symbols = listOf(
            OcrSymbol("月", Box(70, top, 94, top + 26)),
            OcrSymbol("销", Box(94, top, 119, top + 26)),
            OcrSymbol("1", Box(119, top, 135, top + 26)),
            OcrSymbol("0", Box(135, top, 152, top + 26)),
            OcrSymbol("0", Box(152, top, 183, top + 26)),
            OcrSymbol("+", Box(183, top, 206, top + 26)),
        ),
    )

    private fun genuineTenPlus(top: Int): OcrLine = OcrLine(
        text = "已售10+",
        box = Box(140, top, 370, top + 60),
        symbols = listOf(
            OcrSymbol("已", Box(140, top, 190, top + 60)),
            OcrSymbol("售", Box(192, top, 242, top + 60)),
            OcrSymbol("1", Box(246, top, 283, top + 60)),
            OcrSymbol("0", Box(292, top, 333, top + 60)),
            OcrSymbol("+", Box(342, top, 370, top + 60)),
        ),
    )

    @Test
    fun performsZeroExtraRecognitionsWhenNoLineIsSuspicious() = runBlocking {
        val original = allocateDummyBitmap()
        var reReadCalls = 0
        val delegate = fakeOcr { listOf(genuineTenPlus(top = 100), OcrLine("包邮", Box(0, 200, 120, 240))) }
        val reReader = fakeOcr {
            reReadCalls++
            emptyList()
        }
        val cropper = FakeStripCropper()
        val engine = QuantityUnitRecoveringOcrEngine(delegate, reReader, cropper)

        val result = engine.recognize(original)

        assertEquals(listOf("已售10+", "包邮"), result.map { it.text })
        assertEquals(0, reReadCalls)
        assertTrue(cropper.croppedBoxes.isEmpty())
    }

    @Test
    fun recoversWhenBothScalesAgreeAndKeepsFirstReadWhenDisagreeingOrGarbled() = runBlocking {
        val original = allocateDummyBitmap()
        val delegate = fakeOcr {
            listOf(
                suspiciousTenPlus(top = 100),
                suspiciousHundredPlus(top = 240),
                suspiciousTenPlus(top = 360),
                suspiciousTenPlus(top = 500),
            )
        }
        val responses = ArrayDeque(
            listOf(
                // 1번 줄: 1배·2배 모두 W/w 일치 -> 복원
                listOf(OcrLine("已售10w+", Box(10, 10, 200, 70))),
                listOf(OcrLine("已售10W+", Box(20, 20, 400, 140))),
                // 2번 줄: 1배·2배(가장자리 | 포함) 모두 万 일치 -> 복원
                listOf(OcrLine("月销100万+", Box(10, 10, 160, 40))),
                listOf(OcrLine("|月销100万+", Box(20, 20, 320, 80))),
                // 3번 줄: 1배가 10WN+ 오독, 2배만 성공 -> 3배도 오독이면 첫 읽기 유지
                listOf(OcrLine("已售10WN+", Box(10, 10, 200, 70))),
                listOf(OcrLine("已售10W+", Box(20, 20, 400, 140))),
                listOf(OcrLine("已售10WN+", Box(30, 30, 600, 210))),
                // 4번 줄: 1배는 단위 누락, 2배만 성공 -> 3배도 단위 누락이면 첫 읽기 유지
                listOf(OcrLine("已售10+", Box(10, 10, 200, 70))),
                listOf(OcrLine("已售10W+", Box(20, 20, 400, 140))),
                listOf(OcrLine("已售10+", Box(30, 30, 600, 210))),
            ),
        )
        val reReader = fakeOcr { responses.removeFirst() }
        val cropper = FakeStripCropper()

        val result = QuantityUnitRecoveringOcrEngine(delegate, reReader, cropper).recognize(original)

        assertEquals(
            listOf("已售10W+", "月销100万+", "已售10+", "已售10+"),
            result.map { it.text },
        )
        assertEquals(2, cropper.scaled3xCount)
        assertEquals(4, cropper.releaseCount)
        assertEquals(10, cropper.releasedBitmaps.size)
        assertFalse(cropper.releasedBitmaps.any { it === original })
    }

    @Test
    fun recoversDecimalWithThreeXFallbackSkipsThreeXWhenBothLackUnitAndHandlesTraditional() = runBlocking {
        val original = allocateDummyBitmap()
        // 실측 1: 月銷100+ (정리 후 月销100+, 칸은 번체 銷)
        val traditionalSales = OcrLine(
            text = "月销100+",
            box = Box(62, 10, 232, 44),
            symbols = listOf(
                OcrSymbol("月", Box(62, 10, 107, 44)),
                OcrSymbol("銷", Box(107, 10, 135, 44)),
                OcrSymbol("1", Box(135, 10, 154, 44)),
                OcrSymbol("0", Box(154, 10, 173, 44)),
                OcrSymbol("0", Box(173, 10, 207, 44)),
                OcrSymbol("+", Box(207, 10, 232, 44)),
            ),
        )
        // 실측 2: 已售1.2+ (1배 已售1.2万+, 2배 已售1.2+, 3배 已售1.2万+)
        val decimalMissingWan = OcrLine(
            text = "已售1.2+",
            box = Box(80, 100, 267, 139),
            symbols = listOf(
                OcrSymbol("已", Box(80, 100, 117, 139)),
                OcrSymbol("售", Box(117, 100, 154, 139)),
                OcrSymbol("1", Box(154, 100, 172, 139)),
                OcrSymbol(".", Box(172, 100, 186, 139)),
                OcrSymbol("2", Box(186, 100, 233, 139)),
                OcrSymbol("+", Box(233, 100, 267, 139)),
            ),
        )
        // 진짜 已售1.2+ (1배 已售1.2, 2배 已售1.2 -> 둘 다 단위가 없으므로 3배를 읽지 않아야 함)
        val genuineDecimal = decimalMissingWan.copy(box = Box(80, 200, 267, 239))

        val delegate = fakeOcr { listOf(traditionalSales, decimalMissingWan, genuineDecimal) }
        val responses = ArrayDeque(
            listOf(
                // traditionalSales: 1배 간체, 2배 번체 -> 2번만으로 일치, 3배 호출 안 함
                listOf(OcrLine("月销100万+", Box(10, 10, 180, 40))),
                listOf(OcrLine("月銷100万+", Box(20, 20, 360, 80))),
                // decimalMissingWan: 1배 단위 있음, 2배 단위 없음 -> 3배 읽어서 2/3 일치로 복원
                listOf(OcrLine("已售1.2万+", Box(10, 10, 200, 45))),
                listOf(OcrLine("已售1.2+", Box(20, 20, 400, 90))),
                listOf(OcrLine("已售1.2万+", Box(30, 30, 600, 135))),
                // genuineDecimal: 1배 '已售1.2', 2배 '已售1.2' -> 둘 다 단위 없으므로 여기서 멈추고 아래 3배 응답은 소비되지 않아야 함
                listOf(OcrLine("已售1.2", Box(10, 10, 200, 45))),
                listOf(OcrLine("已售1.2", Box(20, 20, 400, 90))),
                listOf(OcrLine("已售1.2+", Box(30, 30, 600, 135))),
            ),
        )
        var reReadCalls = 0
        val reReader = fakeOcr {
            reReadCalls++
            responses.removeFirst()
        }
        val cropper = FakeStripCropper()

        val result = QuantityUnitRecoveringOcrEngine(delegate, reReader, cropper).recognize(original)

        assertEquals(listOf("月销100万+", "已售1.2万+", "已售1.2+"), result.map { it.text })
        assertEquals(1, cropper.scaled3xCount)
        assertEquals(7, reReadCalls) // 2 + 3 + 2 (세 번째 줄은 3배를 읽지 않음)
        assertEquals(1, responses.size)
        assertEquals(7, cropper.releasedBitmaps.size)
    }

    @Test
    fun limitsReReadsToAtMostFourSuspiciousLinesAndNeverReleasesOriginalBitmap() = runBlocking {
        val original = allocateDummyBitmap()
        val sixSuspicious = (0 until 6).map { index -> suspiciousTenPlus(top = 100 + index * 120) }
        var reReadCalls = 0
        val delegate = fakeOcr { sixSuspicious }
        val reReader = fakeOcr {
            reReadCalls++
            listOf(OcrLine("已售10W+", Box(10, 10, 200, 70)))
        }
        val cropper = FakeStripCropper(reuseOriginalAs1x = true)
        val engine = QuantityUnitRecoveringOcrEngine(delegate, reReader, cropper)

        val result = engine.recognize(original)

        assertEquals(4, cropper.croppedBoxes.size)
        assertEquals(8, reReadCalls)
        assertEquals(
            listOf("已售10W+", "已售10W+", "已售10W+", "已售10W+", "已售10+", "已售10+"),
            result.map { it.text },
        )
        assertEquals(4, cropper.releaseCount)
        assertFalse(cropper.releasedBitmaps.any { it === original })
        assertEquals(4, cropper.releasedBitmaps.size)
    }

    @Test
    fun fallsBackToFirstReadOnReReadErrorAndRethrowsCancellationWhileReleasingStrips() = runBlocking {
        val original = allocateDummyBitmap()
        val delegate = fakeOcr { listOf(suspiciousTenPlus(top = 100)) }
        val failingReReader = fakeOcr { throw IllegalStateException("ocr 실패") }
        val failCropper = FakeStripCropper()

        val fallback = QuantityUnitRecoveringOcrEngine(delegate, failingReReader, failCropper).recognize(original)
        assertEquals(listOf("已售10+"), fallback.map { it.text })
        assertEquals(1, failCropper.releaseCount)
        assertEquals(2, failCropper.releasedBitmaps.size)

        val cancellingReReader = fakeOcr { throw CancellationException("취소") }
        val cancelCropper = FakeStripCropper()
        var cancelled: CancellationException? = null
        try {
            QuantityUnitRecoveringOcrEngine(delegate, cancellingReReader, cancelCropper).recognize(original)
        } catch (e: CancellationException) {
            cancelled = e
        }
        assertNotNull(cancelled)
        assertEquals(1, cancelCropper.releaseCount)
        assertEquals(2, cancelCropper.releasedBitmaps.size)
    }
}
