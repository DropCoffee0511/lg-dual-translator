package com.dualtranslator.app.core

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PriceParserTest {

    private fun assertPrices(input: String, vararg expected: String) {
        val actual = PriceParser.extract(input)
        assertEquals(
            "입력='$input' 가격 개수",
            expected.size,
            actual.size,
        )
        expected.forEachIndexed { index, expectedCny ->
            assertEquals(
                "입력='$input' ${index}번째 가격",
                0,
                BigDecimal(expectedCny).compareTo(actual[index].cny),
            )
        }
    }

    @Test
    fun extractsSymbolPrefixedPrices() {
        assertPrices("¥128", "128")
        assertPrices("￥99.5", "99.5")
    }

    @Test
    fun extractsYuanSuffixedPrice() {
        assertPrices("128元", "128")
    }

    @Test
    fun extractsRmbPrices() {
        assertPrices("RMB 50", "50")
        assertPrices("RMB50", "50")
    }

    @Test
    fun extractsPriceWithSpaceAfterSymbol() {
        assertPrices("¥ 128", "128")
    }

    @Test
    fun extractsThousandsAndDecimals() {
        assertPrices("¥1,299.00", "1299")
    }

    @Test
    fun doesNotDuplicateSymbolAndYuanPrice() {
        assertPrices("¥99元", "99")
    }

    @Test
    fun extractsBothEndsOfPriceRange() {
        assertPrices("¥99-199", "99", "199")
    }

    @Test
    fun extractsMultiplePricesInText() {
        assertPrices("券后¥59.9 原价¥128", "59.9", "128")
    }

    @Test
    fun expandsTenThousandUnit() {
        assertPrices("1.2万元", "12000")
    }

    @Test
    fun extractsPriceFollowedByStartingCharacter() {
        assertPrices("128元起", "128")
    }

    @Test
    fun ignoresNonPriceNumbersAndSymbols() {
        val inputs = listOf("已售2000+", "满300减40", "175/92A", "¥", "")
        inputs.forEach { input ->
            assertTrue("입력='$input'은 가격이 없어야 함", PriceParser.extract(input).isEmpty())
        }
    }
}
