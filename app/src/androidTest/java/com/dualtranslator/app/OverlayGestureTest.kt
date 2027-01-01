package com.dualtranslator.app

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dualtranslator.app.core.Box
import com.dualtranslator.app.core.OverlayLayout
import com.dualtranslator.app.core.PriceParser
import com.dualtranslator.app.core.TranslatedItem
import com.dualtranslator.app.core.TranslationResult
import com.dualtranslator.app.ui.ZoomableOverlayView
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 실제 MotionEvent로 핀치·드래그·더블 탭·탭을 넣고, 화면에 그려진 결과로 배율과 위치를 확인한다. */
@RunWith(AndroidJUnit4::class)
class OverlayGestureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var view: ZoomableOverlayView
    private val clicked = mutableListOf<Int>()

    @Before
    fun setUp() = instrumentation.runOnMainSync {
        // 왼쪽 절반은 빨강, 오른쪽 절반은 파랑인 화면. 경계의 x 좌표로 이동과 확대를 잰다.
        val frame = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        for (x in 0 until SIZE) for (y in 0 until SIZE) {
            frame.setPixel(x, y, if (x < SIZE / 2) Color.RED else Color.BLUE)
        }
        view = ZoomableOverlayView(instrumentation.targetContext)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(SIZE, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(SIZE, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, SIZE, SIZE)
        view.onItemClick = { clicked += it.id }
        val item = TranslatedItem(7, "包邮", "무료배송", Box(40, 40, 240, 90), emptyList())
        view.show(frame, TranslationResult(listOf(item), SIZE, SIZE, false), 195.0)
    }

    @Test
    fun pinchZoomsAndDragPansAndDoubleTapResets() {
        assertEquals(SIZE / 2, boundaryX())

        // ScaleGestureDetector는 두 손가락 간격이 시스템 최소값(약 27mm)을 넘어야 시작한다.
        pinch(focusX = 500f, fromSpan = 480f, toSpan = 960f)
        val zoomed = boundaryX()
        assertTrue("핀치 뒤에도 초점 근처에 있어야 함: $zoomed", abs(zoomed - SIZE / 2) < 50)

        drag(fromX = 400f, toX = 250f)
        val panned = boundaryX()
        assertTrue("확대되지 않으면 이동할 수 없음: $zoomed -> $panned", zoomed - panned in 80..170)

        doubleTap(300f, 400f)
        assertEquals(SIZE / 2, boundaryX())
        assertTrue("더블 탭이 팝업을 열면 안 됨", clicked.isEmpty())
    }

    @Test
    fun singleTapOnBoxOpensItemAndOutsideDoesNot() {
        tap(120f, 60f)
        SystemClock.sleep(700)
        instrumentation.waitForIdleSync()
        assertEquals(listOf(7), clicked)

        tap(500f, 500f)
        SystemClock.sleep(700)
        instrumentation.waitForIdleSync()
        assertEquals(listOf(7), clicked)
    }

    @Test
    fun fullScreen1080x2340FitsOneToOneAndErasesWithSurroundingBackground() {
        val w = 1080
        val h = 2340
        val whiteFrame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        whiteFrame.eraseColor(Color.WHITE)
        whiteFrame.setPixel(0, 0, Color.GREEN)
        whiteFrame.setPixel(w - 1, h - 1, Color.MAGENTA)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync {
            val fullView = ZoomableOverlayView(instrumentation.targetContext)
            fullView.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
            )
            fullView.layout(0, 0, w, h)
            val item = TranslatedItem(1, "包邮", "무료배송", Box(100, 200, 320, 260), emptyList())
            fullView.show(whiteFrame, TranslationResult(listOf(item), w, h, false), 195.0)
            fullView.draw(android.graphics.Canvas(out))
        }
        assertEquals(Color.GREEN, out.getPixel(0, 0))
        assertEquals(Color.MAGENTA, out.getPixel(w - 1, h - 1))
        val erasedBg = out.getPixel(312, 206)
        assertTrue("검은 상자가 남으면 안 됨: ${Integer.toHexString(erasedBg)}", Color.red(erasedBg) > 230)
        whiteFrame.recycle()
        out.recycle()
    }

    @Test
    fun narrowPriceStaysAtItsSourceInsteadOfDriftingDown() {
        val price = TranslatedItem(1, "¥99", "¥99", Box(40, 100, 110, 140), PriceParser.extract("¥99"))
        val neighbor = TranslatedItem(2, "付款", "200명 구매", Box(130, 100, 700, 140), emptyList())
        val frame = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        frame.eraseColor(Color.WHITE)
        instrumentation.runOnMainSync {
            view.show(frame, TranslationResult(listOf(price, neighbor), SIZE, SIZE, false), 195.0)
        }
        tap(75f, 400f)
        SystemClock.sleep(700)
        instrumentation.waitForIdleSync()
        assertTrue("가격 상자가 아래까지 늘어남", clicked.isEmpty())
        tap(75f, 120f)
        SystemClock.sleep(700)
        instrumentation.waitForIdleSync()
        assertEquals(listOf(1), clicked)
    }

    @Test
    fun leftTranslatedBoxDoesNotCoverRightUntranslatedPriceObstacle() {
        val frame = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        frame.eraseColor(Color.WHITE)
        val rightObstacle = Box(240, 100, 340, 145)
        for (x in rightObstacle.left until rightObstacle.right) {
            for (y in rightObstacle.top until rightObstacle.bottom) {
                frame.setPixel(x, y, Color.BLUE)
            }
        }
        val leftItem = TranslatedItem(
            id = 1,
            source = "包邮官方立减正品保障",
            translated = "무료배송 공식즉시할인 정품보장",
            box = Box(40, 100, 160, 145),
            prices = emptyList(),
        )
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync {
            view.show(
                frame,
                TranslationResult(
                    items = listOf(leftItem),
                    frameWidth = SIZE,
                    frameHeight = SIZE,
                    translationFailed = false,
                    untranslatedBoxes = listOf(rightObstacle),
                ),
                195.0,
            )
            view.draw(android.graphics.Canvas(out))
        }
        val preparedBox = view.debugPreparedItemsForTest().single().first
        assertTrue("오른쪽 미번역 자리를 침범함: $preparedBox", preparedBox.right <= rightObstacle.left)
        assertEquals(Color.BLUE, out.getPixel(260, 120))
        frame.recycle()
        out.recycle()
    }

    @Test
    fun threeNarrow138pxCouponsWith17pxGapDoNotOverlapAndShowKrwOnly() {
        val w = 1080
        val h = 2340
        val frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        frame.eraseColor(Color.WHITE)
        val couponTint = Color.rgb(255, 240, 232)
        val couponCells = listOf(
            Box(40, 300, 178, 420),
            Box(195, 300, 333, 420),
            Box(350, 300, 488, 420),
        )
        for (cell in couponCells) {
            for (x in cell.left until cell.right) {
                for (y in cell.top until cell.bottom) {
                    frame.setPixel(x, y, couponTint)
                }
            }
        }
        val rawPrices = listOf("¥35", "¥128", "¥464")
        val expectedKrw = listOf("6,825원", "24,960원", "90,480원")
        val items = couponCells.mapIndexed { idx, cell ->
            val raw = rawPrices[idx]
            TranslatedItem(
                id = idx + 1,
                source = raw,
                translated = raw,
                box = Box(cell.left + 28, 340, cell.right - 28, 380),
                prices = PriceParser.extract(raw),
            )
        }
        lateinit var prepared: List<Pair<Box, String>>
        instrumentation.runOnMainSync {
            val fullView = ZoomableOverlayView(instrumentation.targetContext)
            fullView.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
            )
            fullView.layout(0, 0, w, h)
            fullView.show(frame, TranslationResult(items, w, h, false), 195.0)
            prepared = fullView.debugPreparedItemsForTest().sortedBy { it.first.left }
        }
        assertEquals(3, prepared.size)
        for (i in prepared.indices) {
            val (box, text) = prepared[i]
            assertEquals("쿠폰 $i 원화 금액 불일치", expectedKrw[i], text)
            assertTrue("가격 전용 항목에 ¥가 섞이면 안 됨: $text", !text.contains("¥"))
            for (j in 0 until i) {
                val prev = prepared[j].first
                val overlapped = box.left < prev.right && prev.left < box.right &&
                    box.top < prev.bottom && prev.top < box.bottom
                assertTrue("쿠폰 $j($prev) 와 $i($box) 겹침", !overlapped)
            }
        }
        frame.recycle()
    }

    @Test
    fun changingTextScaleRedrawsWithoutOverlappingAndErasesProportionalMarginSafely() {
        val w = 1080
        val h = 2340
        val frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        frame.eraseColor(Color.WHITE)

        // 줄 높이 60px(여백 7px)인 항목 왼쪽 5px 바깥(기존 3px 여백으로는 남던 자리)에 원문 찌꺼기(빨강)를 찍는다.
        val roomyItem = TranslatedItem(
            id = 1,
            source = "包邮官方立减",
            translated = "무료배송 공식즉시할인",
            box = Box(100, 100, 190, 160),
            prices = emptyList(),
        )
        frame.setPixel(95, 130, Color.RED)

        // 오른쪽 4px 옆에 미번역 박스(파랑)가 있는 줄 높이 48px(여백 6px) 항목: 미번역 화소는 지워지면 안 된다.
        val nearUntranslatedItem = TranslatedItem(2, "正品保障", "정품보장", Box(100, 220, 260, 268), emptyList())
        val untranslatedNeighbor = Box(264, 220, 360, 268)
        for (x in untranslatedNeighbor.left until untranslatedNeighbor.right) {
            for (y in untranslatedNeighbor.top until untranslatedNeighbor.bottom) {
                frame.setPixel(x, y, Color.BLUE)
            }
        }

        // 좁은 쿠폰 3칸 + 밀집 설명 줄들
        val couponTint = Color.rgb(255, 240, 232)
        val couponCells = listOf(
            Box(40, 340, 178, 460),
            Box(195, 340, 333, 460),
            Box(350, 340, 488, 460),
        )
        for (cell in couponCells) {
            for (x in cell.left until cell.right) {
                for (y in cell.top until cell.bottom) {
                    frame.setPixel(x, y, couponTint)
                }
            }
        }
        val couponItems = listOf("¥35", "¥128", "¥464").mapIndexed { idx, raw ->
            val cell = couponCells[idx]
            TranslatedItem(
                id = 10 + idx,
                source = raw,
                translated = raw,
                box = Box(cell.left + 28, 380, cell.right - 28, 420),
                prices = PriceParser.extract(raw),
            )
        }
        val denseItems = listOf(
            TranslatedItem(20, "七天无理由退货", "7일 무조건 반품 가능", Box(40, 500, 230, 540), emptyList()),
            TranslatedItem(21, "官方立减正品保障", "공식 즉시할인 정품보장", Box(245, 500, 470, 540), emptyList()),
            TranslatedItem(22, "已售2000+", "판매량 2000+", Box(40, 548, 230, 588), emptyList()),
            TranslatedItem(23, "运费险", "반품보험 포함", Box(245, 548, 470, 588), emptyList()),
        )

        val result = TranslationResult(
            items = listOf(roomyItem, nearUntranslatedItem) + couponItems + denseItems,
            frameWidth = w,
            frameHeight = h,
            translationFailed = false,
            untranslatedBoxes = listOf(untranslatedNeighbor),
        )
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val roomySizes = mutableMapOf<OverlayLayout.TextScale, Float>()

        for (scale in OverlayLayout.TextScale.entries) {
            lateinit var prepared: List<Pair<Box, String>>
            instrumentation.runOnMainSync {
                val fullView = ZoomableOverlayView(instrumentation.targetContext)
                fullView.measure(
                    View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
                )
                fullView.layout(0, 0, w, h)
                fullView.show(frame, result, 195.0, scale)
                fullView.draw(android.graphics.Canvas(out))
                prepared = fullView.debugPreparedItemsForTest()
                roomySizes[scale] = fullView.debugPreparedTextSizesForTest().first { it.first == 1 }.second
            }
            for (i in prepared.indices) {
                val a = prepared[i].first
                val hitsUntranslated = a.left < untranslatedNeighbor.right &&
                    untranslatedNeighbor.left < a.right &&
                    a.top < untranslatedNeighbor.bottom &&
                    untranslatedNeighbor.top < a.bottom
                assertTrue("$scale 에서 미번역 영역 침범: $a", !hitsUntranslated)
                for (j in 0 until i) {
                    val b = prepared[j].first
                    val overlapped = a.left < b.right && b.left < a.right &&
                        a.top < b.bottom && b.top < a.bottom
                    assertTrue("$scale 에서 항목 $i($a) 와 $j($b) 겹침", !overlapped)
                }
            }
        }

        val smallSize = roomySizes.getValue(OverlayLayout.TextScale.SMALL)
        val normalSize = roomySizes.getValue(OverlayLayout.TextScale.NORMAL)
        val largeSize = roomySizes.getValue(OverlayLayout.TextScale.LARGE)
        assertTrue("글자 크기 배율이 반영되지 않음: $roomySizes", smallSize < normalSize && normalSize < largeSize)

        // 왼쪽 5px 바깥 빨간 찌꺼기는 불투명 흰 배경으로 완전히 지워지고, 4px 옆 파란 미번역 박스는 그대로 남아야 한다.
        val erasedResidue = out.getPixel(95, 130)
        assertEquals(Color.WHITE, erasedResidue)
        assertEquals(Color.BLUE, out.getPixel(264, 250))

        frame.recycle()
        out.recycle()
    }

    private fun boundaryX(): Int {
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync { view.draw(android.graphics.Canvas(out)) }
        val y = SIZE - 20
        return (0 until SIZE).first { Color.blue(out.getPixel(it, y)) > 128 }
    }

    private fun tap(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        send(down, down, MotionEvent.ACTION_DOWN, x to y)
        send(down, down + 40, MotionEvent.ACTION_UP, x to y)
    }

    private fun doubleTap(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        send(down, down, MotionEvent.ACTION_DOWN, x to y)
        send(down, down + 40, MotionEvent.ACTION_UP, x to y)
        send(down + 140, down + 140, MotionEvent.ACTION_DOWN, x to y)
        send(down + 140, down + 180, MotionEvent.ACTION_UP, x to y)
        SystemClock.sleep(700)
        instrumentation.waitForIdleSync()
    }

    private fun drag(fromX: Float, toX: Float) {
        val down = SystemClock.uptimeMillis()
        send(down, down, MotionEvent.ACTION_DOWN, fromX to 400f)
        for (i in 1..10) {
            send(down, down + i * 16L, MotionEvent.ACTION_MOVE, fromX + (toX - fromX) * i / 10 to 400f)
        }
        send(down, down + 200, MotionEvent.ACTION_UP, toX to 400f)
    }

    private fun pinch(focusX: Float, fromSpan: Float, toSpan: Float) {
        val down = SystemClock.uptimeMillis()
        fun points(span: Float) = arrayOf(focusX - span / 2 to 300f, focusX + span / 2 to 300f)
        val secondDown = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        val secondUp = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        send(down, down, MotionEvent.ACTION_DOWN, points(fromSpan)[0])
        send(down, down + 10, secondDown, *points(fromSpan))
        for (i in 1..20) {
            send(down, down + 10 + i * 16L, MotionEvent.ACTION_MOVE, *points(fromSpan + (toSpan - fromSpan) * i / 20))
        }
        send(down, down + 350, secondUp, *points(toSpan))
        send(down, down + 360, MotionEvent.ACTION_UP, points(toSpan)[0])
    }

    private fun send(downTime: Long, eventTime: Long, action: Int, vararg points: Pair<Float, Float>) {
        val properties = Array(points.size) { i ->
            PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coords = Array(points.size) { i ->
            PointerCoords().apply { x = points[i].first; y = points[i].second; pressure = 1f; size = 1f }
        }
        val event = MotionEvent.obtain(
            downTime, eventTime, action, points.size, properties, coords,
            0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        instrumentation.runOnMainSync { view.dispatchTouchEvent(event) }
        event.recycle()
    }

    private companion object {
        const val SIZE = 1000
    }
}
