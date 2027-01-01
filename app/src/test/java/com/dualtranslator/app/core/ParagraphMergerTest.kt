package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParagraphMergerTest {

    private fun line(text: String, left: Int, top: Int, right: Int, bottom: Int): OcrLine =
        OcrLine(text, Box(left, top, right, bottom))

    @Test
    fun mergesTwoAdjacentLines() {
        val blocks = ParagraphMerger.merge(
            listOf(
                line("第一行", 0, 0, 200, 40),
                line("第二行", 10, 50, 210, 90),
            )
        )

        assertEquals(1, blocks.size)
        assertEquals(2, blocks[0].lineCount)
        assertEquals("第一行第二行", blocks[0].text)
        assertEquals(Box(0, 0, 210, 90), blocks[0].box)
    }

    @Test
    fun mergesThreeLinesComparingAgainstLastLine() {
        val blocks = ParagraphMerger.merge(
            listOf(
                line("一", 0, 0, 200, 40),
                line("二", 0, 50, 200, 90),
                line("三", 0, 100, 200, 140),
            )
        )

        assertEquals(1, blocks.size)
        assertEquals(3, blocks[0].lineCount)
        assertEquals(Box(0, 0, 200, 140), blocks[0].box)
    }

    @Test
    fun mergesTwoColumnsIndependently() {
        val blocks = ParagraphMerger.merge(
            listOf(
                line("左一", 0, 0, 400, 40),
                line("右一", 500, 0, 900, 40),
                line("左二", 0, 50, 400, 90),
                line("右二", 500, 50, 900, 90),
            )
        )

        assertEquals(2, blocks.size)
        assertEquals("左一左二", blocks[0].text)
        assertEquals(Box(0, 0, 400, 90), blocks[0].box)
        assertEquals("右一右二", blocks[1].text)
        assertEquals(Box(500, 0, 900, 90), blocks[1].box)
    }

    @Test
    fun doesNotMergePriceOnlyLineBelowTitle() {
        val blocks = ParagraphMerger.merge(
            listOf(
                line("商品标题", 0, 0, 200, 40),
                line("¥128", 10, 50, 110, 90),
            )
        )

        assertEquals(2, blocks.size)
    }

    @Test
    fun doesNotMergeLinesWithVeryDifferentHeights() {
        val blocks = ParagraphMerger.merge(
            listOf(
                line("小字", 0, 0, 200, 20),
                line("大字", 0, 30, 200, 90),
            )
        )

        assertEquals(2, blocks.size)
    }

    @Test
    fun doesNotMergeShortHanLineContainingPrice() {
        val blocks = ParagraphMerger.merge(
            listOf(
                line("商品标题", 0, 0, 200, 40),
                line("券后¥45.8", 10, 50, 210, 90),
            )
        )

        assertEquals(2, blocks.size)
    }

    @Test
    fun doesNotMergeSixHanLineContainingPrice() {
        val blocks = ParagraphMerger.merge(
            listOf(
                line("商品标题", 0, 0, 200, 40),
                line("非常值得购买¥99", 10, 50, 210, 90),
            )
        )

        assertEquals(2, blocks.size)
    }

    @Test
    fun mergesReviewSentenceContainingPrice() {
        val sentence = "会回答所有的问题。花了¥99.5买的，性价比"
        val blocks = ParagraphMerger.merge(
            listOf(
                line(sentence, 0, 0, 600, 40),
                line("很好用", 0, 50, 200, 90),
            )
        )

        assertEquals(1, blocks.size)
        assertEquals(2, blocks[0].lineCount)
        assertEquals(sentence + "很好用", blocks[0].text)
    }

    @Test
    fun mergedBlockConfidenceIsMinimumLineConfidence() {
        val blocks = ParagraphMerger.merge(
            listOf(
                OcrLine("第一行", Box(0, 0, 200, 40), confidence = 0.9f),
                OcrLine("第二行", Box(0, 50, 200, 90), confidence = 0.3f),
            )
        )

        assertEquals(1, blocks.size)
        assertEquals(0.3f, blocks[0].confidence, 0.001f)
    }

    @Test
    fun emptyInputReturnsEmpty() {
        assertTrue(ParagraphMerger.merge(emptyList()).isEmpty())
    }
}
