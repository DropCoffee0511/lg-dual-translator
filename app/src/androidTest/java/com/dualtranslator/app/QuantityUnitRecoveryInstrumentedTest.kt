package com.dualtranslator.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dualtranslator.app.core.Box
import com.dualtranslator.app.core.OcrLine
import com.dualtranslator.app.core.OcrSymbol
import com.dualtranslator.app.ocr.OcrEngine
import com.dualtranslator.app.ocr.PriceRecoveringOcrEngine
import com.dualtranslator.app.ocr.QuantityUnitRecoveringOcrEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuantityUnitRecoveryInstrumentedTest {

    @Test
    fun cropsAtOneXAndTwoXRecyclesStripsAndPreservesOriginalBitmap() = runBlocking {
        val bitmap = Bitmap.createBitmap(800, 300, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val suspicious = OcrLine(
            text = "已售10+",
            box = Box(200, 60, 544, 140), // width=344, height=80 -> crop=(160, 40, 624, 160) => 464x120
            symbols = listOf(
                OcrSymbol("已", Box(200, 60, 260, 140)),
                OcrSymbol("售", Box(260, 60, 321, 140)),
                OcrSymbol("1", Box(321, 60, 377, 140)),
                OcrSymbol("0", Box(377, 60, 473, 140)),
                OcrSymbol("+", Box(473, 60, 544, 140)),
            ),
        )
        val seenSizes = mutableListOf<Pair<Int, Int>>()
        val seenBitmaps = mutableListOf<Bitmap>()
        var call = 0
        val fakeMlKit = object : OcrEngine {
            override suspend fun recognize(bitmap: Bitmap): List<OcrLine> {
                call++
                if (call == 1) return listOf(suspicious)
                seenSizes += bitmap.width to bitmap.height
                seenBitmaps += bitmap
                return listOf(OcrLine("已售10W+", Box(10, 10, bitmap.width - 10, bitmap.height - 10)))
            }
        }

        val engine = QuantityUnitRecoveringOcrEngine(
            delegate = PriceRecoveringOcrEngine(fakeMlKit),
            reReader = fakeMlKit,
        )
        val result = engine.recognize(bitmap)

        assertEquals(listOf("已售10W+"), result.map { it.text })
        assertEquals(listOf(464 to 120, 928 to 240), seenSizes)
        assertTrue(seenBitmaps.all { it.isRecycled })
        assertFalse(bitmap.isRecycled)
        bitmap.recycle()
    }

    @Test
    fun fullScreenImmutableCropDoesNotRecycleOriginalBitmap() = runBlocking {
        val mutableSrc = Bitmap.createBitmap(400, 100, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val immutableOriginal = mutableSrc.copy(Bitmap.Config.ARGB_8888, false)
        mutableSrc.recycle()

        val fullLine = OcrLine(
            text = "已售10+",
            box = Box(0, 0, 400, 100),
            symbols = listOf(
                OcrSymbol("已", Box(0, 0, 60, 100)),
                OcrSymbol("售", Box(60, 0, 120, 100)),
                OcrSymbol("1", Box(120, 0, 176, 100)),
                OcrSymbol("0", Box(176, 0, 280, 100)),
                OcrSymbol("+", Box(280, 0, 350, 100)),
            ),
        )
        var call = 0
        val fake = object : OcrEngine {
            override suspend fun recognize(bitmap: Bitmap): List<OcrLine> {
                call++
                return if (call == 1) {
                    listOf(fullLine)
                } else {
                    listOf(OcrLine("已售10W+", Box(0, 0, bitmap.width, bitmap.height)))
                }
            }
        }

        val result = QuantityUnitRecoveringOcrEngine(fake).recognize(immutableOriginal)

        assertEquals(listOf("已售10W+"), result.map { it.text })
        assertFalse(immutableOriginal.isRecycled)
        immutableOriginal.recycle()
    }

    @Test
    fun scalesToThreeXOnlyOnTieBreakAndRecyclesAllThreeStrips() = runBlocking {
        val bitmap = Bitmap.createBitmap(600, 240, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val decimalSuspicious = OcrLine(
            text = "已售1.2+",
            box = Box(80, 60, 267, 99), // width=187, height=39 -> crop=(60, 50, 306, 109) => 246x59
            symbols = listOf(
                OcrSymbol("已", Box(80, 60, 117, 99)),
                OcrSymbol("售", Box(117, 60, 154, 99)),
                OcrSymbol("1", Box(154, 60, 172, 99)),
                OcrSymbol(".", Box(172, 60, 186, 99)),
                OcrSymbol("2", Box(186, 60, 233, 99)),
                OcrSymbol("+", Box(233, 60, 267, 99)),
            ),
        )
        val seenSizes = mutableListOf<Pair<Int, Int>>()
        val seenBitmaps = mutableListOf<Bitmap>()
        var call = 0
        val fakeMlKit = object : OcrEngine {
            override suspend fun recognize(bitmap: Bitmap): List<OcrLine> {
                call++
                if (call == 1) return listOf(decimalSuspicious)
                seenSizes += bitmap.width to bitmap.height
                seenBitmaps += bitmap
                val text = when (call) {
                    2 -> "已售1.2万+"
                    3 -> "已售1.2+"
                    else -> "已售1.2万+"
                }
                return listOf(OcrLine(text, Box(5, 5, bitmap.width - 5, bitmap.height - 5)))
            }
        }

        val engine = QuantityUnitRecoveringOcrEngine(
            delegate = PriceRecoveringOcrEngine(fakeMlKit),
            reReader = fakeMlKit,
        )
        val result = engine.recognize(bitmap)

        assertEquals(listOf("已售1.2万+"), result.map { it.text })
        assertEquals(listOf(246 to 59, 492 to 118, 738 to 177), seenSizes)
        assertTrue(seenBitmaps.all { it.isRecycled })
        assertFalse(bitmap.isRecycled)
        bitmap.recycle()
    }
}
