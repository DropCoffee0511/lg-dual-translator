package com.dualtranslator.app.core

import java.util.Locale

class PiiMasker {
    data class MaskedText(
        val masked: String,
        val placeholders: Map<String, String>,
    )

    private data class Span(val start: Int, val end: Int)

    private val valueToToken = LinkedHashMap<String, String>()
    private var nextIndex = 1

    fun mask(text: String): MaskedText {
        if (text.isEmpty()) return MaskedText(text, emptyMap())

        // 전각을 반각으로 바꾼 사본에서 패턴을 찾으면 원문과 위치가 그대로 대응한다.
        val normalized = toHalfWidthCopy(text)
        val candidates = mutableListOf<Span>()

        for (m in EMAIL_REGEX.findAll(normalized)) {
            candidates += Span(m.range.first, m.range.last + 1)
        }
        for (m in DIGIT_RUN_REGEX.findAll(normalized)) {
            if (isDateCandidate(m.value)) continue
            val groups = GROUP_SEPARATOR.split(m.value).filter { it.isNotEmpty() }
            val digitCount = groups.sumOf { it.length }
            val shortGroupsOnly = groups.all { it.length < 4 }
            val spacedLongId = shortGroupsOnly &&
                digitCount >= 17 &&
                groups.dropLast(1).all { it.length == 3 }
            val zeroStartPhone = digitCount >= 9 &&
                m.value.first() == '0' &&
                m.value.any { it == ' ' || it == '-' }
            val shouldMask = if (shortGroupsOnly) {
                spacedLongId
            } else {
                digitCount >= 10 || zeroStartPhone
            }
            if (!shouldMask) continue
            // ¥가 바로 앞이거나 元·万이 바로 뒤인 가격은 10자리 미만일 때만 예외로 둔다.
            if (digitCount < 10 && isPriceException(normalized, m)) continue
            candidates += extendedSpan(normalized, m)
        }
        for (m in SPACED_LANDLINE_REGEX.findAll(normalized)) {
            candidates += Span(m.range.first, m.range.last + 1)
        }
        for (m in SPACED_DASH_PHONE_REGEX.findAll(normalized)) {
            if (!isPriceOrUnitBoundedPhoneShape(normalized, m)) {
                candidates += Span(m.range.first, m.range.last + 1)
            }
        }
        for (m in PAREN_AREA_REGEX.findAll(normalized)) {
            if (m.value.count { it.isDigit() } >= 10) {
                candidates += Span(m.range.first, m.range.last + 1)
            }
        }

        if (candidates.isEmpty()) return MaskedText(text, emptyMap())

        val sorted = candidates.sortedWith(
            compareBy<Span> { it.start }.thenByDescending { it.end - it.start },
        )
        val accepted = mutableListOf<Span>()
        var cursor = 0
        for (span in sorted) {
            if (span.start >= cursor) {
                accepted += span
                cursor = span.end
            } else if (span.end > cursor) {
                // 겹친 번호를 버리면 뒷부분이 그대로 전송되므로 앞 구간에 합친다.
                accepted[accepted.lastIndex] = accepted.last().copy(end = span.end)
                cursor = span.end
            }
        }

        val usedInText = LinkedHashMap<String, String>()
        val sb = StringBuilder(text.length)
        var pos = 0
        for (span in accepted) {
            if (span.start > pos) {
                sb.append(text, pos, span.start)
            }
            val original = text.substring(span.start, span.end)
            val token = valueToToken.getOrPut(original) {
                allocateNextToken(text)
            }
            usedInText[token] = original
            sb.append(token)
            pos = span.end
        }
        if (pos < text.length) {
            sb.append(text, pos, text.length)
        }
        return MaskedText(sb.toString(), usedInText)
    }

    private fun allocateNextToken(rawText: String): String {
        while (true) {
            val candidate = "⟦${nextIndex++}⟧"
            if (!rawText.contains(candidate) && !valueToToken.containsValue(candidate)) {
                return candidate
            }
        }
    }

    private fun isDateCandidate(value: String): Boolean = DATE_CANDIDATE.matches(value)

    private fun isPriceException(normalized: String, match: MatchResult): Boolean {
        val before = match.range.first - 1
        if (before >= 0 && (normalized[before] == '¥' || normalized[before] == '￥')) return true
        val after = match.range.last + 1
        return after < normalized.length && (normalized[after] == '元' || normalized[after] == '万')
    }

    // 전화번호 자릿수 모양과 우연히 겹치는 가격·소수·치수·수량 범위를 가리지 않기 위해 앞뒤 경계를 본다.
    private fun isPriceOrUnitBoundedPhoneShape(normalized: String, match: MatchResult): Boolean {
        val start = match.range.first
        val end = match.range.last + 1
        if (start >= 2 && normalized[start - 1] == '.' && normalized[start - 2] in '0'..'9') {
            return true
        }
        var p = start - 1
        while (p >= 0 && normalized[p].isHorizontalSpace()) p--
        if (p >= 0 && (normalized[p] == '¥' || normalized[p] == '￥')) return true

        if (end < normalized.length && normalized[end] == '.' &&
            end + 1 < normalized.length && normalized[end + 1] in '0'..'9'
        ) {
            return true
        }
        if (end < normalized.length && normalized[end].isAsciiLetter()) return true

        return hasTrailingUnit(normalized, end)
    }

    private fun hasTrailingUnit(normalized: String, fromIndex: Int): Boolean {
        var cursor = fromIndex
        while (true) {
            var q = cursor
            while (q < normalized.length && normalized[q].isHorizontalSpace()) q++
            if (q >= normalized.length) return false

            if (normalized[q].isAsciiLetter()) {
                var r = q
                while (r < normalized.length && normalized[r].isAsciiLetter()) r++
                val token = normalized.substring(q, r).lowercase(Locale.ROOT)
                return token in ASCII_UNIT_TOKENS
            }
            val ch = normalized[q]
            if (ch in UNIT_SUFFIX_CHARS) {
                val isSpacedHonorificName = q > cursor &&
                    ch in SURNAME_AMBIGUOUS_UNITS &&
                    HONORIFIC_TITLES.any { normalized.startsWith(it, q + 1) }
                return !isSpacedHonorificName
            }
            // 4단 이상 이어진 숫자 범위 끝에 단위가 붙은 경우도 함께 걸러낸다.
            if (ch == '-') {
                var d = q
                while (d < normalized.length && normalized[d] == '-') d++
                while (d < normalized.length && normalized[d].isHorizontalSpace()) d++
                if (d < normalized.length && normalized[d] in '0'..'9') {
                    while (d < normalized.length && normalized[d] in '0'..'9') d++
                    cursor = d
                    continue
                }
            }
            return false
        }
    }

    private fun Char.isHorizontalSpace(): Boolean =
        this == ' ' || this == '\t' || this == '\u00A0'

    private fun extendedSpan(normalized: String, match: MatchResult): Span {
        var start = match.range.first
        var end = match.range.last + 1
        while (end < normalized.length && normalized[end].isAsciiLetter()) end++

        var i = start - 1
        while (i >= 0 && normalized[i].isAsciiLetter()) i--
        if (i < start - 1) {
            start = i + 1
        } else if (start >= 2 && normalized[start - 1] == ' ') {
            var j = start - 2
            while (j >= 0 && normalized[j].isAsciiLetter()) j--
            if (j < start - 2) start = j + 1
        }
        return Span(start, end)
    }

    private fun Char.isAsciiLetter(): Boolean = this in 'A'..'Z' || this in 'a'..'z'

    private fun toHalfWidthCopy(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            sb.append(
                when (ch) {
                    in '\uFF10'..'\uFF19' -> '0' + (ch - '\uFF10')
                    in '\uFF21'..'\uFF3A' -> 'A' + (ch - '\uFF21')
                    in '\uFF41'..'\uFF5A' -> 'a' + (ch - '\uFF41')
                    '\uFF20' -> '@'
                    '\uFF0E' -> '.'
                    '\uFF0D', in '\u2010'..'\u2015', '\u2212', '\u2500' -> '-'
                    '\uFF08' -> '('
                    '\uFF09' -> ')'
                    '\u3000' -> ' '
                    else -> ch
                }
            )
        }
        return sb.toString()
    }

    companion object {
        private val PLACEHOLDER_REGEX = Regex("""⟦\d+⟧""")
        private val EMAIL_REGEX = Regex("""[A-Za-z0-9._%+-]+ ?@ ?[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
        private val DIGIT_RUN_REGEX = Regex("""\d+(?:(?:\.|-{1,3}|\s+)\d+)*""")
        // 줄표 앞뒤 띄어쓰기는 날짜·가격 범위에도 흔해서, 지역번호로 시작하는 유선 번호에만 허용한다.
        private val SPACED_LANDLINE_REGEX = Regex("""(?<!\d)0\d{2,3}\s*-{1,3}\s*\d{7,8}(?!\d)""")
        private val GROUP_SEPARATOR = Regex("""[\s.-]+""")
        private val DATE_CANDIDATE = Regex("""\d{4}-\d{2}-\d{2}(?:\s+\d{2})?""")
        private val PAREN_AREA_REGEX = Regex("""\(\d{2,4}\)\s*-{0,3}\s*\d(?:[ .-]?\d)*""")
        private const val SPACED_DASH_SEP = """[ \t\u00A0]{0,4}+-++[ \t\u00A0]{0,4}+"""
        private val SPACED_DASH_PHONE_REGEX = Regex(
            """(?<!\d)(?:1[3-9]\d${SPACED_DASH_SEP}\d{4}${SPACED_DASH_SEP}\d{4}|(?:400|800)${SPACED_DASH_SEP}(?:\d{3}${SPACED_DASH_SEP}\d{4}|\d{4}${SPACED_DASH_SEP}\d{3}))(?!\d)""",
        )
        private const val UNIT_SUFFIX_CHARS =
            "元万亿角毛克斤两吨磅毫升厘米里亩寸尺码个件包盒瓶罐袋箱条片张只双套支根颗粒桶杯份瓦安伏度岁折+%℃°"
        private const val SURNAME_AMBIGUOUS_UNITS = "万包米毛张里"
        private val HONORIFIC_TITLES = listOf("先生", "女士", "小姐", "老师", "师傅", "经理")
        private val ASCII_UNIT_TOKENS = setOf(
            "mm", "cm", "dm", "m", "km", "in", "ft", "yd",
            "mg", "g", "kg", "lb", "oz", "t",
            "ml", "cl", "dl", "l",
            "w", "kw", "mw", "v", "kv", "mv", "a", "ma", "mah", "wh", "kwh", "hz", "khz", "mhz", "ghz",
            "b", "kb", "mb", "gb", "tb",
            "px", "pt", "dp", "sp", "fps", "dpi", "ppi",
            "pc", "pcs", "ea", "set", "sets", "pack", "packs",
            "s", "ms", "min", "mins", "h", "hr", "hrs",
        )

        fun unmask(text: String, placeholders: Map<String, String>): String {
            if (placeholders.isEmpty() || text.isEmpty()) return text
            return PLACEHOLDER_REGEX.replace(text) { match ->
                placeholders[match.value] ?: match.value
            }
        }
    }
}
