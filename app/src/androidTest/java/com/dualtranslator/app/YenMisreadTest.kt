package com.dualtranslator.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.BitmapFactory
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dualtranslator.app.core.Box
import com.dualtranslator.app.core.OcrLine
import com.dualtranslator.app.core.PriceHints
import com.dualtranslator.app.ocr.MlKitOcrEngine
import com.dualtranslator.app.ocr.OcrEngine
import com.dualtranslator.app.ocr.PriceRecoveringOcrEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.ceil
import kotlin.math.floor

@RunWith(AndroidJUnit4::class)
class YenMisreadTest {

    // 첫 호출은 1차 OCR, 이후 호출은 ¥를 지운 확인 조각으로 본다.
    private class FakeOcrEngine(
        private val text: String,
        private val box: Box,
        private val confirmText: String? = null,
        private val confirmLines: List<OcrLine>? = null,
    ) : OcrEngine {
        var calls = 0
            private set

        override suspend fun recognize(bitmap: Bitmap): List<OcrLine> {
            calls++
            if (calls == 1) return listOf(OcrLine(text, box))
            if (confirmLines != null) return confirmLines
            if (confirmText != null) return listOf(OcrLine(confirmText, CONFIRM_BOX))
            return listOf(OcrLine(text, box))
        }

        companion object {
            // 확인 조각 스택에서 첫 조각 구간(20..68) 안에 들어가는 박스다.
            val CONFIRM_BOX = Box(20, 30, 200, 58)
        }
    }

    // 호출 순서대로 응답을 돌려준다. 마지막 응답은 이후 호출에도 반복된다.
    private class SequencedOcrEngine(
        private val responses: List<List<OcrLine>>,
    ) : OcrEngine {
        var calls = 0
            private set
        val seenBitmaps = mutableListOf<Bitmap>()

        override suspend fun recognize(bitmap: Bitmap): List<OcrLine> {
            seenBitmaps += bitmap
            val index = minOf(calls, responses.lastIndex)
            calls++
            return responses[index]
        }
    }

    @Test
    fun yenMisreadAsFourIsRecoveredAndGenuineFourIsKept() = runBlocking {
        val cases = listOf(
            // 그려진 글자, 가짜 OCR이 돌려주는 글자, 기대 결과, 확인 읽기(없으면 추가 읽기 없음)
            YenCase("¥299", "4299", "¥299", "299"),
            YenCase("¥459", "4459", "¥459", "459"),
            YenCase("¥39.9", "439.9", "¥39.9", "39.9"),
            YenCase("¥4299", "44299", "¥4299", "4299"),
            YenCase("4299", "4299", "¥4299", null),
        )
        for (case in cases) {
            val (bitmap, box) = drawBold(case.drawn)
            val fake = FakeOcrEngine(case.fakeText, box, confirmText = case.confirmText)
            val lines = PriceRecoveringOcrEngine(fake).recognize(bitmap)
            assertEquals("그린 글자='${case.drawn}' 가짜 OCR='${case.fakeText}'", listOf(case.expected), lines.map { it.text })
            assertEquals(
                "추가 읽기는 최대 한 번이어야 함: 그린 글자='${case.drawn}'",
                if (case.confirmText == null) 1 else 2,
                fake.calls,
            )
            bitmap.recycle()
        }
    }

    private data class YenCase(val drawn: String, val fakeText: String, val expected: String, val confirmText: String?)

    @Test
    fun tightBoxAndDarkBackgroundAreStillRecovered() = runBlocking {
        // 글자에 밀착한 박스(위아래 흰 여백 없음)에서도 배경이 뒤집히면 안 된다.
        val tight = drawBold("¥4299", tight = true)
        val tightLines = PriceRecoveringOcrEngine(FakeOcrEngine("44299", tight.box, confirmText = "4299")).recognize(tight.bitmap)
        assertEquals(listOf("¥4299"), tightLines.map { it.text })
        assertEquals(tight.box, tightLines.single().box)
        tight.bitmap.recycle()

        // 어두운 배경 위 빨간 가격도 전경이 비지 않아야 한다.
        val dark = drawBold(
            "¥299",
            foreground = Color.rgb(0xE5, 0x39, 0x35),
            background = Color.rgb(0x30, 0x30, 0x30),
            tight = true,
        )
        val darkLines = PriceRecoveringOcrEngine(FakeOcrEngine("4299", dark.box, confirmText = "299")).recognize(dark.bitmap)
        assertEquals(listOf("¥299"), darkLines.map { it.text })
        assertEquals(dark.box, darkLines.single().box)
        dark.bitmap.recycle()
    }

    @Test
    fun omittedSymbolKeepsDigitsAndDoesNotWidenBox() = runBlocking {
        // 박스는 ¥까지 감쌌지만 OCR이 ¥만 빠뜨린 경우: 진짜 4를 떼면 안 된다.
        for ((drawn, fakeText) in listOf("¥4299" to "4299", "¥400" to "400")) {
            val (bitmap, box) = drawBold(drawn)
            val lines = PriceRecoveringOcrEngine(FakeOcrEngine(fakeText, box)).recognize(bitmap)
            assertEquals("그린 글자='$drawn' 가짜 OCR='$fakeText'", listOf(drawn), lines.map { it.text })
            assertEquals("박스를 넓히면 안 됨: 그린 글자='$drawn'", box, lines.single().box)
            bitmap.recycle()
        }
    }

    @Test
    fun blackLargePriceIsRecoveredThroughReOcrStripRule() = runBlocking {
        // 검은 글자는 색 경로를 타지 않는다. 재인식이 ¥299를 읽고 화소가 ¥ 모양이면 바로잡는다.
        val drawn = drawBold("¥299", foreground = Color.rgb(0x22, 0x22, 0x22))
        val engine = SequencedOcrEngine(
            listOf(
                listOf(OcrLine("4299", drawn.box)),
                listOf(OcrLine("¥299", Box(20, 22, 200, 42))),
                listOf(OcrLine("299", FakeOcrEngine.CONFIRM_BOX)),
            ),
        )
        val lines = PriceRecoveringOcrEngine(engine).recognize(drawn.bitmap)
        assertEquals(listOf("¥299"), lines.map { it.text })
        assertEquals(drawn.box, lines.single().box)
        drawn.bitmap.recycle()
    }

    @Test
    fun leftEdgeFragmentDoesNotBlockYenDetection() = runBlocking {
        val drawn = drawBold("¥299", leftEdgeFragment = true)
        val lines = PriceRecoveringOcrEngine(FakeOcrEngine("4299", drawn.box, confirmText = "299")).recognize(drawn.bitmap)
        assertEquals(listOf("¥299"), lines.map { it.text })
        drawn.bitmap.recycle()
    }

    @Test
    fun rowPriceRecoveredAfterColorCorrectionSeedsSameRowRecovery() = runBlocking {
        val (bitmap, leftBox, rightBox) = drawRowPrices()
        val engine = SequencedOcrEngine(
            listOf(
                listOf(OcrLine("4299", leftBox), OcrLine("528", rightBox)),
                emptyList(),
                listOf(OcrLine("299", FakeOcrEngine.CONFIRM_BOX)),
            ),
        )
        val lines = PriceRecoveringOcrEngine(engine).recognize(bitmap)
        assertEquals(listOf("¥299", "¥528"), lines.map { it.text })
        bitmap.recycle()
    }

    @Test
    fun pngFixturesWithTableBoxesAndReadingsAreRecovered() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().context
        val cases = listOf(
            // 파일, OCR 읽기, 기대 가격, 확인 읽기
            YenPngCase("yen459.png", "4459", "¥459", Box(116, 31, 263, 88), "459"),
            YenPngCase("yen459.png", "459", "¥459", Box(116, 31, 263, 88), null),
            YenPngCase("yen299.png", "4299", "¥299", Box(65, 33, 213, 88), "299"),
            YenPngCase("yen39_9.png", "39.9", "¥39.9", Box(66, 26, 228, 85), null),
        )
        for (case in cases) {
            val bitmap = context.assets.open(case.file).use { BitmapFactory.decodeStream(it) }
            val fake = FakeOcrEngine(case.reading, case.box, confirmText = case.confirmText)
            val lines = PriceRecoveringOcrEngine(fake).recognize(bitmap)
            assertEquals("${case.file} reading=${case.reading}", listOf(case.expected), lines.map { it.text })
            assertEquals("박스를 넓히면 안 됨: ${case.file} reading=${case.reading}", case.box, lines.single().box)
            bitmap.recycle()
        }
    }

    private data class YenPngCase(
        val file: String,
        val reading: String,
        val expected: String,
        val box: Box,
        val confirmText: String?,
    )

    @Test
    fun whiteOnRedBadgeAndGradientBackgroundAreRecovered() = runBlocking {
        // 흰 글자 위 빨간 배지: 바깥 흰 카드에 끌려 배경이 뒤집히면 안 된다.
        val badge = drawBold(
            "¥299",
            foreground = Color.WHITE,
            background = Color.rgb(0xEE, 0x44, 0x33),
        )
        val badgeLines = PriceRecoveringOcrEngine(FakeOcrEngine("4299", badge.box, confirmText = "299")).recognize(badge.bitmap)
        assertEquals(listOf("¥299"), badgeLines.map { it.text })
        assertEquals(badge.box, badgeLines.single().box)
        badge.bitmap.recycle()

        // 239/240 경계에 걸친 배경 위 빨간 글자에서도 배경이 글자색으로 뽑히면 안 된다.
        val gradient = drawGradientBackgroundPrice()
        val gradientLines = PriceRecoveringOcrEngine(FakeOcrEngine("4299", gradient.box, confirmText = "299")).recognize(gradient.bitmap)
        assertEquals(listOf("¥299"), gradientLines.map { it.text })
        assertEquals(gradient.box, gradientLines.single().box)
        gradient.bitmap.recycle()
    }

    @Test
    fun qiSuffixAndTrailingFragmentAndOmittedYenPricesKeepAmount() = runBlocking {
        for ((fakeText, confirmText) in listOf("439.9起" to "39.9起", "39.9起" to null)) {
            val drawn = drawBold("¥39.9起")
            val lines = PriceRecoveringOcrEngine(
                FakeOcrEngine(fakeText, drawn.box, confirmText = confirmText),
            ).recognize(drawn.bitmap)
            assertEquals("가짜 OCR='$fakeText'", listOf("¥39.9起"), lines.map { it.text })
            assertEquals(drawn.box, lines.single().box)
            drawn.bitmap.recycle()
        }

        val trailing = drawBold("¥299", trailingEdgeFragment = true)
        val trailingLines = PriceRecoveringOcrEngine(
            FakeOcrEngine("4299", trailing.box, confirmText = "299"),
        ).recognize(trailing.bitmap)
        assertEquals(listOf("¥299"), trailingLines.map { it.text })
        trailing.bitmap.recycle()

        // 기호만 빠진 ¥499: 붙은 숫자 덩어리가 있어도 진짜 4를 떼면 안 된다.
        val omitted = drawBold("¥499")
        val omittedLines = PriceRecoveringOcrEngine(FakeOcrEngine("499", omitted.box)).recognize(omitted.bitmap)
        assertEquals(listOf("¥499"), omittedLines.map { it.text })
        assertEquals(omitted.box, omittedLines.single().box)
        omitted.bitmap.recycle()
    }

    @Test
    fun stripConfirmationOutcomesDecideTextAndBoxWithSingleAdditionalRead() = runBlocking {
        // (a) 나머지와 같으면 떼고 박스는 그대로 둔다.
        val stripDrawn = drawBold("¥299")
        val stripFake = FakeOcrEngine("4299", stripDrawn.box, confirmText = "299")
        val stripLines = PriceRecoveringOcrEngine(stripFake).recognize(stripDrawn.bitmap)
        assertEquals(listOf("¥299"), stripLines.map { it.text })
        assertEquals(stripDrawn.box, stripLines.single().box)
        assertEquals(2, stripFake.calls)
        stripDrawn.bitmap.recycle()

        // (b) 원래 전체와 같으면 전체 숫자를 그대로 두고 ¥만 붙이며 박스는 그대로 둔다.
        val fullDrawn = drawBold("¥299")
        val fullFake = FakeOcrEngine("4299", fullDrawn.box, confirmText = "4299")
        val fullLines = PriceRecoveringOcrEngine(fullFake).recognize(fullDrawn.bitmap)
        assertEquals(listOf("¥4299"), fullLines.map { it.text })
        assertEquals(fullDrawn.box, fullLines.single().box)
        assertEquals(2, fullFake.calls)
        fullDrawn.bitmap.recycle()

        // (c) 빈 결과와 (d) 다른 숫자는 main 동작(¥ 붙이고 박스 넓히기)으로 돌아간다.
        for (confirmLines in listOf<List<OcrLine>>(emptyList(), listOf(OcrLine("999", FakeOcrEngine.CONFIRM_BOX)))) {
            val drawn = drawBold("¥299")
            val fake = FakeOcrEngine("4299", drawn.box, confirmLines = confirmLines)
            val lines = PriceRecoveringOcrEngine(fake).recognize(drawn.bitmap)
            val expectedBox = PriceHints.includeMissedSymbol(drawn.box, listOf(drawn.box))
            assertEquals(listOf("¥4299"), lines.map { it.text })
            assertEquals(expectedBox, lines.single().box)
            assertEquals(2, fake.calls)
            drawn.bitmap.recycle()
        }
    }

    @Test
    fun omittedSymbolReviewCasesKeepAmountWhenConfirmationReadsFullValue() = runBlocking {
        // 검토에 나온 기호만 빠진 가격들: 확인 읽기가 전체 금액이면 금액이 줄면 안 된다.
        for (drawnText in listOf("¥4299", "¥499", "¥49.9", "¥4111", "¥4299起", "¥4519起")) {
            val amount = drawnText.removePrefix("¥")
            val drawn = drawBold(drawnText)
            val fake = FakeOcrEngine(amount, drawn.box, confirmText = amount)
            val lines = PriceRecoveringOcrEngine(fake).recognize(drawn.bitmap)
            assertEquals("그린 글자='$drawnText'", listOf(drawnText), lines.map { it.text })
            assertEquals("박스를 넓히면 안 됨: 그린 글자='$drawnText'", drawn.box, lines.single().box)
            drawn.bitmap.recycle()
        }
    }

    @Test
    fun multipleStripCandidatesShareOneConfirmationRead() = runBlocking {
        val (bitmap, firstBox, secondBox) = drawTwoStripPrices()
        val fake = SequencedOcrEngine(
            listOf(
                listOf(OcrLine("4299", firstBox), OcrLine("4459", secondBox)),
                listOf(
                    OcrLine("299", Box(20, 30, 200, 58)),
                    OcrLine("459", Box(20, 180, 200, 220)),
                ),
            ),
        )
        val lines = PriceRecoveringOcrEngine(fake).recognize(bitmap)
        assertEquals(listOf("¥299", "¥459"), lines.map { it.text })
        // 1차 읽기 1회 + 확인 읽기 1회뿐이다.
        assertEquals(2, fake.calls)
        bitmap.recycle()
    }

    @Test
    fun realMlKitRecoversPngAndDrawnPricesEndToEnd() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().context
        val engine = PriceRecoveringOcrEngine(MlKitOcrEngine())
        try {
            for ((file, expected) in listOf(
                "yen459.png" to "¥459",
                "yen299.png" to "¥299",
                "yen39_9.png" to "¥39.9",
            )) {
                val bitmap = context.assets.open(file).use { BitmapFactory.decodeStream(it) }
                val lines = engine.recognize(bitmap)
                assertTrue("$file 에서 $expected 를 찾지 못함: ${lines.map { it.text }}", lines.any { it.text == expected })
                bitmap.recycle()
            }
            for (drawnText in listOf("¥4299", "¥499")) {
                val drawn = drawBold(drawnText)
                val lines = engine.recognize(drawn.bitmap)
                assertTrue("$drawnText 를 찾지 못함: ${lines.map { it.text }}", lines.any { it.text == drawnText })
                drawn.bitmap.recycle()
            }
        } finally {
            engine.close()
        }
    }

    private fun drawTwoStripPrices(): Triple<Bitmap, Box, Box> {
        val bitmap = Bitmap.createBitmap(600, 240, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val canvas = Canvas(bitmap)
        val paint = boldPaint(56f, Color.RED)
        val metrics = paint.fontMetrics

        fun boxAt(text: String, left: Float, baseline: Float): Box {
            canvas.drawText(text, left, baseline, paint)
            return Box(
                left = floor(left).toInt(),
                top = floor((baseline + metrics.ascent).toDouble()).toInt(),
                right = ceil(left + paint.measureText(text)).toInt(),
                bottom = ceil(baseline + metrics.descent).toInt(),
            )
        }
        val firstBox = boxAt("¥299", 20f, 80f)
        val secondBox = boxAt("¥459", 20f, 180f)
        return Triple(bitmap, firstBox, secondBox)
    }

    @Test
    fun confirmationStripContainsOnlyBoxPixelsAndNeverShrinksSmallText() = runBlocking {
        // 위쪽 20px 안에 "99"가 있어도 확인 조각에는 박스 안 픽셀만 들어가야 한다.
        val drawn = drawBold("¥299", neighbor99Above = true)
        val fake = SequencedOcrEngine(
            listOf(
                listOf(OcrLine("4299", drawn.box)),
                listOf(OcrLine("299", FakeOcrEngine.CONFIRM_BOX)),
            ),
        )
        val lines = PriceRecoveringOcrEngine(fake).recognize(drawn.bitmap)
        assertEquals(listOf("¥299"), lines.map { it.text })
        assertEquals(2, fake.calls)
        val stacked = fake.seenBitmaps[1]
        // 스택 위쪽 여백(20px)과 조각 위쪽 여백(20px)에는 배경색만 있어야 한다.
        var strayRedPixels = 0
        for (y in 20 until 40) {
            for (x in 0 until stacked.width) {
                val pixel = stacked.getPixel(x, y)
                if (Color.red(pixel) > 150 && Color.green(pixel) < 100 && Color.blue(pixel) < 100) {
                    strayRedPixels++
                }
            }
        }
        assertEquals("위쪽 여백에 이웃 숫자가 섞이면 안 됨", 0, strayRedPixels)
        drawn.bitmap.recycle()

        // 작은 글자도 확인 조각에서 축소되지 않는다(박스 높이 기준 48px 이상).
        val small = drawBold("¥4299", textSize = 18f, tight = true)
        val smallFake = SequencedOcrEngine(
            listOf(
                listOf(OcrLine("44299", small.box)),
                listOf(OcrLine("4299", FakeOcrEngine.CONFIRM_BOX)),
            ),
        )
        val smallLines = PriceRecoveringOcrEngine(smallFake).recognize(small.bitmap)
        assertEquals(listOf("¥4299"), smallLines.map { it.text })
        assertTrue(
            "작은 글자 확인 조각이 축소되면 안 됨: ${smallFake.seenBitmaps[1].height}",
            smallFake.seenBitmaps[1].height >= 120,
        )
        small.bitmap.recycle()
    }

    @Test
    fun twoNumericLinesInOneConfirmationStripAreNotConfirmed() = runBlocking {
        val drawn = drawBold("¥299")
        val fake = FakeOcrEngine(
            "4299",
            drawn.box,
            confirmLines = listOf(
                OcrLine("299", FakeOcrEngine.CONFIRM_BOX),
                OcrLine("88", Box(20, 80, 200, 110)),
            ),
        )
        val lines = PriceRecoveringOcrEngine(fake).recognize(drawn.bitmap)
        val expectedBox = PriceHints.includeMissedSymbol(drawn.box, listOf(drawn.box))
        assertEquals(listOf("¥4299"), lines.map { it.text })
        assertEquals(expectedBox, lines.single().box)
        drawn.bitmap.recycle()
    }

    @Test
    fun rejectedConfirmationDoesNotSeedSameRowRecovery() = runBlocking {
        // 검은 "Y200"을 "4200"으로 읽고 재인식이 "Y200"을 돌려줘도, 확인이 OTHER면
        // 같은 행 숫자 "512"까지 ¥ 가격으로 만들면 안 된다(main은 둘 다 그대로).
        val (bitmap, leftBox, rightBox) = drawY200Row()
        val fake = SequencedOcrEngine(
            listOf(
                listOf(OcrLine("4200", leftBox), OcrLine("512", rightBox)),
                listOf(OcrLine("Y200", Box(20, 22, 200, 42))),
                emptyList(),
            ),
        )
        val lines = PriceRecoveringOcrEngine(fake).recognize(bitmap)
        assertEquals(listOf("4200", "512"), lines.map { it.text })
        bitmap.recycle()
    }

    private fun drawY200Row(): Triple<Bitmap, Box, Box> {
        val bitmap = Bitmap.createBitmap(600, 160, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val canvas = Canvas(bitmap)
        val black = Color.rgb(0x22, 0x22, 0x22)

        val leftPaint = boldPaint(56f, black)
        val leftBaseline = 100f
        canvas.drawText("Y200", 20f, leftBaseline, leftPaint)
        val leftMetrics = leftPaint.fontMetrics
        val leftTop = floor((leftBaseline + leftMetrics.ascent).toDouble()).toInt()
        val leftBox = Box(
            left = 20,
            top = leftTop,
            right = ceil(20f + leftPaint.measureText("Y200")).toInt(),
            bottom = ceil(leftBaseline + leftMetrics.descent).toInt(),
        )

        val rightPaint = boldPaint(50f, black)
        val rightBaseline = leftTop - rightPaint.fontMetrics.ascent
        canvas.drawText("512", 300f, rightBaseline, rightPaint)
        val rightMetrics = rightPaint.fontMetrics
        val rightBox = Box(
            left = 300,
            top = floor((rightBaseline + rightMetrics.ascent).toDouble()).toInt(),
            right = ceil(300f + rightPaint.measureText("512")).toInt(),
            bottom = ceil(rightBaseline + rightMetrics.descent).toInt(),
        )
        return Triple(bitmap, leftBox, rightBox)
    }

    private fun drawGradientBackgroundPrice(): Drawn {
        val bitmap = Bitmap.createBitmap(600, 160, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bgPaint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, 600f, 0f,
                Color.rgb(239, 239, 239), Color.rgb(240, 240, 240),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, 600f, 160f, bgPaint)
        val paint = boldPaint(56f, Color.rgb(0xE5, 0x39, 0x35))
        val baseline = 100f
        canvas.drawText("¥299", 20f, baseline, paint)
        val bounds = Rect()
        paint.getTextBounds("¥299", 0, 4, bounds)
        val box = Box(
            left = (20f + bounds.left).toInt(),
            top = (baseline + bounds.top).toInt(),
            right = (20f + bounds.right).toInt(),
            bottom = (baseline + bounds.bottom).toInt(),
        )
        return Drawn(bitmap, box)
    }

    private data class Drawn(val bitmap: Bitmap, val box: Box)

    private fun boldPaint(textSize: Float, color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        this.textSize = textSize
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private fun drawBold(
        text: String,
        foreground: Int = Color.RED,
        background: Int = Color.WHITE,
        tight: Boolean = false,
        leftEdgeFragment: Boolean = false,
        trailingEdgeFragment: Boolean = false,
        textSize: Float = 56f,
        neighbor99Above: Boolean = false,
    ): Drawn {
        val bitmap = Bitmap.createBitmap(600, 160, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(background)
        val paint = boldPaint(textSize, foreground)
        val textLeft = if (leftEdgeFragment) 28f else 20f
        val baseline = 100f
        val canvas = Canvas(bitmap)
        canvas.drawText(text, textLeft, baseline, paint)
        val box = if (tight) {
            val bounds = Rect()
            paint.getTextBounds(text, 0, text.length, bounds)
            Box(
                left = (textLeft + bounds.left).toInt(),
                top = (baseline + bounds.top).toInt(),
                right = (textLeft + bounds.right).toInt(),
                bottom = (baseline + bounds.bottom).toInt(),
            )
        } else {
            val metrics = paint.fontMetrics
            Box(
                left = floor(textLeft).toInt(),
                top = floor((baseline + metrics.ascent).toDouble()).toInt(),
                right = ceil(textLeft + paint.measureText(text)).toInt(),
                bottom = ceil(baseline + metrics.descent).toInt(),
            )
        }
        if (neighbor99Above) {
            val neighborPaint = boldPaint(24f, foreground)
            val neighborBaseline = box.top - 2f - neighborPaint.fontMetrics.descent
            canvas.drawText("99", textLeft, neighborBaseline, neighborPaint)
        }
        var finalBox = if (leftEdgeFragment) {
            val fragmentLeft = box.left - 8
            val fill = Paint().apply { color = foreground }
            canvas.drawRect(
                RectF(fragmentLeft.toFloat(), box.top.toFloat(), (fragmentLeft + 1).toFloat(), box.bottom.toFloat()),
                fill,
            )
            box.copy(left = fragmentLeft)
        } else {
            box
        }
        if (trailingEdgeFragment) {
            val fragmentLeft = box.right + 2
            val fill = Paint().apply { color = foreground }
            canvas.drawRect(
                RectF(fragmentLeft.toFloat(), box.top.toFloat(), (fragmentLeft + 1).toFloat(), box.bottom.toFloat()),
                fill,
            )
            finalBox = finalBox.copy(right = fragmentLeft + 1)
        }
        return Drawn(bitmap, finalBox)
    }

    // 왼쪽 빨간 ¥299(크게)와 같은 행 오른쪽 검은 528(조금 작게, 위를 맞춤).
    private fun drawRowPrices(): Triple<Bitmap, Box, Box> {
        val bitmap = Bitmap.createBitmap(600, 160, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val canvas = Canvas(bitmap)

        val leftPaint = boldPaint(56f, Color.RED)
        val leftBaseline = 100f
        canvas.drawText("¥299", 20f, leftBaseline, leftPaint)
        val leftMetrics = leftPaint.fontMetrics
        val leftTop = floor((leftBaseline + leftMetrics.ascent).toDouble()).toInt()
        val leftBox = Box(
            left = 20,
            top = leftTop,
            right = ceil(20f + leftPaint.measureText("¥299")).toInt(),
            bottom = ceil(leftBaseline + leftMetrics.descent).toInt(),
        )

        val rightPaint = boldPaint(50f, Color.rgb(0x22, 0x22, 0x22))
        val rightBaseline = leftTop - rightPaint.fontMetrics.ascent
        canvas.drawText("528", 280f, rightBaseline, rightPaint)
        val rightMetrics = rightPaint.fontMetrics
        val rightBox = Box(
            left = 280,
            top = floor((rightBaseline + rightMetrics.ascent).toDouble()).toInt(),
            right = ceil(280f + rightPaint.measureText("528")).toInt(),
            bottom = ceil(rightBaseline + rightMetrics.descent).toInt(),
        )
        return Triple(bitmap, leftBox, rightBox)
    }
}
