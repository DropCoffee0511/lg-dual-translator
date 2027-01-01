package com.dualtranslator.app.core

import kotlin.math.max
import kotlin.math.min

object ParagraphMerger {

    private class BlockState(
        var text: String,
        var box: Box,
        var lineCount: Int,
        var lastLine: OcrLine,
        var confidence: Float,
    )

    fun merge(lines: List<OcrLine>): List<TextBlock> {
        val sorted = lines.sortedWith(compareBy({ it.box.top }, { it.box.left }))
        val blocks = mutableListOf<BlockState>()

        for (line in sorted) {
            // 합집합 박스가 아니라 블록의 마지막 줄과 비교해야 3줄째 병합이 끊기지 않는다.
            val target = blocks
                .filter { canMerge(it.lastLine, line) }
                .minByOrNull { verticalGap(it.lastLine, line) }

            if (target == null) {
                blocks += BlockState(
                    line.text,
                    line.box,
                    lineCount = 1,
                    lastLine = line,
                    confidence = line.confidence,
                )
            } else {
                target.text += line.text
                target.box = union(target.box, line.box)
                target.lineCount += 1
                target.lastLine = line
                target.confidence = min(target.confidence, line.confidence)
            }
        }

        return blocks
            .map { TextBlock(it.text, it.box, it.lineCount, it.confidence) }
            .sortedWith(compareBy({ it.box.top }, { it.box.left }))
    }

    private fun canMerge(lastLine: OcrLine, line: OcrLine): Boolean {
        if (isShortHanPriceLine(lastLine) || isShortHanPriceLine(line)) return false

        val lastBox = lastLine.box
        val box = line.box
        val minHeight = min(lastBox.height, box.height)
        if (minHeight <= 0) return false
        if (verticalGap(lastLine, line).toDouble() > minHeight * 0.6) return false

        val overlap = min(lastBox.right, box.right) - max(lastBox.left, box.left)
        if (overlap.toDouble() < min(lastBox.width, box.width) * 0.5) return false

        val ratio = max(lastBox.height, box.height).toDouble() / minHeight
        return ratio <= 1.5
    }

    private fun verticalGap(lastLine: OcrLine, line: OcrLine): Int =
        line.box.top - lastLine.box.bottom

    // 가격 판정은 PriceParser를 재사용한다. 가격 표기를 뺀 한자가 6자 이하인 줄은 본문과 섞지 않는다.
    private fun isShortHanPriceLine(line: OcrLine): Boolean {
        val prices = PriceParser.extract(line.text)
        if (prices.isEmpty()) return false
        val withoutPrices = prices.fold(line.text) { acc, price -> acc.replace(price.raw, "") }
        val hanCount = withoutPrices.codePoints()
            .filter { BlockFilter.hasHan(String(Character.toChars(it))) }
            .count()
        return hanCount <= 6
    }

    private fun union(a: Box, b: Box): Box = Box(
        left = min(a.left, b.left),
        top = min(a.top, b.top),
        right = max(a.right, b.right),
        bottom = max(a.bottom, b.bottom),
    )
}
