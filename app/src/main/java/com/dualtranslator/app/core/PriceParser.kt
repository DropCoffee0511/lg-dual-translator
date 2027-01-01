package com.dualtranslator.app.core

import java.math.BigDecimal

object PriceParser {
    // 쉼표 포함 여부와 무관하게 정수부 형식을 먼저 고정해 소수점 해석이 흔들리지 않게 한다.
    private const val NUMBER = """(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?"""

    // 한 번의 스캔으로 겹치는 표기를 모두 잡아 ¥99元 같은 입력에서 중복이 생기지 않게 한다.
    private val PATTERN = Regex(
        """(?:[¥￥]|(?i:RMB))\s*(?<start>$NUMBER)\s*[-–—~～]\s*(?<end>$NUMBER)(?<tenThousand>万)?(?:元)?""" +
            """|(?:[¥￥]|(?i:RMB))\s*(?<symbol>$NUMBER)(?<symbolWan>万)?(?:元)?""" +
            """|(?<yuan>$NUMBER)(?<yuanWan>万)?元"""
    )

    fun extract(text: String): List<PriceMatch> {
        if (text.isEmpty()) return emptyList()
        val results = mutableListOf<PriceMatch>()
        for (match in PATTERN.findAll(text)) {
            val startGroup = match.groups["start"]
            val endGroup = match.groups["end"]
            if (startGroup != null && endGroup != null) {
                val tenThousand = match.groups["tenThousand"] != null
                val firstRaw = text.substring(match.range.first, startGroup.range.last + 1)
                val secondRaw = text.substring(endGroup.range.first, match.range.last + 1)
                results += PriceMatch(firstRaw, parseCny(startGroup.value, tenThousand = false))
                results += PriceMatch(secondRaw, parseCny(endGroup.value, tenThousand = tenThousand))
                continue
            }
            val symbolGroup = match.groups["symbol"]
            if (symbolGroup != null) {
                results += PriceMatch(
                    match.value,
                    parseCny(symbolGroup.value, tenThousand = match.groups["symbolWan"] != null),
                )
                continue
            }
            val yuanGroup = match.groups["yuan"]
            if (yuanGroup != null) {
                results += PriceMatch(
                    match.value,
                    parseCny(yuanGroup.value, tenThousand = match.groups["yuanWan"] != null),
                )
            }
        }
        return results
    }

    private fun parseCny(numberText: String, tenThousand: Boolean): BigDecimal {
        val value = BigDecimal(numberText.replace(",", ""))
        return if (tenThousand) value.multiply(BigDecimal.valueOf(10_000L)) else value
    }
}
