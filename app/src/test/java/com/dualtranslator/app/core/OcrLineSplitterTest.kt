package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrLineSplitterTest {
    private fun symbols(vararg s: Triple<String, Int, Int>) = s.map { OcrLine(it.first, Box(it.second, 12, it.third, 48)) }

    @Test
    fun splitsTabsSeparatedByWideGaps() {
        val line = OcrLine("推荐 清单", Box(100, 10, 400, 50))
        val parts = OcrLineSplitter.split(
            line, symbols(Triple("推", 100, 140), Triple("荐", 142, 182), Triple("清", 240, 280), Triple("单", 282, 400)),
        )
        assertEquals(listOf(OcrLine("推荐", Box(100, 10, 182, 50)), OcrLine("清单", Box(240, 10, 400, 50))), parts)
    }

    @Test
    fun keepsNormalSpacesAndOriginalText() {
        val line = OcrLine("32G 显存", Box(100, 10, 260, 50))
        val parts = OcrLineSplitter.split(
            line,
            symbols(Triple("3", 100, 118), Triple("2", 120, 138), Triple("G", 140, 160), Triple("显", 176, 216), Triple("存", 218, 260)),
        )
        assertEquals(listOf(line), parts)
    }

    @Test
    fun keepsLineWhenSymbolsDoNotMatchText() {
        val line = OcrLine("包邮", Box(0, 10, 300, 50))
        assertEquals(listOf(line), OcrLineSplitter.split(line, symbols(Triple("包", 0, 40), Triple("X", 200, 240))))
        assertEquals(listOf(line), OcrLineSplitter.split(line, emptyList()))
    }

    @Test
    fun keepsWidelySpacedPriceButSplitsTwoPrices() {
        val spaced = OcrLine("¥1 299", Box(0, 10, 300, 50))
        val digits = symbols(
            Triple("¥", 0, 20), Triple("1", 24, 40), Triple("2", 100, 116), Triple("9", 120, 136), Triple("9", 140, 156),
        )
        assertEquals(listOf(spaced), OcrLineSplitter.split(spaced, digits))

        val two = OcrLine("¥3 ¥4", Box(0, 10, 300, 50))
        val parts = OcrLineSplitter.split(
            two, symbols(Triple("¥", 0, 20), Triple("3", 24, 40), Triple("¥", 100, 120), Triple("4", 124, 140)),
        )
        assertEquals(listOf("¥3", "¥4"), parts.map { it.text })
    }

    @Test
    fun keepsPerColumnSymbolBoxesAfterSplittingWideColumns() {
        val combined = OcrLine("已售10+ 月销100+", Box(200, 10, 930, 90))
        val syms = listOf(
            OcrLine("已", Box(200, 10, 260, 90)),
            OcrLine("售", Box(260, 10, 321, 90)),
            OcrLine("1", Box(321, 10, 377, 90)),
            OcrLine("0", Box(377, 10, 473, 90)),
            OcrLine("+", Box(473, 10, 544, 90)),
            // 열 간격 160px > 80 * 0.9 = 72px -> 두 줄로 분리됨
            OcrLine("月", Box(704, 10, 740, 90)),
            OcrLine("销", Box(742, 10, 778, 90)),
            OcrLine("1", Box(780, 10, 816, 90)),
            OcrLine("0", Box(816, 10, 852, 90)),
            OcrLine("0", Box(852, 10, 886, 90)),
            OcrLine("+", Box(886, 10, 910, 90)),
        )

        val split = OcrLineSplitter.split(combined, syms)

        assertEquals(listOf("已售10+", "月销100+"), split.map { it.text })
        assertEquals(listOf("已", "售", "1", "0", "+"), split[0].symbols.map { it.text })
        assertEquals(listOf("月", "销", "1", "0", "0", "+"), split[1].symbols.map { it.text })
        assertEquals(listOf(4), QuantityUnitRecovery.suspiciousUnitSlots(split[0]))
        assertEquals(emptyList<Int>(), QuantityUnitRecovery.suspiciousUnitSlots(split[1]))
    }
}
