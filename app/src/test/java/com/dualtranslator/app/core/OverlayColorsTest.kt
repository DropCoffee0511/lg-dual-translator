package com.dualtranslator.app.core

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayColorsTest {

    @Test
    fun pickBackgroundColorIgnoresTextStrokeOutliersAndHandlesClusterBoundaries() {
        // 흰 카드(#FFFFFF) 배경 화소 110개 + 검은 글자 획(#181818) 화소 40개 → 섞이지 않고 흰색 반환
        val samples = IntArray(150) { i ->
            if (i < 110) rgb(255, 255, 255) else rgb(24, 24, 24)
        }
        assertEquals(rgb(255, 255, 255), OverlayColors.pickBackgroundColor(samples))

        // 양자화 경계 근처(127, 128) 회색 화소 120개 + 밝은 글자 획 35개 → 회색 중앙값 보존
        val boundarySamples = IntArray(155) { i ->
            when {
                i < 60 -> rgb(127, 127, 127)
                i < 120 -> rgb(128, 128, 128)
                else -> rgb(250, 250, 250)
            }
        }
        val picked = OverlayColors.pickBackgroundColor(boundarySamples)
        assertTrue(abs(((picked ushr 16) and 0xFF) - 128) <= 1)
        assertTrue(abs(((picked ushr 8) and 0xFF) - 128) <= 1)
        assertTrue(abs((picked and 0xFF) - 128) <= 1)
    }

    @Test
    fun sampleBackgroundColorStaysUnder200PixelsAndAvoidsInteriorGlyphs() {
        val boxes = listOf(
            Box(0, 0, 18, 18),
            Box(50, 120, 420, 210),
            Box(0, 0, 1080, 2340),
        )
        for (box in boxes) {
            var sampleCalls = 0
            val color = OverlayColors.sampleBackgroundColor(
                box = box,
                frameWidth = 1080,
                frameHeight = 2340,
            ) { x, y ->
                sampleCalls++
                // 박스 안쪽 중심부는 검은 글자 획, 테두리 바깥은 타오바오 주황 배지(#FF6D00)
                val deepInside = x in (box.left + 2) until (box.right - 2) &&
                    y in (box.top + 2) until (box.bottom - 2)
                if (deepInside) rgb(10, 10, 10) else rgb(255, 109, 0)
            }
            assertTrue("표본 수 초과: $sampleCalls", sampleCalls in 1..200)
            assertEquals(rgb(255, 109, 0), color)
        }
    }

    @Test
    fun whiteAndBlackBackgroundsUseSpecifiedPrimaryAndKrwColors() {
        val onWhite = OverlayColors.resolveStyle(rgb(255, 255, 255))
        assertEquals(0xFFFFFFFF.toInt(), onWhite.opaqueBgColor)
        assertEquals(OverlayColors.EXPANDED_BG_ALPHA, (onWhite.expandedBgColor ushr 24) and 0xFF)
        assertEquals(OverlayColors.DARK_TEXT_COLOR, onWhite.textColor)
        assertEquals(OverlayColors.LIGHT_BG_KRW_COLOR, onWhite.krwColor)
        assertMinimumContrastAndMutedSource(onWhite)

        val onBlack = OverlayColors.resolveStyle(rgb(0, 0, 0))
        assertEquals(0xFF000000.toInt(), onBlack.opaqueBgColor)
        assertEquals(OverlayColors.EXPANDED_BG_ALPHA, (onBlack.expandedBgColor ushr 24) and 0xFF)
        assertEquals(OverlayColors.LIGHT_TEXT_COLOR, onBlack.textColor)
        assertEquals(OverlayColors.DARK_BG_KRW_COLOR, onBlack.krwColor)
        assertMinimumContrastAndMutedSource(onBlack)
    }

    @Test
    fun redOrangeGreenAndMidGrayBackgroundsMeetWcagContrastForAllRoles() {
        val backgrounds = mapOf(
            "pureRed" to rgb(255, 0, 0),
            "materialRed" to rgb(229, 57, 53),
            "darkRed" to rgb(160, 20, 20),
            "orange" to rgb(255, 109, 0),
            "amberOrange" to rgb(251, 140, 0),
            "midGreen" to rgb(67, 160, 71),
            "darkGreen" to rgb(27, 94, 32),
            "midGray" to rgb(128, 128, 128),
            "crossoverGray" to rgb(118, 118, 118),
        )
        for ((name, bg) in backgrounds) {
            val style = OverlayColors.resolveStyle(bg)
            val textContrast = OverlayColors.contrastRatio(bg, style.textColor)
            val krwContrast = OverlayColors.contrastRatio(bg, style.krwColor)
            assertTrue("$name 글자 대비 미달: $textContrast", textContrast >= 4.5)
            assertTrue("$name 원화 대비 미달: $krwContrast", krwContrast >= 4.5)
            assertMinimumContrastAndMutedSource(style, name)

            // 빨강·주황·중간 회색처럼 #C62828과 #FFD54F 둘 다 4.5:1 미만이면 검정·흰색 중 대비가 큰 쪽을 쓴다.
            val redOk = OverlayColors.contrastRatio(bg, OverlayColors.LIGHT_BG_KRW_COLOR) >= 4.5
            val yellowOk = OverlayColors.contrastRatio(bg, OverlayColors.DARK_BG_KRW_COLOR) >= 4.5
            if (!redOk && !yellowOk) {
                val expectedFallback = if (
                    OverlayColors.contrastRatio(bg, rgb(0, 0, 0)) >=
                    OverlayColors.contrastRatio(bg, rgb(255, 255, 255))
                ) {
                    rgb(0, 0, 0)
                } else {
                    rgb(255, 255, 255)
                }
                assertEquals("$name 원화 대비 폴백 불일치", expectedFallback, style.krwColor)
            }
        }
    }

    private fun assertMinimumContrastAndMutedSource(style: OverlayColors.Style, label: String = "") {
        val bg = style.opaqueBgColor
        val sourceContrast = OverlayColors.contrastRatio(bg, style.sourceColor)
        val textContrast = OverlayColors.contrastRatio(bg, style.textColor)
        assertTrue("$label 위안 원문 대비 4.5 미달: $sourceContrast", sourceContrast >= 4.5)
        assertNotEquals("$label 위안 원문이 글자색과 같음", style.textColor, style.sourceColor)
        assertTrue(
            "$label 위안 원문이 글자색보다 옅어야 함: source=$sourceContrast text=$textContrast",
            sourceContrast < textContrast,
        )
    }

    @Test
    fun findCellHorizontalBoundsStopsAtSolidCardEdgesAndNarrowCouponsUnder600Reads() {
        // 단색 카드 [120, 420) 내부 원문 Box(170, 100, 260, 140)
        var cardReads = 0
        val cardBounds = OverlayColors.findCellHorizontalBounds(
            box = Box(170, 100, 260, 140),
            bgColor = rgb(255, 240, 232),
            frameWidth = 1080,
            frameHeight = 2340,
        ) { x, _ ->
            cardReads++
            if (x in 120 until 420) rgb(255, 240, 232) else rgb(255, 255, 255)
        }
        assertEquals(120 to 420, cardBounds)
        assertTrue("카드 경계 화소 읽기 초과: $cardReads", cardReads <= 600)

        // 좁은 쿠폰 3칸(각 138px, 간격 17px): [40, 178), [195, 333), [350, 488), 1px 외곽선 포함
        val couponRanges = listOf(40 until 178, 195 until 333, 350 until 488)
        for (range in couponRanges) {
            var reads = 0
            val src = Box(range.first + 30, 300, range.last - 25, 340)
            val bounds = OverlayColors.findCellHorizontalBounds(
                box = src,
                bgColor = rgb(255, 255, 255),
                frameWidth = 1080,
                frameHeight = 2340,
            ) { x, _ ->
                reads++
                val onBorder = couponRanges.any { x == it.first - 1 || x == it.last + 1 }
                if (onBorder) rgb(255, 80, 0) else rgb(255, 255, 255)
            }
            assertEquals(range.first to (range.last + 1), bounds)
            assertTrue("쿠폰 화소 읽기 초과: $reads", reads <= 600)
        }
    }

    @Test
    fun findCellHorizontalBoundsReachesScreenEndsAndHandlesEdgeTouchingSource() {
        // 단색 전체 화면: 0..1080 끝까지 확장하되 화소 읽기는 600개 이하
        var fullReads = 0
        val fullBounds = OverlayColors.findCellHorizontalBounds(
            box = Box(460, 200, 560, 240),
            bgColor = rgb(255, 255, 255),
            frameWidth = 1080,
            frameHeight = 2340,
        ) { _, _ ->
            fullReads++
            rgb(255, 255, 255)
        }
        assertEquals(0 to 1080, fullBounds)
        assertTrue("전체 화면 화소 읽기 초과: $fullReads", fullReads in 1..600)

        // 원문이 화면 왼쪽·오른쪽 가장자리에 딱 붙은 경우
        val leftEdgeBounds = OverlayColors.findCellHorizontalBounds(
            box = Box(0, 200, 110, 240),
            bgColor = rgb(255, 255, 255),
            frameWidth = 1080,
            frameHeight = 2340,
        ) { x, _ -> if (x < 280) rgb(255, 255, 255) else rgb(30, 30, 30) }
        assertEquals(0 to 280, leftEdgeBounds)

        val rightEdgeBounds = OverlayColors.findCellHorizontalBounds(
            box = Box(960, 200, 1080, 240),
            bgColor = rgb(255, 255, 255),
            frameWidth = 1080,
            frameHeight = 2340,
        ) { x, _ -> if (x >= 800) rgb(255, 255, 255) else rgb(30, 30, 30) }
        assertEquals(800 to 1080, rightEdgeBounds)
    }

    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
}
