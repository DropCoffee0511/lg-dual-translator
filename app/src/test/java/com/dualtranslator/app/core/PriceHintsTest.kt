package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PriceHintsTest {

    @Test
    fun normalizeReplacesLeadingMisreadSymbolWithYen() {
        assertEquals("¥1299", PriceHints.normalize("y1299"))
        assertEquals("¥168", PriceHints.normalize("v168"))
        assertEquals("¥1299", PriceHints.normalize("V1299"))
        assertEquals("¥128", PriceHints.normalize("Y128"))
        assertEquals("¥128", PriceHints.normalize("*128"))
        assertEquals("¥128起", PriceHints.normalize("y128起"))
    }

    @Test
    fun normalizeInsertsYenAfterPriceKeywords() {
        assertEquals("券后¥45.8", PriceHints.normalize("券后45.8"))
        assertEquals("券后价¥128", PriceHints.normalize("券后价128"))
        assertEquals("到手价¥99.5", PriceHints.normalize("到手价v99.5"))
        assertEquals("活动价¥200", PriceHints.normalize("活动价Y200"))
        assertEquals("秒杀价¥300", PriceHints.normalize("秒杀价*300"))
        assertEquals("现价¥59.90", PriceHints.normalize("现价59.90"))
        assertEquals("原价¥1299", PriceHints.normalize("原价1299"))
    }

    @Test
    fun normalizeLeavesAlreadyMarkedAndBarePricesAlone() {
        assertEquals("¥128", PriceHints.normalize("¥128"))
        assertEquals("券后¥45.8", PriceHints.normalize("券后¥45.8"))
        assertEquals("128", PriceHints.normalize("128"))
    }

    @Test
    fun normalizeDoesNotChangeNonPrices() {
        listOf("V8", "Y2K", "12:30", "98%", "2000+").forEach { input ->
            assertEquals(input, PriceHints.normalize(input))
        }
    }

    @Test
    fun normalizeAllKeepsProductModelWhenLongerLineContainsSameToken() {
        assertEquals(
            listOf("V100", "NVIDIA V100 64G"),
            PriceHints.normalizeAll(listOf("V100", "NVIDIA V100 64G")),
        )
        assertEquals(
            listOf("v100", "nvidia V100 64G"),
            PriceHints.normalizeAll(listOf("v100", "nvidia V100 64G")),
        )
        // 앞에 영문자·숫자가 붙어도 같은 토큰으로 본다.
        assertEquals(
            listOf("V100", "4xV100"),
            PriceHints.normalizeAll(listOf("V100", "4xV100")),
        )
    }

    @Test
    fun normalizeAllConvertsWhenNoLongerLineContainsToken() {
        assertEquals(listOf("¥99"), PriceHints.normalizeAll(listOf("V99")))
        assertEquals(listOf("¥99", "¥99"), PriceHints.normalizeAll(listOf("V99", "V99")))
    }

    @Test
    fun normalizeAllTreatsLongerNumberTokenAsDifferentModel() {
        assertEquals(
            listOf("¥100", "NVIDIA V1000 64G"),
            PriceHints.normalizeAll(listOf("V100", "NVIDIA V1000 64G")),
        )
        assertEquals(
            listOf("¥100", "NVIDIA V100.5"),
            PriceHints.normalizeAll(listOf("V100", "NVIDIA V100.5")),
        )
        assertEquals(
            listOf("¥100", "NVIDIA V100,000"),
            PriceHints.normalizeAll(listOf("V100", "NVIDIA V100,000")),
        )
    }

    @Test
    fun normalizeAllStarSymbolIsNotProductException() {
        assertEquals(
            listOf("¥99", "NVIDIA *99 64G"),
            PriceHints.normalizeAll(listOf("*99", "NVIDIA *99 64G")),
        )
    }

    @Test
    fun recoverRowPricesAddsYenToBareNumberOnPricedRow() {
        val priced = OcrLine("¥464", Box(0, 0, 100, 40))
        val bare = OcrLine("528", Box(120, 2, 220, 42))

        val result = PriceHints.recoverRowPrices(listOf(priced, bare))

        assertEquals("¥464", result[0].text)
        assertEquals("¥528", result[1].text)
        assertEquals(bare.box, result[1].box)
    }

    @Test
    fun recoverRowPricesDoesNotChainRecoveredPrices() {
        val priced = OcrLine("¥464", Box(0, 0, 100, 40))
        val first = OcrLine("528", Box(120, 10, 220, 50))
        val second = OcrLine("999", Box(240, 20, 340, 60))

        val result = PriceHints.recoverRowPrices(listOf(priced, first, second))

        assertEquals("¥528", result[1].text)
        assertEquals("999", result[2].text)
    }

    @Test
    fun recoverRowPricesRejectsMismatchedRows() {
        val priced = OcrLine("¥464", Box(0, 0, 100, 40))
        val lower = OcrLine("528", Box(120, 20, 220, 60))
        assertEquals("528", PriceHints.recoverRowPrices(listOf(priced, lower))[1].text)

        val taller = OcrLine("528", Box(120, 0, 220, 60))
        assertEquals("528", PriceHints.recoverRowPrices(listOf(priced, taller))[1].text)

        val overlapping = OcrLine("528", Box(50, 0, 250, 40))
        assertEquals("528", PriceHints.recoverRowPrices(listOf(priced, overlapping))[1].text)
    }

    @Test
    fun recoverRowPricesRequiresTwoDigitsAndFullLinePricedSource() {
        val priced = OcrLine("¥464", Box(0, 0, 100, 40))
        val singleDigit = OcrLine("8", Box(120, 0, 160, 40))
        assertEquals("8", PriceHints.recoverRowPrices(listOf(priced, singleDigit))[1].text)

        val prefixedOnly = OcrLine("券后¥45.8", Box(0, 0, 200, 40))
        val bare = OcrLine("528", Box(220, 0, 320, 40))
        assertEquals("528", PriceHints.recoverRowPrices(listOf(prefixedOnly, bare))[1].text)

        val withComma = OcrLine("1,299", Box(120, 0, 260, 40))
        assertEquals("¥1,299", PriceHints.recoverRowPrices(listOf(priced, withComma))[1].text)
    }

    @Test
    fun recoverYenMisreadStripsLeadingFourOnlyWhenRemainderIsValidNumber() {
        // ¥를 4로 읽은 경우: 앞의 4를 떼고 ¥를 붙인다.
        assertEquals("¥299", PriceHints.recoverYenMisread("4299"))
        assertEquals("¥459", PriceHints.recoverYenMisread("4459"))
        assertEquals("¥39.9", PriceHints.recoverYenMisread("439.9"))
        assertEquals("¥4299", PriceHints.recoverYenMisread("44299"))
        assertEquals("¥1,299", PriceHints.recoverYenMisread("41,299"))
        assertEquals("¥299起", PriceHints.recoverYenMisread("4299起"))
        // 떼고 남은 부분이 올바른 숫자가 아니면 바꾸지 않는다.
        assertEquals(null, PriceHints.recoverYenMisread("4,299"))
        assertEquals(null, PriceHints.recoverYenMisread("44"))
        assertEquals(null, PriceHints.recoverYenMisread("4.99"))
        assertEquals(null, PriceHints.recoverYenMisread("5299"))
        assertEquals(null, PriceHints.recoverYenMisread("¥4299"))
    }

    @Test
    fun recoverYenMisreadRejectsLeadingZeroIntegerButAllowsSingleZeroDecimal() {
        // 떼고 남은 정수가 0으로 시작하는 두 자리 이상이면 금액이 줄어드니 바꾸지 않는다.
        assertEquals(null, PriceHints.recoverYenMisread("400"))
        assertEquals(null, PriceHints.recoverYenMisread("400.99"))
        assertEquals("¥0.99", PriceHints.recoverYenMisread("40.99"))
        assertEquals("¥400", PriceHints.recoverYenMisread("4400"))
    }

    @Test
    fun recoverYenFromReOcrMatchesOnlyWhenCandidateIsFourPlusRest() {
        assertEquals("¥299", PriceHints.recoverYenFromReOcr("¥299", "4299"))
        assertEquals("¥1,299", PriceHints.recoverYenFromReOcr("¥1,299", "41,299"))
        assertEquals("¥299起", PriceHints.recoverYenFromReOcr("¥299起", "4299起"))
        assertEquals(null, PriceHints.recoverYenFromReOcr("¥299", "5299"))
        assertEquals(null, PriceHints.recoverYenFromReOcr("¥459", "4299"))
        assertEquals(null, PriceHints.recoverYenFromReOcr("4299", "4299"))
        assertEquals(null, PriceHints.recoverYenFromReOcr("¥00", "400"))
    }

    @Test
    fun recoverRowPricesWithEligiblePeersOnlyUsesEligiblePricedLines() {
        val eligible = OcrLine("¥299", Box(0, 0, 100, 40))
        val coloredOnly = OcrLine("¥528", Box(120, 2, 220, 42))
        val bare = OcrLine("999", Box(240, 4, 340, 44))
        val lines = listOf(eligible, coloredOnly, bare)

        // 근거가 없을 때는 색 경로로 붙은 ¥만으로는 새 가격을 만들지 않는다.
        assertEquals("999", PriceHints.recoverRowPrices(lines, emptySet())[2].text)
        // 화소로 바로잡은 줄을 근거로 삼으면 같은 행의 맨숫자를 복원한다.
        assertEquals("¥999", PriceHints.recoverRowPrices(lines, setOf(0))[2].text)
        // 기본값(전체 가격 줄) 동작은 그대로다.
        assertEquals("¥999", PriceHints.recoverRowPrices(lines)[2].text)
    }

    @Test
    fun confirmYenStripComparesReReadNumberWithRestAndFullValue() {
        // (a) 다시 읽은 수가 뗀 나머지와 같으면 떼고, (b) 원래 전체와 같으면 그대로 붙인다.
        assertEquals(
            PriceHints.YenConfirmation.STRIP,
            PriceHints.confirmYenStrip("299", "4299", "299"),
        )
        assertEquals(
            PriceHints.YenConfirmation.STRIP,
            PriceHints.confirmYenStrip("¥299", "4299", "299"),
        )
        assertEquals(
            PriceHints.YenConfirmation.FULL,
            PriceHints.confirmYenStrip("4299", "4299", "299"),
        )
        assertEquals(
            PriceHints.YenConfirmation.FULL,
            PriceHints.confirmYenStrip("4,299", "4299", "299"),
        )
        // (c) 빈 결과와 (d) 다른 숫자는 어느 쪽도 확정하지 않는다.
        assertEquals(
            PriceHints.YenConfirmation.OTHER,
            PriceHints.confirmYenStrip("", "4299", "299"),
        )
        assertEquals(
            PriceHints.YenConfirmation.OTHER,
            PriceHints.confirmYenStrip("999", "4299", "299"),
        )
        assertEquals(
            PriceHints.YenConfirmation.OTHER,
            PriceHints.confirmYenStrip("299", "4299起", "299起"),
        )
        assertEquals(
            PriceHints.YenConfirmation.STRIP,
            PriceHints.confirmYenStrip("39.9起", "439.9起", "39.9起"),
        )
    }

    @Test
    fun isBareNumberAcceptsPlainNumbers() {
        assertTrue(PriceHints.isBareNumber("128"))
        assertTrue(PriceHints.isBareNumber("59.90"))
        assertTrue(PriceHints.isBareNumber("1,299.00"))
        assertTrue(PriceHints.isBareNumber("128起"))
    }

    @Test
    fun isBareNumberRejectsNonNumbers() {
        listOf("12:30", "98%", "2000+", "¥128", "y1299", "").forEach { input ->
            assertFalse("입력='$input'", PriceHints.isBareNumber(input))
        }
    }

    @Test
    fun includeMissedSymbolWidensLeftWithoutCoveringNeighbours() {
        val digits = Box(119, 486, 146, 519)
        assertEquals(Box(80, 486, 146, 519), PriceHints.includeMissedSymbol(digits, listOf(digits)))
        val near = Box(60, 490, 100, 520)
        assertEquals(Box(103, 486, 146, 519), PriceHints.includeMissedSymbol(digits, listOf(digits, near)))
        val otherRow = Box(60, 530, 110, 560)
        assertEquals(Box(80, 486, 146, 519), PriceHints.includeMissedSymbol(digits, listOf(digits, otherRow)))
        val touchingTitle = Box(40, 455, 300, 488)
        assertEquals(80, PriceHints.includeMissedSymbol(digits, listOf(digits, touchingTitle)).left)
        assertEquals(0, PriceHints.includeMissedSymbol(Box(10, 0, 40, 33), emptyList()).left)
    }

    @Test
    fun recoverRowPricesWidensOnlyWhenTheBoxMissesTheSymbol() {
        val priced = OcrLine("¥464", Box(0, 0, 80, 26))
        val digitsOnly = OcrLine("528", Box(220, 0, 280, 26))
        val withSymbol = OcrLine("528", Box(198, 0, 280, 26))
        fun recovered(line: OcrLine) = PriceHints.recoverRowPrices(listOf(priced, line))[1]
        assertEquals(OcrLine("¥528", Box(200, 0, 280, 26)), recovered(digitsOnly))
        assertEquals(OcrLine("¥528", withSymbol.box), recovered(withSymbol))
    }
}
