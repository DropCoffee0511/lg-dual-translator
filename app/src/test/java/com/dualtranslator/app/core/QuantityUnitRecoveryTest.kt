package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuantityUnitRecoveryTest {

    private fun sym(ch: String, left: Int, right: Int, top: Int = 10, bottom: Int = 50): OcrSymbol =
        OcrSymbol(ch, Box(left, top, right, bottom))

    private fun lineWithSymbols(text: String, symbols: List<OcrSymbol>, top: Int = 10, bottom: Int = 50): OcrLine {
        val left = symbols.minOfOrNull { it.box.left } ?: 0
        val right = symbols.maxOfOrNull { it.box.right } ?: 100
        return OcrLine(text, Box(left, top, right, bottom), symbols = symbols)
    }

    @Test
    fun measuredTableRowsDetectMissingUnitsAndSkipGenuineCounts() {
        // 1. 실제 已售10W+ -> 첫 읽기 已售10+ : 1@321-377 0@377-473 +@473-544
        val missingTenW = lineWithSymbols(
            "已售10+",
            listOf(
                sym("已", 200, 260, 10, 90),
                sym("售", 260, 321, 10, 90),
                sym("1", 321, 377, 10, 90),
                sym("0", 377, 473, 10, 90),
                sym("+", 473, 544, 10, 90),
            ),
            top = 10,
            bottom = 90,
        )
        val slots1 = QuantityUnitRecovery.suspiciousUnitSlots(missingTenW)
        assertEquals(listOf(4), slots1)
        assertEquals(
            "已售10W+",
            QuantityUnitRecovery.resolveConfirmedText("已售10+", slots1, "已售10W+", "已售10W+"),
        )
        assertEquals(
            listOf(SalesPhrases.Part.Fixed("10만 개 이상 판매")),
            SalesPhrases.split("已售10W+"),
        )

        // 2. 실제 月销100万+ -> 첫 읽기 月销100+ : 1@119-135 0@135-152 0@152-183 +@183-206
        val missingHundredWan = lineWithSymbols(
            "月销100+",
            listOf(
                sym("月", 70, 94, 10, 36),
                sym("销", 94, 119, 10, 36),
                sym("1", 119, 135, 10, 36),
                sym("0", 135, 152, 10, 36),
                sym("0", 152, 183, 10, 36),
                sym("+", 183, 206, 10, 36),
            ),
            top = 10,
            bottom = 36,
        )
        val slots2 = QuantityUnitRecovery.suspiciousUnitSlots(missingHundredWan)
        assertEquals(listOf(5), slots2)
        assertEquals(
            "月销100万+",
            QuantityUnitRecovery.resolveConfirmedText("月销100+", slots2, "月销100万+", "|月销100万+"),
        )

        // 3. 진짜 已售10+ : 1@246-283 0@292-333 +@342-370
        val genuineTen = lineWithSymbols(
            "已售10+",
            listOf(
                sym("已", 140, 190, 10, 70),
                sym("售", 192, 242, 10, 70),
                sym("1", 246, 283, 10, 70),
                sym("0", 292, 333, 10, 70),
                sym("+", 342, 370, 10, 70),
            ),
            top = 10,
            bottom = 70,
        )
        assertTrue(QuantityUnitRecovery.suspiciousUnitSlots(genuineTen).isEmpty())

        // 4. 진짜 月销100+ : 1@258-310 0@310-362 0@362-407 +@407-429
        val genuineHundred = lineWithSymbols(
            "月销100+",
            listOf(
                sym("月", 150, 202, 10, 80),
                sym("销", 204, 256, 10, 80),
                sym("1", 258, 310, 10, 80),
                sym("0", 310, 362, 10, 80),
                sym("0", 362, 407, 10, 80),
                sym("+", 407, 429, 10, 80),
            ),
            top = 10,
            bottom = 80,
        )
        assertTrue(QuantityUnitRecovery.suspiciousUnitSlots(genuineHundred).isEmpty())

        // 5. 진짜 30+人付款 : 3@63-105 0@114-156 +@163-207
        val genuineThirtyBuyers = lineWithSymbols(
            "30+人付款",
            listOf(
                sym("3", 63, 105, 10, 75),
                sym("0", 114, 156, 10, 75),
                sym("+", 163, 207, 10, 75),
                sym("人", 210, 265, 10, 75),
                sym("付", 268, 325, 10, 75),
                sym("款", 328, 385, 10, 75),
            ),
            top = 10,
            bottom = 75,
        )
        assertTrue(QuantityUnitRecovery.suspiciousUnitSlots(genuineThirtyBuyers).isEmpty())
    }

    @Test
    fun detectsSingleDigitAndWideGapCandidatesAgainstGlyphHeight() {
        // 숫자 하나짜리(3W+ -> 3+): 글자 높이(40) 대비 숫자 칸 폭(56)이 비정상적으로 넓은 경우
        val singleDigitWide = lineWithSymbols(
            "已售3+",
            listOf(
                sym("已", 20, 58, 10, 50),
                sym("售", 60, 98, 10, 50),
                sym("3", 100, 156, 10, 50),
                sym("+", 156, 180, 10, 50),
            ),
        )
        val slotsSingle = QuantityUnitRecovery.suspiciousUnitSlots(singleDigitWide)
        assertEquals(listOf(3), slotsSingle)
        assertEquals(
            "已售3W+",
            QuantityUnitRecovery.resolveConfirmedText("已售3+", slotsSingle, "已售3w+", "已售3W+"),
        )

        // 숫자 하나짜리에서 숫자와 다음 글자 사이가 비정상적으로 빈 경우(1万+人付款 -> 1+人付款)
        val singleDigitGap = lineWithSymbols(
            "1+人付款",
            listOf(
                sym("1", 20, 42, 10, 50),
                sym("+", 74, 98, 10, 50),
                sym("人", 100, 138, 10, 50),
                sym("付", 140, 178, 10, 50),
                sym("款", 180, 218, 10, 50),
            ),
        )
        assertEquals(listOf(1), QuantityUnitRecovery.suspiciousUnitSlots(singleDigitGap))

        // 진짜 숫자 하나짜리(3+): 폭 24, 높이 40, 간격 4 -> 의심 아님
        val genuineSingle = lineWithSymbols(
            "已售3+",
            listOf(
                sym("已", 20, 58, 10, 50),
                sym("售", 60, 98, 10, 50),
                sym("3", 100, 124, 10, 50),
                sym("+", 128, 152, 10, 50),
            ),
        )
        assertTrue(QuantityUnitRecovery.suspiciousUnitSlots(genuineSingle).isEmpty())

        // 두 자리 수에서 + 없이 문구가 바로 이어지며 사이가 비정상적으로 빈 경우(10万人收货 -> 10人收货)
        val multiDigitGap = lineWithSymbols(
            "10人收货",
            listOf(
                sym("1", 20, 42, 10, 50),
                sym("0", 44, 68, 10, 50),
                sym("人", 106, 144, 10, 50),
                sym("收", 146, 184, 10, 50),
                sym("货", 186, 224, 10, 50),
            ),
        )
        assertEquals(listOf(2), QuantityUnitRecovery.suspiciousUnitSlots(multiDigitGap))
    }

    @Test
    fun confirmsOnlyWhenBothReReadsMatchSamePositionAndExactBaseText() {
        val slots = listOf(4)

        // 두 읽기가 서로 다른 경우(하나는 단위가 없음)
        assertEquals("已售10+", QuantityUnitRecovery.resolveConfirmedText("已售10+", slots, "已售10+", "已售10W+"))
        assertEquals("已售10+", QuantityUnitRecovery.resolveConfirmedText("已售10+", slots, "已售10W+", "已售10+"))

        // 다시 읽기에서 숫자가 달라진 경우
        assertEquals("已售10+", QuantityUnitRecovery.resolveConfirmedText("已售10+", slots, "已售18W+", "已售18W+"))
        assertEquals("已售10+", QuantityUnitRecovery.resolveConfirmedText("已售10+", slots, "已售100W+", "已售100W+"))

        // 10WN+ 처럼 단위 외 글자가 더 붙은 경우
        assertEquals("已售10+", QuantityUnitRecovery.resolveConfirmedText("已售10+", slots, "已售10WN+", "已售10W+"))
        assertEquals("已售10+", QuantityUnitRecovery.resolveConfirmedText("已售10+", slots, "已售10WN+", "已售10WN+"))

        // 가운데 | 는 무시하지 않고 가장자리 | 와 공백만 무시하며 W·w·万은 같은 뜻으로 본다
        assertEquals("已售10+", QuantityUnitRecovery.resolveConfirmedText("已售10+", slots, "已售10|W+", "已售10W+"))
        assertEquals("已售10W+", QuantityUnitRecovery.resolveConfirmedText("已售10+", slots, "| 已售 10 w +", "已售10W+ |"))
        assertEquals("已售10万+", QuantityUnitRecovery.resolveConfirmedText("已售10+", slots, "已售10W+", "|月销x".let { "已售10万+" }))
    }

    @Test
    fun skipsPriceLinesModelsDimensionsAndDates() {
        val wideZero = listOf(
            sym("¥", 10, 30), sym("9", 32, 52), sym(" ", 52, 60),
            sym("已", 60, 95), sym("售", 96, 130), sym("1", 132, 152), sym("0", 152, 200), sym("+", 200, 224),
        )
        assertTrue(QuantityUnitRecovery.suspiciousUnitSlots(lineWithSymbols("¥9 已售10+", wideZero)).isEmpty())

        val yuanLine = listOf(
            sym("9", 10, 30), sym("元", 32, 68), sym(" ", 68, 76),
            sym("已", 76, 110), sym("售", 112, 146), sym("1", 148, 168), sym("0", 168, 216), sym("+", 216, 240),
        )
        assertTrue(QuantityUnitRecovery.suspiciousUnitSlots(lineWithSymbols("9元 已售10+", yuanLine)).isEmpty())

        val protectedModel = lineWithSymbols(
            "Model 10+人付款",
            listOf(
                sym("M", 10, 30), sym("o", 30, 45), sym("d", 45, 60), sym("e", 60, 75), sym("l", 75, 85),
                sym("1", 95, 115), sym("0", 115, 165), sym("+", 165, 190),
                sym("人", 192, 230), sym("付", 232, 270), sym("款", 272, 310),
            ),
        )
        assertTrue(QuantityUnitRecovery.suspiciousUnitSlots(protectedModel).isEmpty())

        val dimension = lineWithSymbols(
            "100x200cm",
            listOf(
                sym("1", 10, 30), sym("0", 30, 50), sym("0", 50, 95), sym("x", 95, 115),
                sym("2", 115, 135), sym("0", 135, 155), sym("0", 155, 200), sym("c", 200, 215), sym("m", 215, 235),
            ),
        )
        assertTrue(QuantityUnitRecovery.suspiciousUnitSlots(dimension).isEmpty())

        val date = lineWithSymbols(
            "2026-12-30",
            listOf(
                sym("2", 10, 30), sym("0", 30, 50), sym("2", 50, 70), sym("6", 70, 90), sym("-", 90, 105),
                sym("1", 105, 125), sym("2", 125, 145), sym("-", 145, 160), sym("3", 160, 180), sym("0", 180, 230),
            ),
        )
        assertTrue(QuantityUnitRecovery.suspiciousUnitSlots(date).isEmpty())
    }

    @Test
    fun cropBoxUsesMeasuredMarginsAndClampsToImageBounds() {
        val box = Box(left = 100, top = 50, right = 300, bottom = 90) // height = 40
        assertEquals(Box(80, 40, 340, 100), QuantityUnitRecovery.cropBox(box, imageWidth = 500, imageHeight = 200))
        assertEquals(Box(0, 0, 240, 50), QuantityUnitRecovery.cropBox(Box(10, 5, 200, 45), imageWidth = 240, imageHeight = 50))
    }

    @Test
    fun alignsTraditionalSymbolBoxesWithSimplifiedCleanedTextAndCleansReReads() {
        // 실측 칸: 月@62-107 銷@107-135 1@135-154 0@154-173 0@173-207 +@207-232, 높이 34
        val traditionalSymbols = listOf(
            sym("月", 62, 107, 10, 44),
            sym("銷", 107, 135, 10, 44),
            sym("1", 135, 154, 10, 44),
            sym("0", 154, 173, 10, 44),
            sym("0", 173, 207, 10, 44),
            sym("+", 207, 232, 10, 44),
        )
        // OcrTextCleaner.clean을 거쳐 본문은 간체 '月销100+'이고 글자 칸은 번체 '銷'인 경우
        val cleanedText = OcrTextCleaner.clean("月銷100+")
        assertEquals("月销100+", cleanedText)
        val cleanedLine = lineWithSymbols(cleanedText, traditionalSymbols, top = 10, bottom = 44)
        val slotsFromCleaned = QuantityUnitRecovery.suspiciousUnitSlots(cleanedLine)
        assertEquals(listOf(5), slotsFromCleaned)

        // 첫 읽기 '月銷100+'(정리 전/후 모두), 다시 읽기 '月销100万+' 또는 2배 읽기 '月銷100万+'
        val rawTraditionalLine = lineWithSymbols("月銷100+", traditionalSymbols, top = 10, bottom = 44)
        assertEquals(listOf(5), QuantityUnitRecovery.suspiciousUnitSlots(rawTraditionalLine))
        assertEquals(
            "月销100万+",
            QuantityUnitRecovery.resolveConfirmedText(cleanedText, slotsFromCleaned, "月销100万+", "月销100万+"),
        )
        assertEquals(
            "月销100万+",
            QuantityUnitRecovery.resolveConfirmedText("月销100+", slotsFromCleaned, "月销100万+", "月銷100万+"),
        )
        assertEquals(
            "月销100万+",
            QuantityUnitRecovery.resolveConfirmedText("月銷100+", listOf(5), "月销100万+", "月销100万+"),
        )
    }

    @Test
    fun usesThirdReadTieBreakerOnlyWhenExactlyOneOfFirstTwoRecoversUnit() {
        // 실측 칸: 已售1.2+ -> 1@154-172 .@172-186 2@186-233 +@233-267, 높이 39
        val decimalLine = lineWithSymbols(
            "已售1.2+",
            listOf(
                sym("已", 80, 117, 10, 49),
                sym("售", 117, 154, 10, 49),
                sym("1", 154, 172, 10, 49),
                sym(".", 172, 186, 10, 49),
                sym("2", 186, 233, 10, 49),
                sym("+", 233, 267, 10, 49),
            ),
            top = 10,
            bottom = 49,
        )
        val slots = QuantityUnitRecovery.suspiciousUnitSlots(decimalLine)
        assertEquals(listOf(5), slots)

        // 1배 '已售1.2万+', 2배 '已售1.2+' -> 정확히 하나만 단위를 살렸으므로 3배 읽기가 필요하고, 3배 '已售1.2万+'로 복원
        assertTrue(QuantityUnitRecovery.needsThirdRead("已售1.2+", slots, "已售1.2万+", "已售1.2+"))
        assertEquals(
            "已售1.2万+",
            QuantityUnitRecovery.resolveConfirmedText("已售1.2+", slots, "已售1.2万+", "已售1.2+", "已售1.2万+"),
        )
        // 3배에서도 단위가 안 나오면 첫 읽기 유지
        assertEquals(
            "已售1.2+",
            QuantityUnitRecovery.resolveConfirmedText("已售1.2+", slots, "已售1.2万+", "已售1.2+", "已售1.2+"),
        )

        // 1배가 형식이 어긋나고('已售10WN+') 2배만 단위를 살린('已售10W+') 경우도 3배에서 일치하면 복원
        assertTrue(QuantityUnitRecovery.needsThirdRead("已售10+", listOf(4), "已售10WN+", "已售10W+"))
        assertEquals(
            "已售10W+",
            QuantityUnitRecovery.resolveConfirmedText("已售10+", listOf(4), "已售10WN+", "已售10W+", "已售10W+"),
        )

        // 진짜 '已售1.2+': 1배 '已售1.2', 2배 '已售1.2' -> 둘 다 단위가 없으므로 3배를 읽지 않고 그대로 유지
        assertFalse(QuantityUnitRecovery.needsThirdRead("已售1.2+", slots, "已售1.2", "已售1.2"))
        assertEquals(
            "已售1.2+",
            QuantityUnitRecovery.resolveConfirmedText("已售1.2+", slots, "已售1.2", "已售1.2"),
        )
        assertFalse(QuantityUnitRecovery.needsThirdRead("已售10+", listOf(4), "已售10+", "已售10+"))
    }
}
