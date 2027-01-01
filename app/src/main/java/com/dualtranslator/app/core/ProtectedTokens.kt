package com.dualtranslator.app.core

object ProtectedTokens {

    data class Found(val text: String, val range: IntRange)

    // 모델명·규격·영문 상표 연속은 번역기가 바꾸기 쉬우므로 원문 그대로 남긴다.
    private val PHRASE = Regex("""[A-Za-z]+\s+\d[A-Za-z0-9]*(?:\.\d+)?(?:-[A-Za-z0-9]+)*""")
    private val BRAND = Regex("""[A-Z][A-Za-z]+(?:\s+[A-Z][A-Za-z]+)+""")
    private val NUMBER_UNIT = Regex(
        """\d+(?:\.\d+)?\s*(?:MHz|GHz|THz|mAh|Ah|Wh|GB|TB|PB|MB|KB|kg|KG|mm|cm|km|G|g|m|W|V)(?![A-Za-z0-9])"""
    )
    private val RUN = Regex("""[A-Za-z0-9]+(?:[.-][A-Za-z0-9]+)*""")

    private val WHITESPACE = Regex("\\s+")

    fun find(text: String): List<Found> {
        val found = mutableListOf<Found>()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            val match = when {
                ch.isAsciiLetter() -> anchored(PHRASE, text, i)
                    ?: anchored(BRAND, text, i)
                    ?: anchored(RUN, text, i)?.takeIf { isMixed(it.value) }
                ch.isAsciiDigit() -> anchored(NUMBER_UNIT, text, i)
                    ?: anchored(RUN, text, i)?.takeIf { isMixed(it.value) }
                else -> null
            }
            if (match != null) {
                val end = runEnd(text, match.range.last + 1)
                found += Found(text.substring(i, end), i until end)
                i = end
            } else {
                // 단어 중간에서 토큰이 시작되지 않게 이어진 영문·숫자를 통째로 건너뛴다.
                i = runEnd(text, i + 1)
            }
        }
        return found
    }

    /** [from] 바로 앞 글자에서 이어지는 영문·숫자(소수점 포함)의 끝. 앞 글자가 영문·숫자가 아니면 [from] 그대로다. */
    private fun runEnd(text: String, from: Int): Int {
        if (!text[from - 1].isAsciiAlphaNumeric()) return from
        var end = from
        while (end < text.length) {
            val decimalPoint = text[end] == '.' && text[end - 1].isAsciiDigit() &&
                end + 1 < text.length && text[end + 1].isAsciiDigit()
            if (!text[end].isAsciiAlphaNumeric() && !decimalPoint) break
            end++
        }
        return end
    }

    private fun anchored(pattern: Regex, text: String, start: Int): MatchResult? =
        pattern.find(text, start)?.takeIf { it.range.first == start }

    private fun isMixed(value: String): Boolean =
        value.any { it.isAsciiLetter() } && value.any { it.isAsciiDigit() }

    fun isPreserved(original: String, translated: String): Boolean {
        return find(original)
            .groupingBy { normalize(it.text) }
            .eachCount()
            .all { (token, count) -> countOccurrences(translated, token) >= count }
    }

    private fun Char.isAsciiAlphaNumeric(): Boolean =
        this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9'

    private fun Char.isAsciiLetter(): Boolean =
        this in 'A'..'Z' || this in 'a'..'z'

    private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

    fun restore(original: String, translated: String): String {
        var out = translated
        for (token in find(original).map { it.text }.distinct()) {
            out = tokenPattern(token).replace(out) { token }
        }
        return out
    }

    private fun tokenPattern(token: String): Regex {
        val patternText = buildString {
            token.forEachIndexed { index, ch ->
                if (index > 0) append("""\s*""")
                if (ch.isWhitespace()) append("""\s*""") else append(Regex.escape(ch.toString()))
            }
        }
        return Regex(patternText, RegexOption.IGNORE_CASE)
    }

    private fun normalize(s: String): String =
        WHITESPACE.replace(s, "").lowercase()

    private fun countOccurrences(text: String, normalizedToken: String): Int {
        if (normalizedToken.isEmpty()) return 0
        var count = 0
        for (match in tokenPattern(normalizedToken).findAll(text)) {
            // 앞뒤가 영문·숫자인 자리에 있는 부분 문자열은 온전한 토큰으로 세지 않는다.
            val beforeOk =
                match.range.first == 0 || !text[match.range.first - 1].isAsciiAlphaNumeric()
            val afterIndex = match.range.last + 1
            val afterOk = afterIndex >= text.length || !text[afterIndex].isAsciiAlphaNumeric()
            if (beforeOk && afterOk) count++
        }
        return count
    }
}
