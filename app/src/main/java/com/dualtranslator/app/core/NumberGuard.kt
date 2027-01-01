package com.dualtranslator.app.core

import java.math.BigDecimal

object NumberGuard {

    private data class NumberKey(val value: String, val tenThousand: Boolean, val unit: String)

    fun isPreserved(original: String, translated: String): Boolean {
        val originalArabic = extractArabic(original)
        val translatedArabic = extractArabic(translated)
        val explanationPool = hanExplanationPool(original).toMutableList()
        val remaining = originalArabic.toMutableList()

        for (key in translatedArabic) {
            val matchIndex = remaining.indexOfFirst { candidate ->
                candidate.value == key.value &&
                    candidate.tenThousand == key.tenThousand &&
                    (candidate.unit == key.unit ||
                        (candidate.unit == UNIT_NONE && key.unit == UNIT_CURRENCY))
            }
            if (matchIndex >= 0) {
                remaining.removeAt(matchIndex)
                continue
            }
            val poolIndex = explanationPool.indexOf(key.value)
            if (poolIndex < 0) return false
            explanationPool.removeAt(poolIndex)
        }
        if (remaining.isNotEmpty()) return false

        return discountOrderPreserved(original, translatedArabic)
    }

    private fun discountOrderPreserved(original: String, translatedArabic: List<NumberKey>): Boolean {
        val normalizedOriginal = toHalfWidth(original)
        val values = translatedArabic.map { it.value }
        for (match in FULL_REDUCTION.findAll(normalizedOriginal)) {
            val threshold = normalizeValue(BigDecimal(match.groupValues[1].replace(",", "")))
            val reduction = normalizeValue(BigDecimal(match.groupValues[2].replace(",", "")))
            val thresholdIndex = values.indexOf(threshold)
            if (thresholdIndex < 0) return false
            val reductionIndex = (thresholdIndex + 1 until values.size)
                .firstOrNull { values[it] == reduction }
                ?: values.indexOf(reduction)
            if (reductionIndex < 0 || thresholdIndex > reductionIndex) return false
        }
        return true
    }

    private fun extractArabic(text: String): List<NumberKey> {
        val normalized = toHalfWidth(text)
        val keys = mutableListOf<NumberKey>()
        for (match in NUMBER_REGEX.findAll(normalized)) {
            val value = BigDecimal(match.groupValues[1].replace(",", ""))
            val prefixCurrency = isCurrencyPrefix(normalized, match.range.first)
            var index = skipSpaces(normalized, match.range.last + 1)
            var tenThousand = false
            var unit = if (prefixCurrency) UNIT_CURRENCY else UNIT_NONE

            when {
                normalized.startsWith("위안", index) ||
                    normalized.getOrNull(index) == '元' ||
                    normalized.startsWith("人民币", index) -> unit = UNIT_CURRENCY
                normalized.startsWith("달러", index) -> unit = "UNIT:USD"
                normalized.startsWith("엔화", index) ||
                    (normalized.startsWith("엔", index) && isUnitBoundary(normalized, index + 1)) ->
                    unit = "UNIT:JPY"
                normalized.startsWith("원", index) && isUnitBoundary(normalized, index + 1) ->
                    unit = "UNIT:KRW"
                normalized.getOrNull(index) == '折' -> {
                    val discountPercent = if (value >= BigDecimal.TEN) {
                        BigDecimal.valueOf(100) - value
                    } else {
                        (BigDecimal.TEN - value) * BigDecimal.TEN
                    }
                    keys += NumberKey(
                        value = normalizeValue(discountPercent),
                        tenThousand = false,
                        unit = UNIT_DISCOUNT,
                    )
                    continue
                }
                normalized.getOrNull(index) == '%' -> {
                    val afterPercent = skipSpaces(normalized, index + 1)
                    unit = if (normalized.startsWith("할인", afterPercent)) {
                        UNIT_DISCOUNT
                    } else {
                        "UNIT:%"
                    }
                }
                normalized.getOrNull(index) == '万' || normalized.startsWith("만", index) -> {
                    tenThousand = true
                    index = skipSpaces(normalized, index + 1)
                    suffixUnit(normalized, index)?.let { unit = it }
                }
                else -> suffixUnit(normalized, index)?.let { unit = it }
            }

            keys += NumberKey(normalizeValue(value), tenThousand, unit)
        }
        return keys
    }

    private fun suffixUnit(text: String, start: Int): String? {
        // 긴 단위부터 확인해 앞부분만 잘라 다른 단위로 오인하지 않는다.
        val hangulUnits = listOf(
            "킬로그램" to "UNIT:KG",
            "센티미터" to "UNIT:CM",
            "밀리미터" to "UNIT:MM",
            "밀리리터" to "UNIT:ML",
            "그램" to "UNIT:GRAM",
            "미터" to "UNIT:METER",
            "리터" to "UNIT:LITER",
            "위안" to UNIT_CURRENCY,
            "달러" to "UNIT:USD",
        )
        for ((word, unit) in hangulUnits) {
            if (text.startsWith(word, start)) return unit
        }
        if (text.startsWith("엔화", start) ||
            (text.startsWith("엔", start) && isUnitBoundary(text, start + 1))
        ) {
            return "UNIT:JPY"
        }
        if (text.startsWith("원", start) && isUnitBoundary(text, start + 1)) {
            return "UNIT:KRW"
        }

        val hanUnits = listOf(
            "人民币" to UNIT_CURRENCY,
            "千克" to "UNIT:KG",
            "公斤" to "UNIT:KG",
            "厘米" to "UNIT:CM",
            "毫米" to "UNIT:MM",
            "毫升" to "UNIT:ML",
            "克" to "UNIT:GRAM",
            "升" to "UNIT:LITER",
            "米" to "UNIT:METER",
        )
        for ((word, unit) in hanUnits) {
            if (text.startsWith(word, start)) return unit
        }
        if (text.getOrNull(start) == '元') return UNIT_CURRENCY

        val latin = LATIN_UNIT.find(text, start)?.takeIf { it.range.first == start } ?: return null
        val word = latin.value.lowercase()
        return when (word) {
            "g" -> "UNIT:GRAM"
            "m" -> "UNIT:METER"
            "l" -> "UNIT:LITER"
            "kg" -> "UNIT:KG"
            "cm" -> "UNIT:CM"
            "mm" -> "UNIT:MM"
            "ml" -> "UNIT:ML"
            "mhz" -> "UNIT:MHZ"
            "ghz" -> "UNIT:GHZ"
            else -> "UNIT:$word"
        }
    }

    private fun isUnitBoundary(text: String, index: Int): Boolean {
        if (index >= text.length) return true
        val ch = text[index]
        return !(ch in '\uAC00'..'\uD7A3')
    }

    private fun isCurrencyPrefix(text: String, numberStart: Int): Boolean {
        var i = numberStart - 1
        while (i >= 0 && text[i] == ' ') i--
        return i >= 0 && (text[i] == '¥' || text[i] == '￥')
    }

    private fun skipSpaces(text: String, from: Int): Int {
        var i = from
        while (i < text.length && text[i] == ' ') i++
        return i
    }

    private fun hanExplanationPool(text: String): MutableList<String> {
        val normalized = toHalfWidth(text)
        val pool = mutableListOf<String>()
        for (i in normalized.indices) {
            if (i > 0 && normalized[i - 1].isAsciiDigit()) continue
            if (normalized[i] == '半') {
                pool += "0.5"
                pool += "50"
                continue
            }
            val value = HAN_NUMBERS[normalized[i]] ?: continue
            pool += value
        }
        return pool
    }

    private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

    private fun normalizeValue(value: BigDecimal): String =
        value.stripTrailingZeros().toPlainString()

    private fun toHalfWidth(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            sb.append(
                when (ch) {
                    in '\uFF10'..'\uFF19' -> '0' + (ch - '\uFF10')
                    in '\uFF21'..'\uFF3A' -> 'A' + (ch - '\uFF21')
                    in '\uFF41'..'\uFF5A' -> 'a' + (ch - '\uFF41')
                    '\uFF0E' -> '.'
                    '\uFF0C' -> ','
                    '\uFF05' -> '%'
                    '\uFF0D' -> '-'
                    '\u3000' -> ' '
                    else -> ch
                }
            )
        }
        return sb.toString()
    }

    private val NUMBER_REGEX = Regex("""(\d[\d,]*(?:\.\d+)?)""")
    private val LATIN_UNIT = Regex("""[A-Za-z%]+""")
    private val FULL_REDUCTION = Regex("""满\s*(\d[\d,]*(?:\.\d+)?)\s*减\s*(\d[\d,]*(?:\.\d+)?)""")

    private const val UNIT_NONE = "NONE"
    private const val UNIT_CURRENCY = "CURRENCY"
    private const val UNIT_DISCOUNT = "DISCOUNT"

    private val HAN_NUMBERS = mapOf(
        '一' to "1",
        '二' to "2",
        '两' to "2",
        '三' to "3",
        '四' to "4",
        '五' to "5",
        '六' to "6",
        '七' to "7",
        '八' to "8",
        '九' to "9",
        '十' to "10",
        '百' to "100",
        '千' to "1000",
        '万' to "10000",
    )
}
