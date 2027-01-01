package com.dualtranslator.app.core

import java.math.BigDecimal

object PriceHints {
    private const val MISSED_SYMBOL_RATIO = 1.2
    private const val SAME_ROW_OVERLAP = 0.3

    // 오버레이는 원문 박스보다 3px 넓게 지우므로 이웃 글자와 그만큼 떨어뜨린다.
    private const val NEIGHBOR_CLEARANCE_PX = 3

    private const val NUMBER = """(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?"""

    private val WHOLE_LINE_SYMBOL = Regex("""^([YyVv*])($NUMBER)(起?)$""")

    // 긴 키워드부터 번갈아 맞춰야 券后价가 券后보다 먼저 잡힌다.
    private val KEYWORD_PRICE = Regex("""(券后价|券后|到手价|活动价|秒杀价|现价|原价)[YyVv*]?($NUMBER)""")

    private val BARE_NUMBER = Regex("""^($NUMBER)(起?)$""")

    private val PRODUCT_MODEL_LINE = Regex("""^([YyVv])($NUMBER)(起?)$""")

    private val PRICED_LINE = Regex("""^[¥￥]($NUMBER)(起?)$""")

    fun normalize(text: String): String {
        val trimmed = text.trim()
        WHOLE_LINE_SYMBOL.matchEntire(trimmed)?.let { match ->
            val number = match.groupValues[2]
            if (number.count { it.isDigit() } < 2) return text
            return "¥" + number + match.groupValues[3]
        }
        return KEYWORD_PRICE.replace(trimmed) { match ->
            match.groupValues[1] + "¥" + match.groupValues[2]
        }
    }

    fun normalizeAll(texts: List<String>): List<String> {
        val normalized = texts.map { normalize(it) }
        return texts.mapIndexed { index, original ->
            val token = productModelToken(original)
            if (token != null && texts.indices.any { it != index && containsLongerToken(texts[it], token) }) {
                original
            } else {
                normalized[index]
            }
        }
    }

    fun recoverRowPrices(
        lines: List<OcrLine>,
        eligiblePeerIndices: Set<Int>? = null,
    ): List<OcrLine> {
        // 처음부터 가격으로 읽힌 줄만 근거로 삼아 되살린 가격으로 다른 숫자를 잇달아 살리지 않는다.
        // 근거를 제한하면 지정한 줄(처음부터 읽힌 줄이나 화소로 바로잡은 줄)만 근거가 된다.
        val allPricedIndices = lines.indices
            .filter { PRICED_LINE.matches(lines[it].text.trim()) }
            .toSet()
        val pricedIndices = if (eligiblePeerIndices == null) {
            allPricedIndices
        } else {
            eligiblePeerIndices.intersect(allPricedIndices)
        }
        return lines.mapIndexed { index, line ->
            val trimmed = line.text.trim()
            val isCandidate = index !in pricedIndices &&
                isBareNumber(trimmed) &&
                trimmed.count { it.isDigit() } >= 2
            val peer = if (isCandidate) pricedIndices.firstOrNull { sameRow(lines[it].box, line.box) } else null
            if (peer != null) {
                // 박스가 이미 ¥까지 감싼 경우가 있어, 나란한 가격의 글자 폭으로 모자란 만큼만 넓힌다.
                val charWidth = lines[peer].box.width.toFloat() / lines[peer].text.trim().length
                val expectedLeft = line.box.right - (charWidth * (trimmed.length + 1)).toInt()
                line.copy(text = "¥" + trimmed, box = widenLeft(line.box, expectedLeft, lines.map { it.box }))
            } else {
                line
            }
        }
    }

    /**
     * OCR이 ¥를 놓치면 박스도 숫자 부분만 감싼다. 남은 ¥나 숫자 조각이 원화 앞에 붙어
     * 다른 금액으로 읽히지 않게, [others]를 덮지 않는 만큼 왼쪽으로 넓힌다.
     */
    fun includeMissedSymbol(box: Box, others: List<Box>): Box =
        widenLeft(box, box.left - (box.height * MISSED_SYMBOL_RATIO).toInt(), others)

    private fun widenLeft(box: Box, desiredLeft: Int, others: List<Box>): Box {
        val limit = others
            .filter { other ->
                // 위아래 줄이 살짝 물린 정도는 같은 행으로 보지 않는다.
                val sharedHeight = minOf(other.bottom, box.bottom) - maxOf(other.top, box.top)
                other != box && other.left < box.left &&
                    sharedHeight > minOf(other.height, box.height) * SAME_ROW_OVERLAP
            }
            .maxOfOrNull { it.right + NEIGHBOR_CLEARANCE_PX } ?: 0
        return box.copy(left = minOf(maxOf(desiredLeft, limit, 0), box.left))
    }

    fun isBareNumber(text: String): Boolean = BARE_NUMBER.matches(text.trim())

    /**
     * ¥를 4로 읽어 `4299`처럼 된 맨숫자에서 앞의 4를 떼고 ¥를 붙인 가격을 돌려준다.
     * 떼고 남은 부분이 2자리 이상 올바른 숫자여야 하며(예: `4,299` → `,299`는 불가),
     * 아니면 null이다.
     */
    fun recoverYenMisread(text: String): String? {
        val trimmed = text.trim()
        if (!trimmed.startsWith("4")) return null
        val rest = trimmed.substring(1)
        if (!isBareNumber(rest)) return null
        if (rest.count { it.isDigit() } < 2) return null
        // 떼고 남은 정수가 0으로 시작하는 두 자리 이상이면(예: ¥400에서 4를 떼면 00)
        // 금액이 줄어드니 바꾸지 않는다. 0.99처럼 정수부가 한 자리 0이면 물론 가능하다.
        val integerDigits = rest.substringBefore('.').removeSuffix("起").filter { it.isDigit() }
        if (integerDigits.length >= 2 && integerDigits.startsWith("0")) return null
        return "¥" + rest
    }

    private val REOCR_YEN_PRICE = Regex("""^[¥￥YyVv*](\d[\d,]*(?:\.\d+)?)(起?)$""")

    private val CONFIRM_NUMBER = Regex("""^[¥￥YyVv*]?(\d[\d,]*(?:\.\d+)?)(起?)$""")

    enum class YenConfirmation { STRIP, FULL, OTHER }

    fun isConfirmNumberLine(text: String): Boolean = CONFIRM_NUMBER.matches(text.trim())

    /**
     * ¥를 지우고 다시 읽은 수가 뗀 나머지와 같은지, 원래 전체와 같은지 비교한다.
     * 起 접미사까지 같아야 하며, 읽지 못했거나 다른 수면 OTHER이다.
     */
    fun confirmYenStrip(reReadText: String, bareText: String, restText: String): YenConfirmation {
        val match = CONFIRM_NUMBER.matchEntire(reReadText.trim()) ?: return YenConfirmation.OTHER
        val bare = bareText.trim()
        val bareSuffix = if (bare.endsWith("起")) "起" else ""
        if (match.groupValues[2] != bareSuffix) return YenConfirmation.OTHER
        fun numberOf(text: String): BigDecimal? = try {
            BigDecimal(text.trim().removeSuffix("起").replace(",", ""))
        } catch (e: NumberFormatException) {
            null
        }
        val read = numberOf(match.groupValues[1]) ?: return YenConfirmation.OTHER
        val rest = numberOf(restText) ?: return YenConfirmation.OTHER
        val full = numberOf(bare) ?: return YenConfirmation.OTHER
        return when {
            read.compareTo(rest) == 0 -> YenConfirmation.STRIP
            read.compareTo(full) == 0 -> YenConfirmation.FULL
            else -> YenConfirmation.OTHER
        }
    }

    /**
     * 재인식 결과가 ¥+나머지이고 원래 읽은 값이 4+같은 나머지일 때 바로잡은 가격을 돌려준다.
     * 이 글자 대조만으로 떼지 않으며, 호출자 쪽에서 화소 판정까지 확인해야 한다.
     */
    fun recoverYenFromReOcr(reOcrText: String, candidateText: String): String? {
        val match = REOCR_YEN_PRICE.matchEntire(reOcrText.trim()) ?: return null
        val rest = match.groupValues[1] + match.groupValues[2]
        val stripped = recoverYenMisread(candidateText) ?: return null
        val sameRest = stripped.removePrefix("¥").replace(",", "") ==
            rest.replace(",", "")
        return if (sameRest) stripped else null
    }

    private fun productModelToken(text: String): String? {
        val match = PRODUCT_MODEL_LINE.matchEntire(text.trim()) ?: return null
        if (match.groupValues[2].count { it.isDigit() } < 2) return null
        return match.groupValues[1] + match.groupValues[2]
    }

    private fun containsLongerToken(text: String, token: String): Boolean {
        if (text.trim().length <= token.length) return false
        val pattern = Regex(Regex.escape(token), RegexOption.IGNORE_CASE)
        return pattern.findAll(text).any { match ->
            val nextIndex = match.range.last + 1
            val next = text.getOrNull(nextIndex)
            val continues = next != null && (
                next.isDigit() ||
                    next == ',' ||
                    (next == '.' && text.getOrNull(nextIndex + 1)?.isDigit() == true)
                )
            !continues
        }
    }

    private fun sameRow(priced: Box, candidate: Box): Boolean {
        if (priced.height <= 0 || candidate.height <= 0) return false
        if (kotlin.math.abs(priced.top - candidate.top).toDouble() > candidate.height * 0.25) return false
        if (kotlin.math.abs(priced.height - candidate.height).toDouble() > candidate.height * 0.15) return false
        return candidate.right <= priced.left || priced.right <= candidate.left
    }
}
