package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrTextCleanerTest {

    @Test
    fun replacesBracketAndBarCharactersWithSpaces() {
        assertEquals("包邮 七天无理由 运费险", OcrTextCleaner.clean("包郎][七天无理由|运费险|"))
        assertEquals("商品评价好评 98%", OcrTextCleaner.clean("|商品评价好评 98%"))
        assertEquals("包邮 现货", OcrTextCleaner.clean("[包邮]|[现货]"))
    }

    @Test
    fun collapsesWhitespaceAndTrims() {
        assertEquals("包邮 现货", OcrTextCleaner.clean("  包邮   现货  "))
    }

    @Test
    fun convertsTraditionalAndVariantCharactersToSimplified() {
        assertEquals("减内户没费险险间", OcrTextCleaner.clean("減內戶沒費険險間"))
        assertEquals("装飾", OcrTextCleaner.clean("裝飾"))
    }

    @Test
    fun correctsKnownMisreadings() {
        assertEquals("包邮", OcrTextCleaner.clean("包郎"))
        assertEquals("定金", OcrTextCleaner.clean("定全"))
        assertEquals("满减", OcrTextCleaner.clean("满减减"))
        assertEquals("满减", OcrTextCleaner.clean("满减減"))
        assertEquals("清单", OcrTextCleaner.clean("请单"))
    }

    @Test
    fun correctsMisreadLightweight() {
        assertEquals("轻便防滑", OcrTextCleaner.clean("轻使防滑"))
    }

    @Test
    fun dropsWonEstimateThatOcrReadsAsYuan() {
        assertEquals("100+人付款", OcrTextCleaner.clean("约¥170783 100+人付款"))
        assertEquals("100+人付款", OcrTextCleaner.clean("约4 3986 100+人付款"))
        assertEquals("50+人付款", OcrTextCleaner.clean("约44196 50+人付款"))
        assertEquals("1万+人付款", OcrTextCleaner.clean("约₩12,169  1万+人付款"))
        assertEquals("", OcrTextCleaner.clean("约4419650+人付款"))
        assertEquals("", OcrTextCleaner.clean("约要R305n+人付款"))
        assertEquals("约50+人付款", OcrTextCleaner.clean("约50+人付款"))
        assertEquals("", OcrTextCleaner.clean("约¥170783"))
        assertEquals("", OcrTextCleaner.clean("约4 3986"))
    }

    @Test
    fun keepsOtherApproximateValuesAndPrices() {
        for (text in listOf("约2.5KG", "约300克", "约10天发货", "¥814 补贴后", "券后约¥128", "毛重约2500克")) {
            assertEquals(text, OcrTextCleaner.clean(text))
        }
    }

    @Test
    fun dropsIconsReadAsCharacters() {
        assertEquals("推荐", OcrTextCleaner.clean("o推荐"))
        assertEquals("", OcrTextCleaner.clean("回0"))
        assertEquals("", OcrTextCleaner.clean("淘"))
        assertEquals("淘宝", OcrTextCleaner.clean("淘宝"))
        assertEquals("0元", OcrTextCleaner.clean("0元"))
        assertEquals("回头客", OcrTextCleaner.clean("回头客"))
    }

    @Test
    fun dropsCameraIconReadAsHanWithStroke() {
        assertEquals("", OcrTextCleaner.clean("回l"))
        assertEquals("回头客", OcrTextCleaner.clean("回头客"))
    }

    @Test
    fun convertsTraditionalSalesPhraseCharactersToSimplified() {
        assertEquals("销满评价货购仅则", OcrTextCleaner.clean("銷滿評價貨購僅則"))
        assertEquals("月销100万+", OcrTextCleaner.clean("月銷100萬+"))
        assertEquals("满100减50", OcrTextCleaner.clean("滿100減50"))
        assertEquals("100+条评价", OcrTextCleaner.clean("100+條評價"))
        assertEquals("48小时内发货", OcrTextCleaner.clean("48小時內發貨"))
        assertEquals("限购5件 仅剩3件", OcrTextCleaner.clean("限購5件 僅剩3件"))
    }
}
