package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenContextTest {

    private fun item(id: Int, left: Int, top: Int, right: Int, bottom: Int): TranslatedItem =
        TranslatedItem(id, "항목$id", "번역$id", Box(left, top, right, bottom), emptyList())

    @Test
    fun twoColumnProductListKeepsColumnsSeparate() {
        val items = listOf(
            item(0, 0, 0, 480, 50),
            item(1, 0, 60, 200, 100),
            item(2, 0, 110, 300, 150),
            item(3, 520, 0, 1000, 50),
            item(4, 520, 60, 720, 100),
            item(5, 520, 110, 820, 150),
        )

        val groups = ScreenContext.groupIds(items)

        assertEquals(groups[0], groups[1])
        assertEquals(groups[0], groups[2])
        assertEquals(groups[3], groups[4])
        assertEquals(groups[3], groups[5])
        assertFalse(groups[0] == groups[3])
    }

    @Test
    fun detailScreenTitlePriceAndSpecShareOneGroup() {
        val items = listOf(
            item(0, 0, 0, 1000, 80),
            item(1, 0, 90, 300, 140),
            item(2, 0, 150, 600, 190),
        )

        val groups = ScreenContext.groupIds(items)

        assertEquals(groups[0], groups[1])
        assertEquals(groups[0], groups[2])
    }

    @Test
    fun menuRowTabsShareOneGroup() {
        val items = listOf(
            item(0, 0, 0, 150, 50),
            item(1, 180, 0, 330, 50),
            item(2, 360, 0, 510, 50),
        )

        val groups = ScreenContext.groupIds(items)

        assertEquals(groups[0], groups[1])
        assertEquals(groups[0], groups[2])
    }

    @Test
    fun unevenGridUnderWideHeaderKeepsCardsApart() {
        val groups = ScreenContext.groupIds(
            listOf(
                item(0, 30, 0, 1040, 44),
                // 왼쪽 카드: 제목, 가격, 구매 수
                item(1, 36, 60, 512, 103),
                item(2, 40, 118, 170, 168),
                item(3, 196, 129, 402, 161),
                // 오른쪽 카드는 상자가 조금 어긋나고 제목이 두 칸 아래에서 시작한다.
                item(4, 566, 66, 1031, 107),
                item(5, 561, 124, 688, 171),
                item(6, 712, 133, 930, 166),
            )
        )
        assertEquals(1, setOf(groups[1], groups[2], groups[3]).size)
        assertEquals(1, setOf(groups[4], groups[5], groups[6]).size)
        assertFalse(groups[1] == groups[4])
    }

    @Test
    fun cardsStackedWithImagesBetweenAreSeparate() {
        val groups = ScreenContext.groupIds(
            listOf(
                item(0, 36, 0, 512, 43),
                item(1, 40, 58, 170, 108),
                item(2, 38, 640, 505, 684),
                item(3, 41, 699, 180, 747),
            )
        )
        assertEquals(mapOf(0 to 1, 1 to 1, 2 to 2, 3 to 2), groups)
    }

    @Test
    fun singleTitleCardsSideBySideAreNotAMenuRow() {
        val groups = ScreenContext.groupIds(listOf(item(0, 36, 0, 512, 43), item(1, 566, 3, 1031, 44)))
        assertFalse(groups[0] == groups[1])
    }

    @Test
    fun menuRowIsSeparateFromTheGridBelow() {
        val groups = ScreenContext.groupIds(
            listOf(
                item(0, 40, 0, 122, 42),
                item(1, 210, 2, 290, 41),
                item(2, 380, 1, 540, 45),
                item(3, 36, 500, 512, 543),
                item(4, 40, 558, 170, 608),
            )
        )
        assertEquals(1, setOf(groups[0], groups[1], groups[2]).size)
        assertEquals(groups[3], groups[4])
        assertFalse(groups[0] == groups[3])
    }

    @Test
    fun sameScreenJudgedByThirtyPercentOverlapOfCurrent() {
        assertTrue(ScreenContext.isSameScreen(setOf("가", "나"), setOf("가", "나", "다")))
        assertTrue(ScreenContext.isSameScreen(setOf("가"), setOf("가", "나", "다")))
        assertFalse(ScreenContext.isSameScreen(setOf("가"), setOf("가", "나", "다", "라")))
        assertFalse(ScreenContext.isSameScreen(emptySet(), setOf("가")))
        assertFalse(ScreenContext.isSameScreen(setOf("가"), emptySet()))
    }
}
