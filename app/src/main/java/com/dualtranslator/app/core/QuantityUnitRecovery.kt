package com.dualtranslator.app.core

import kotlin.math.roundToInt

/**
 * 수량 문구에서 OCR이 통째로 빠뜨린 W·w·万 단위를 글자 칸 폭·간격으로 의심하고,
 * 1배·2배(필요 시 3배)로 다시 읽은 결과가 같은 자리에서 2번 이상 일치할 때만 되살린다.
 */
object QuantityUnitRecovery {

    // 에뮬레이터 실측에서 빠진 W·万이 합쳐진 마지막 숫자는 1.7~2.6배, 정상 수량은 1.0~1.1배였다.
    private const val WIDE_LAST_DIGIT_RATIO = 1.45
    private const val WIDE_GAP_TO_DIGIT_RATIO = 0.75

    // 숫자 하나짜리(3W+ -> 3+)는 비교할 다른 숫자가 없어 글자 높이와 비교한다.
    private const val SINGLE_DIGIT_WIDTH_TO_HEIGHT_RATIO = 0.95
    private const val SINGLE_DIGIT_GAP_TO_HEIGHT_RATIO = 0.55

    private const val CROP_LEFT_HEIGHT_RATIO = 0.5
    private const val CROP_RIGHT_HEIGHT_RATIO = 1.0
    private const val CROP_VERTICAL_HEIGHT_RATIO = 0.25

    private const val OSP = "[ \\t\\u00A0]{0,2}"
    private const val CORE_NUM = """(?:[1-9]\d{0,2}(?:,\d{3})+|[1-9]\d*|0)(?:\.\d+)?"""

    private val PREFIX_QUANTITY = Regex("""(已售|月销)$OSP($CORE_NUM)$OSP(\++(?:${OSP}件)?|件)""")
    private val SUFFIX_QUANTITY = Regex(
        """($CORE_NUM)$OSP(\++)?$OSP(人$OSP(?:付款|收货|加购|想要)|条${OSP}评价)""",
    )

    private val REQUIRED_KEYWORDS = listOf("已售", "月销", "付款", "收货", "加购", "想要", "评价")
    private val UNIT_CHARS = setOf('W', 'w', '万')
    private val NEGATION_PREFIXES = setOf('不', '未', '无', '非')
    private val UNSAFE_BEFORE_NUMBER = setOf(
        '0', '1', '2', '3', '4', '5', '6', '7', '8', '9',
        '.', ',', '-', '~', '～', '—', '–', '/', ':', '：',
        '¥', '￥', '$', '₩', '€', '#', '@', '%', '+', '=', '*',
        '第', '零', '一', '二', '三', '四', '五', '六', '七', '八', '九', '十', '百', '千', '万', '亿', '两',
    )
    private val SPACED_RANGE_OR_CURRENCY_BEFORE = setOf('-', '~', '～', '—', '–', '+', '¥', '￥', '$', '₩', '€')
    private val JIAN_BLOCKED_AFTER = setOf('套', '装', '起')
    private val COUNTER_UNITS_AFTER = setOf(
        '亿', '千', '百', '十', '万', '零', '一', '二', '三', '四', '五', '六', '七', '八', '九', '两',
        '天', '日', '周', '月', '年', '时', '分', '秒', '小',
        '元', '块', '角', '毛', '圆',
        '套', '装', '箱', '盒', '袋', '瓶', '罐', '单', '份', '双', '对', '条', '张', '本', '支', '只', '个', '台', '辆', '件',
        '斤', '克', '公', '米', '厘', '毫', '升', '尺', '寸', '码', '平',
        '人', '名', '位', '次', '笔', '款', '种', '色', '折', '成', '倍', '起', '至', '到',
    )
    private val BUYER_BLOCKED_AFTER = setOf('率', '额')

    private data class CandidateMatch(
        val phraseRange: IntRange,
        val numberRange: IntRange,
        val slotOffset: Int,
        val nextTokenStart: Int,
    )

    private data class CompactTarget(
        val simplifiedFirst: String,
        val compactFirst: String,
        val compactToOriginalSlot: Map<Int, Int>,
    )

    /**
     * 줄에서 단위가 빠졌을 가능성이 있는 문자 위치(숫자 바로 뒤 오프셋)들을 오름차순으로 돌려준다.
     * 가격 줄(¥·元), 보호 토큰(모델명·치수), 날짜·정상 폭 수량이면 빈 목록이다.
     */
    fun suspiciousUnitSlots(line: OcrLine): List<Int> {
        if (line.text.isEmpty() || line.symbols.isEmpty()) return emptyList()
        // 번체를 간체로 1:1 치환해도 글자 길이는 그대로라 원래 문자 오프셋과 정확히 대응한다.
        val text = OcrTextCleaner.simplify(line.text)
        if (isPriceLine(text)) return emptyList()
        if (REQUIRED_KEYWORDS.none { text.contains(it) }) return emptyList()

        val protectedRanges = findProtectedRanges(text)
        val candidates = collectCandidates(text, protectedRanges)
        if (candidates.isEmpty()) return emptyList()

        val wholeLineSymbols = alignWholeLine(text, line.symbols)
        val suspiciousSlots = sortedSetOf<Int>()
        for (candidate in candidates) {
            val aligned = wholeLineSymbols ?: alignPhraseSubstring(text, candidate.phraseRange, line.symbols) ?: continue
            if (isGeometricallySuspicious(line, text, candidate, aligned)) {
                suspiciousSlots += candidate.slotOffset
            }
        }
        return suspiciousSlots.toList()
    }

    /** 글자 높이 기준으로 왼쪽 0.5배, 오른쪽 1배, 위아래 0.25배 여백을 둔 잘라내기 영역을 계산한다. */
    fun cropBox(lineBox: Box, imageWidth: Int, imageHeight: Int): Box? {
        if (imageWidth <= 0 || imageHeight <= 0 || lineBox.width <= 0 || lineBox.height <= 0) return null
        val h = lineBox.height
        val left = (lineBox.left - (h * CROP_LEFT_HEIGHT_RATIO).roundToInt()).coerceIn(0, imageWidth - 1)
        val top = (lineBox.top - (h * CROP_VERTICAL_HEIGHT_RATIO).roundToInt()).coerceIn(0, imageHeight - 1)
        val right = (lineBox.right + (h * CROP_RIGHT_HEIGHT_RATIO).roundToInt()).coerceIn(left + 1, imageWidth)
        val bottom = (lineBox.bottom + (h * CROP_VERTICAL_HEIGHT_RATIO).roundToInt()).coerceIn(top + 1, imageHeight)
        return Box(left, top, right, bottom)
    }

    /**
     * 1배와 2배 중 정확히 하나만 유효한 단위를 살려 냈을 때(또는 다중 슬롯 위치가 엇갈렸을 때)만 3배 추가 읽기가 필요하다.
     * 둘 다 같은 자리에서 이미 일치했거나 둘 다 단위를 살리지 못했으면 3배를 읽지 않는다.
     */
    fun needsThirdRead(
        firstReadText: String,
        suspiciousSlots: List<Int>,
        reRead1x: String,
        reRead2x: String,
    ): Boolean {
        val target = prepareCompactTarget(firstReadText, suspiciousSlots) ?: return false
        val u1 = extractUnitsAtSlots(target.compactFirst, target.compactToOriginalSlot, reRead1x)
        val u2 = extractUnitsAtSlots(target.compactFirst, target.compactToOriginalSlot, reRead2x)
        val has1 = !u1.isNullOrEmpty()
        val has2 = !u2.isNullOrEmpty()
        if (!has1 && !has2) return false
        if (has1 && has2 && u1!!.keys == u2!!.keys) return false
        return true
    }

    /**
     * 1배·2배(필요 시 3배) 재인식 문자열을 OcrTextCleaner.clean으로 정리해 비교하여,
     * 최소 두 번이 같은 의심 자리에 W·w·万 단위를 갖고 단위를 뺀 나머지가 첫 읽기와 완전히 같을 때만 복원한다.
     */
    fun resolveConfirmedText(
        firstReadText: String,
        suspiciousSlots: List<Int>,
        reRead1x: String,
        reRead2x: String,
        reRead3x: String? = null,
    ): String {
        val target = prepareCompactTarget(firstReadText, suspiciousSlots) ?: return firstReadText
        val u1 = extractUnitsAtSlots(target.compactFirst, target.compactToOriginalSlot, reRead1x)
            ?.takeIf { it.isNotEmpty() }
        val u2 = extractUnitsAtSlots(target.compactFirst, target.compactToOriginalSlot, reRead2x)
            ?.takeIf { it.isNotEmpty() }
        val u3 = reRead3x?.let { extractUnitsAtSlots(target.compactFirst, target.compactToOriginalSlot, it) }
            ?.takeIf { it.isNotEmpty() }

        val confirmedPair = when {
            u1 != null && u2 != null && u1.keys == u2.keys -> u1 to u2
            u1 != null && u3 != null && u1.keys == u3.keys -> u1 to u3
            u2 != null && u3 != null && u2.keys == u3.keys -> u2 to u3
            else -> return firstReadText
        }

        val baseText = target.simplifiedFirst
        val result = StringBuilder(baseText.length + confirmedPair.first.size)
        var lastPos = 0
        for (slot in confirmedPair.first.keys.sorted()) {
            result.append(baseText, lastPos, slot)
            result.append(
                chooseCanonicalUnit(
                    confirmedPair.first.getValue(slot),
                    confirmedPair.second.getValue(slot),
                ),
            )
            lastPos = slot
        }
        result.append(baseText, lastPos, baseText.length)
        return result.toString()
    }

    private fun prepareCompactTarget(firstReadText: String, suspiciousSlots: List<Int>): CompactTarget? {
        if (firstReadText.isEmpty() || suspiciousSlots.isEmpty()) return null
        val simplifiedFirst = OcrTextCleaner.simplify(firstReadText)

        var leadEnd = 0
        while (leadEnd < simplifiedFirst.length && isEdgeNoise(simplifiedFirst[leadEnd])) leadEnd++
        var trailStart = simplifiedFirst.length
        while (trailStart > leadEnd && isEdgeNoise(simplifiedFirst[trailStart - 1])) trailStart--
        if (leadEnd >= trailStart) return null

        val trimmedFirst = simplifiedFirst.substring(leadEnd, trailStart)
        val compactFirstBuilder = StringBuilder(trimmedFirst.length)
        val compactToOriginalSlot = HashMap<Int, Int>()
        val validSlots = suspiciousSlots.filter { it in leadEnd..trailStart }.sorted()
        if (validSlots.isEmpty()) return null

        var slotCursor = 0
        for (offsetInTrimmed in 0..trimmedFirst.length) {
            val originalOffset = leadEnd + offsetInTrimmed
            while (slotCursor < validSlots.size && validSlots[slotCursor] == originalOffset) {
                compactToOriginalSlot[compactFirstBuilder.length] = originalOffset
                slotCursor++
            }
            if (offsetInTrimmed < trimmedFirst.length && !trimmedFirst[offsetInTrimmed].isWhitespace()) {
                compactFirstBuilder.append(trimmedFirst[offsetInTrimmed])
            }
        }
        val compactFirst = compactFirstBuilder.toString()
        if (compactFirst.isEmpty() || compactToOriginalSlot.isEmpty()) return null
        return CompactTarget(simplifiedFirst, compactFirst, compactToOriginalSlot)
    }

    private fun extractUnitsAtSlots(
        compactFirst: String,
        compactToOriginalSlot: Map<Int, Int>,
        reRead: String,
    ): Map<Int, Char>? {
        val compactReRead = cleanReReadCompact(reRead) ?: return null

        val found = LinkedHashMap<Int, Char>()
        var j = 0
        for (i in 0..compactFirst.length) {
            val originalSlot = compactToOriginalSlot[i]
            if (originalSlot != null && j < compactReRead.length && compactReRead[j] in UNIT_CHARS) {
                found[originalSlot] = compactReRead[j]
                j++
            }
            if (i < compactFirst.length) {
                if (j >= compactReRead.length || compactReRead[j] != compactFirst[i]) return null
                j++
            }
        }
        if (j != compactReRead.length) return null
        return found
    }

    private fun cleanReReadCompact(reRead: String): String? {
        val edgeTrimmed = trimEdgeNoise(reRead)
        if (edgeTrimmed.isEmpty() || '|' in edgeTrimmed) return null
        val cleaned = OcrTextCleaner.clean(edgeTrimmed)
        if (cleaned.isEmpty()) return null
        return cleaned.filterNot { it.isWhitespace() }.takeIf { it.isNotEmpty() }
    }

    private fun chooseCanonicalUnit(u1: Char, u2: Char): Char = when {
        u1 == '万' || u2 == '万' -> '万'
        u1 == 'W' || u2 == 'W' -> 'W'
        else -> 'w'
    }

    private fun trimEdgeNoise(text: String): String {
        var start = 0
        while (start < text.length && isEdgeNoise(text[start])) start++
        var end = text.length
        while (end > start && isEdgeNoise(text[end - 1])) end--
        return text.substring(start, end)
    }

    private fun isEdgeNoise(ch: Char): Boolean = ch.isWhitespace() || ch == '|'

    private fun isPriceLine(text: String): Boolean =
        text.any { it == '¥' || it == '￥' || it == '元' } || PriceParser.extract(text).isNotEmpty()

    private fun collectCandidates(text: String, protectedRanges: List<IntRange>): List<CandidateMatch> {
        val matches = mutableListOf<CandidateMatch>()

        for (m in PREFIX_QUANTITY.findAll(text)) {
            if (m.groupValues[1] == "已售" && m.range.first > 0 && text[m.range.first - 1] in NEGATION_PREFIXES) {
                continue
            }
            val tail = m.groupValues[3]
            val blocked = if (tail.endsWith("件")) JIAN_BLOCKED_AFTER else COUNTER_UNITS_AFTER
            if (!hasSafeRightBoundary(text, m.range.last + 1, blocked)) continue
            if (overlapsAny(m.range, protectedRanges)) continue

            val numGroup = m.groups[2] ?: continue
            val tailGroup = m.groups[3] ?: continue
            matches += CandidateMatch(
                phraseRange = m.range,
                numberRange = numGroup.range,
                slotOffset = numGroup.range.last + 1,
                nextTokenStart = tailGroup.range.first,
            )
        }

        for (m in SUFFIX_QUANTITY.findAll(text)) {
            if (!hasSafeLeftNumberBoundary(text, m.range.first)) continue
            val after = text.getOrNull(m.range.last + 1)
            if (after != null && after in BUYER_BLOCKED_AFTER) continue
            if (overlapsAny(m.range, protectedRanges)) continue

            val numGroup = m.groups[1] ?: continue
            val nextGroup = m.groups[2] ?: m.groups[3] ?: continue
            matches += CandidateMatch(
                phraseRange = m.range,
                numberRange = numGroup.range,
                slotOffset = numGroup.range.last + 1,
                nextTokenStart = nextGroup.range.first,
            )
        }

        return matches
    }

    private fun isGeometricallySuspicious(
        line: OcrLine,
        text: String,
        candidate: CandidateMatch,
        symbolByCharOffset: Map<Int, OcrSymbol>,
    ): Boolean {
        val expectedDigitCount = (candidate.numberRange.first..candidate.numberRange.last)
            .count { isAsciiDigit(text[it]) }
        if (expectedDigitCount <= 0) return false

        val digitSymbols = mutableListOf<OcrSymbol>()
        for (offset in candidate.numberRange) {
            if (!isAsciiDigit(text[offset])) continue
            val sym = symbolByCharOffset[offset] ?: return false
            if (sym.text.length != 1 || sym.box.width <= 0) return false
            digitSymbols += sym
        }
        if (digitSymbols.size != expectedDigitCount) return false

        val nextSymbol = symbolByCharOffset[candidate.nextTokenStart] ?: return false
        val lastDigit = digitSymbols.last()
        val lastWidth = lastDigit.box.width.toDouble()
        val gap = (nextSymbol.box.left - lastDigit.box.right).toDouble()

        if (digitSymbols.size >= 2) {
            val otherWidths = digitSymbols.dropLast(1).map { it.box.width.toDouble() }.sorted()
            val refWidth = median(otherWidths)
            if (refWidth <= 0.0) return false
            return lastWidth / refWidth >= WIDE_LAST_DIGIT_RATIO || gap / refWidth >= WIDE_GAP_TO_DIGIT_RATIO
        }

        val refHeight = (if (lastDigit.box.height > 0) lastDigit.box.height else line.box.height).toDouble()
        if (refHeight <= 0.0) return false
        return lastWidth / refHeight >= SINGLE_DIGIT_WIDTH_TO_HEIGHT_RATIO ||
            gap / refHeight >= SINGLE_DIGIT_GAP_TO_HEIGHT_RATIO
    }

    private fun median(sorted: List<Double>): Double {
        if (sorted.isEmpty()) return 0.0
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    private fun alignWholeLine(simplifiedText: String, symbols: List<OcrSymbol>): Map<Int, OcrSymbol>? {
        val map = HashMap<Int, OcrSymbol>(symbols.size * 2)
        var cursor = 0
        for (symbol in symbols) {
            if (symbol.text.isEmpty()) return null
            while (cursor < simplifiedText.length && simplifiedText[cursor].isWhitespace()) cursor++
            if (!startsWithSimplified(simplifiedText, symbol.text, cursor)) return null
            for (k in symbol.text.indices) {
                map[cursor + k] = symbol
            }
            cursor += symbol.text.length
        }
        if (simplifiedText.substring(cursor).isNotBlank()) return null
        return map
    }

    // OcrTextCleaner가 줄 앞뒤 문자를 다듬어 전체 줄 정렬이 어긋난 경우 수량 구절 부분만 맞춘다.
    private fun alignPhraseSubstring(
        simplifiedText: String,
        phraseRange: IntRange,
        symbols: List<OcrSymbol>,
    ): Map<Int, OcrSymbol>? {
        var matchedMap: Map<Int, OcrSymbol>? = null
        for (startSym in symbols.indices) {
            val attempt = HashMap<Int, OcrSymbol>()
            var cursor = phraseRange.first
            var symIdx = startSym
            var ok = true
            while (cursor <= phraseRange.last) {
                if (simplifiedText[cursor].isWhitespace()) {
                    cursor++
                    continue
                }
                if (symIdx >= symbols.size) {
                    ok = false
                    break
                }
                val sym = symbols[symIdx++]
                if (sym.text.isEmpty() ||
                    cursor + sym.text.length - 1 > phraseRange.last ||
                    !startsWithSimplified(simplifiedText, sym.text, cursor)
                ) {
                    ok = false
                    break
                }
                for (k in sym.text.indices) {
                    attempt[cursor + k] = sym
                }
                cursor += sym.text.length
            }
            if (ok) {
                if (matchedMap != null) return null // 같은 구절이 둘 이상이면 어느 칸인지 단정하지 않는다.
                matchedMap = attempt
            }
        }
        return matchedMap
    }

    private fun startsWithSimplified(simplifiedText: String, symbolText: String, cursor: Int): Boolean {
        if (cursor < 0 || cursor + symbolText.length > simplifiedText.length) return false
        for (k in symbolText.indices) {
            if (OcrTextCleaner.simplifyChar(symbolText[k]) != simplifiedText[cursor + k]) return false
        }
        return true
    }

    private fun overlapsAny(target: IntRange, ranges: List<IntRange>): Boolean =
        ranges.any { target.first <= it.last && it.first <= target.last }

    private fun findProtectedRanges(text: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var i = 0
        while (i < text.length) {
            if (!isProtectedIslandChar(text[i])) {
                i++
                continue
            }
            val start = i
            var hasLetter = false
            while (i < text.length && isProtectedIslandChar(text[i])) {
                if (isAsciiLetter(text[i])) hasLetter = true
                i++
            }
            if (hasLetter) {
                for (found in ProtectedTokens.find(text.substring(start, i))) {
                    ranges += (found.range.first + start)..(found.range.last + start)
                }
            }
        }
        return ranges
    }

    private fun isProtectedIslandChar(ch: Char): Boolean =
        isAsciiAlphaNumeric(ch) || ch.isWhitespace() || ch == '.' || ch == '-'

    private fun hasSafeLeftNumberBoundary(text: String, start: Int): Boolean {
        if (start <= 0) return true
        val prev = text[start - 1]
        if (isAsciiLetter(prev) || prev in UNSAFE_BEFORE_NUMBER) return false
        var nonSpace = start - 1
        while (nonSpace >= 0 && isHorizontalSpace(text[nonSpace])) nonSpace--
        if (nonSpace < 0) return true
        val ch = text[nonSpace]
        if (nonSpace < start - 1 && ch in SPACED_RANGE_OR_CURRENCY_BEFORE) return false
        if (ch == '至' || ch == '到') {
            var beforeWord = nonSpace - 1
            while (beforeWord >= 0 && isHorizontalSpace(text[beforeWord])) beforeWord--
            if (beforeWord >= 0 && isAsciiDigit(text[beforeWord])) return false
        }
        return true
    }

    private fun hasSafeRightBoundary(text: String, endExclusive: Int, extraBlocked: Set<Char>): Boolean {
        if (endExclusive >= text.length) return true
        val next = text[endExclusive]
        if (isAsciiAlphaNumeric(next) || next in ".,%‰+-~～—–/") return false
        if (next == '包') return text.startsWith("包邮", endExclusive)
        if (next in extraBlocked) return false
        var nonSpace = endExclusive
        while (nonSpace < text.length && isHorizontalSpace(text[nonSpace])) nonSpace++
        if (nonSpace > endExclusive && nonSpace < text.length && text[nonSpace] in "亿%‰") return false
        return true
    }

    private fun isHorizontalSpace(ch: Char): Boolean = ch == ' ' || ch == '\t' || ch == '\u00A0'

    private fun isAsciiLetter(ch: Char): Boolean = ch in 'A'..'Z' || ch in 'a'..'z'

    private fun isAsciiDigit(ch: Char): Boolean = ch in '0'..'9'

    private fun isAsciiAlphaNumeric(ch: Char): Boolean = isAsciiLetter(ch) || isAsciiDigit(ch)
}
