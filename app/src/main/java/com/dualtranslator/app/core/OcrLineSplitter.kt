package com.dualtranslator.app.core

object OcrLineSplitter {
    // 낱말 사이 공백은 글자 높이의 0.3배, 전각 문장부호 뒤는 0.7배 안팎이라 그보다 넓어야 다른 칸으로 본다.
    private const val COLUMN_GAP_RATIO = 0.9

    // 자간이 넓은 가격 숫자(¥1 299)는 웬만해서는 나누지 않는다.
    private const val NUMBER_GAP_RATIO = 2.5

    /** 탭·아이콘 이름처럼 나란히 놓인 칸을 OCR이 한 줄로 읽었을 때, 글자 간격이 넓은 곳에서 나눈다. */
    fun split(line: OcrLine, symbols: List<OcrLine>): List<OcrLine> {
        if (symbols.isEmpty() || symbols.any { it.text.isEmpty() }) return listOf(line)
        if (symbols.size == 1) {
            val single = symbols.single()
            return if (line.text.trim() == single.text) {
                listOf(line.copy(symbols = listOf(OcrSymbol(single.text, single.box))))
            } else {
                listOf(line)
            }
        }
        val parts = mutableListOf<OcrLine>()
        var textStart = 0
        var symbolStart = 0
        var cursor = 0
        var left = symbols.first().box.left
        var right = left
        for ((index, symbol) in symbols.withIndex()) {
            while (cursor < line.text.length && line.text[cursor].isWhitespace()) cursor++
            if (!line.text.startsWith(symbol.text, cursor)) return listOf(line)
            val ratio =
                if (index > 0 && isInsideNumber(symbols[index - 1].text, symbol.text)) NUMBER_GAP_RATIO
                else COLUMN_GAP_RATIO
            if (index > 0 && symbol.box.left - right > line.box.height * ratio) {
                parts += part(line, textStart, cursor, left, right, symbols.subList(symbolStart, index))
                textStart = cursor
                symbolStart = index
                left = symbol.box.left
                right = symbol.box.right
            }
            right = maxOf(right, symbol.box.right)
            cursor += symbol.text.length
        }
        if (line.text.substring(cursor).isNotBlank()) return listOf(line)
        if (parts.isEmpty()) {
            return listOf(line.copy(symbols = symbols.map { OcrSymbol(it.text, it.box) }))
        }
        parts += part(line, textStart, line.text.length, left, right, symbols.subList(symbolStart, symbols.size))
        return parts
    }

    private fun isInsideNumber(before: String, after: String): Boolean =
        before.last().let { it.isDigit() || it in "¥￥.," } && after.first().let { it.isDigit() || it in ".," }

    private fun part(line: OcrLine, from: Int, to: Int, left: Int, right: Int, partSymbols: List<OcrLine>) =
        OcrLine(
            text = line.text.substring(from, to).trim(),
            box = Box(left, line.box.top, right, line.box.bottom),
            confidence = line.confidence,
            symbols = partSymbols.map { OcrSymbol(it.text, it.box) },
        )
}
