package com.dualtranslator.app.core

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ModelsTest {
    @Test
    fun boxComputesWidthAndHeight() {
        val box = Box(10, 20, 110, 70)
        assertEquals(100, box.width)
        assertEquals(50, box.height)
    }

    @Test
    fun sharedModelsHoldExpectedFields() {
        val box = Box(0, 0, 50, 20)
        val line = OcrLine("包邮", box)
        val block = TextBlock(line.text, box, lineCount = 1)
        val price = PriceMatch("¥128", BigDecimal("128"))
        val item = TranslatedItem(
            id = 1,
            source = block.text,
            translated = "무료배송",
            box = block.box,
            prices = listOf(price),
        )
        val result = TranslationResult(
            items = listOf(item),
            frameWidth = 1080,
            frameHeight = 2340,
            translationFailed = false,
        )

        assertEquals(1, result.items.size)
        assertEquals(1080, result.frameWidth)
        assertEquals(2340, result.frameHeight)
        assertFalse(result.translationFailed)
    }
}
