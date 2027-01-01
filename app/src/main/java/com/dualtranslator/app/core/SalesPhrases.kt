package com.dualtranslator.app.core

import java.math.BigDecimal

/**
 * 숫자가 든 정형 판매 문구를 번역 모델에 맡기지 않고 한국어로 바로 만든다.
 * 확실한 경계가 확인된 문구만 고정 번역하고, 조금이라도 애매하면 Raw로 남겨 기존 번역 경로가 처리한다.
 * 숫자는 값만 옮기고 표기만 한국어식(천 단위 쉼표, 만 단위)으로 바꾼다.
 */
object SalesPhrases {

    sealed interface Part {
        data class Fixed(val ko: String) : Part
        data class Raw(val text: String) : Part
    }

    private data class Rule(
        val requiredToken: String,
        val regex: Regex,
        val format: (MatchResult, String) -> String?,
    )

    private class GlossaryIndex(
        val termsByFirstChar: Map<Char, List<String>>,
        val maxTermLength: Int,
    )

    private class RuleState(initialExhausted: Boolean) {
        var searchFrom: Int = 0
        var match: MatchResult? = null
        var ko: String? = null
        var exhausted: Boolean = initialExhausted
    }

    // OCR이 글자 사이에 끼우는 한두 칸의 가로 공백만 허용하고 줄바꿈은 넘지 않는다.
    private const val OSP = "[ \\t]{0,2}"
    private const val CORE_NUM = """(?:[1-9]\d{0,2}(?:,\d{3})+|[1-9]\d*|0)(?:\.\d+)?"""
    private const val NUM = """($CORE_NUM)(?:$OSP([万wW]))?"""
    private const val PLAIN_NUM = """($CORE_NUM)"""

    private val UNSAFE_BEFORE_NUMBER = setOf(
        '0', '1', '2', '3', '4', '5', '6', '7', '8', '9',
        '.', ',', '-', '~', '～', '—', '–', '/', ':', '：',
        '¥', '￥', '$', '₩', '€', '#', '@', '%', '+', '=', '*',
        '第', '零', '一', '二', '三', '四', '五', '六', '七', '八', '九', '十', '百', '千', '万', '亿', '两',
    )
    private val SPACED_RANGE_OR_CURRENCY_BEFORE = setOf('-', '~', '～', '—', '–', '+', '¥', '￥', '$', '₩', '€')
    private val NEGATION_PREFIXES = setOf('不', '未', '无', '非')

    // 앞에 한자가 붙어 있을 때 확실히 '打折'를 꾸미는 말일 때만 '打'를 함께 소비한다.
    private val DA_DISCOUNT_MODIFIERS = setOf('场', '店', '时', '动', '员', '件', '天', '日', '享', '接', '统', '律', '部')

    // '小苏打'·'一打'·'手打'처럼 '打'가 앞 명사·양사에 속할 때는 '打'를 Raw에 남기고 뒤 할인율만 변환한다.
    private val DA_NOUN_OR_MEASURE_PREFIXES = setOf(
        '苏', '一', '二', '两', '三', '四', '五', '六', '七', '八', '九', '十', '百', '千', '万', '半', '几',
        '手', '铁', '主', '单', '双', '散', '捶', '拍',
    )

    private val ZHE_BLOCKED_AFTER = setOf(
        '叠', '后', '扣', '起', '上', '算', '合', '价', '抵', '现',
        '伞', '钱', '卡', '包', '屏', '页', '扇', '门', '窗', '梯', '桌', '椅', '床', '刀', '尺', '纸', '痕', '皱',
        '至', '到',
    )
    // '3折 伞', '5折 雨伞'처럼 가로 공백 뒤라도 바로 이어지는 낱말이 접이식 상품이면 할인으로 보지 않는다.
    private val ZHE_FOLDABLE_HEAD_CHARS = setOf(
        '叠', '伞', '屏', '页', '梯', '床', '桌', '椅', '扇', '门', '窗', '刀', '尺', '纸', '痕', '皱',
    )
    private val ZHE_FOLDABLE_WORDS = listOf(
        "雨伞", "阳伞", "晴雨伞", "遮阳伞", "太阳伞", "黑胶伞", "自动伞", "防晒伞", "钓鱼伞",
        "钱包", "钱夹", "卡包", "卡夹", "短钱包", "长钱包", "皮夹",
        "屏风", "屏幕", "折叠",
        "宣传页", "宣传册", "彩页", "画册", "折页",
        "梯子", "人字梯", "扶梯", "阁楼梯",
        "床垫", "行军床", "午休床", "陪护床", "沙发床",
        "桌子", "餐桌", "书桌",
        "椅子", "躺椅", "沙滩椅", "钓鱼椅", "露营椅",
        "扇子", "折扇",
        "推拉门", "隔断门", "屏风门",
    )
    private val JIAN_BLOCKED_AFTER = setOf('套', '装', '起')
    private val COUNTER_UNITS_AFTER = setOf(
        '亿', '千', '百', '十', '万', '零', '一', '二', '三', '四', '五', '六', '七', '八', '九', '两',
        '天', '日', '周', '月', '年', '时', '分', '秒', '小',
        '元', '块', '角', '毛', '圆',
        '套', '装', '箱', '盒', '袋', '瓶', '罐', '单', '份', '双', '对', '条', '张', '本', '支', '只', '个', '台', '辆', '件',
        '斤', '克', '公', '米', '厘', '毫', '升', '尺', '寸', '码', '平',
        '人', '名', '位', '次', '笔', '款', '种', '色', '折', '成', '倍', '起', '至', '到',
    )
    private val MAN_JIAN_BLOCKED_AFTER = setOf(
        '亿', '千', '百', '十', '万', '块', '角', '毛', '圆', '分', '积', '豆',
        '折', '成', '倍', '起', '至', '到',
        '天', '日', '周', '月', '年', '时', '秒',
        '件', '套', '装', '箱', '盒', '袋', '瓶', '斤', '克', '米', '升', '单', '人', '条', '个',
    )
    private val SHIPPING_BLOCKED_AFTER = setOf('地', '时', '人', '单', '量')
    private val BUYER_BLOCKED_AFTER = setOf('率', '额')
    private val RATE_BLOCKED_AFTER = setOf('起', '至', '到')
    private val HUNDRED = BigDecimal.valueOf(100)

    @Volatile
    private var cachedGlossary: Pair<Glossary, GlossaryIndex>? = null

    private val RULES = listOf(
        Rule("减", Regex("""满$OSP$NUM(?:$OSP(元))?${OSP}减$OSP$NUM(?:$OSP(元))?""")) { m, text ->
            if (hasNegationBefore(text, m.range.first)) return@Rule null
            if (!hasSafeRightBoundary(text, m.range.last + 1, MAN_JIAN_BLOCKED_AFTER, allowBaoyou = true)) {
                return@Rule null
            }
            val threshold = if (m.groupValues[3].isNotEmpty()) {
                amountWithCounter(m, 1, 2, "위안")
            } else {
                amount(m, 1, 2)
            }
            val reduction = if (m.groupValues[6].isNotEmpty()) {
                amountWithCounter(m, 4, 5, "위안")
            } else {
                amount(m, 4, 5)
            }
            "$threshold 이상 구매 시 $reduction 할인"
        },
        buyerRule("付款", "구매"),
        buyerRule("收货", "수령"),
        buyerRule("加购", "장바구니에 담음"),
        buyerRule("想要", "찜함"),
        Rule("已售", Regex("""已售$OSP$NUM(?:$OSP(\++))?(?:$OSP(件))?""")) { m, text ->
            if (hasNegationBefore(text, m.range.first)) return@Rule null
            val blocked = if (m.groupValues[4].isNotEmpty()) JIAN_BLOCKED_AFTER else COUNTER_UNITS_AFTER
            if (!hasSafeRightBoundary(text, m.range.last + 1, blocked, allowBaoyou = true)) return@Rule null
            "${amountWithCounter(m, 1, 2, "개")}${plus(m.groupValues[3])} 판매"
        },
        Rule("月销", Regex("""月销$OSP$NUM(?:$OSP(\++))?(?:$OSP(件))?""")) { m, text ->
            val blocked = if (m.groupValues[4].isNotEmpty()) JIAN_BLOCKED_AFTER else COUNTER_UNITS_AFTER
            if (!hasSafeRightBoundary(text, m.range.last + 1, blocked, allowBaoyou = true)) return@Rule null
            "월 판매량 ${amountWithCounter(m, 1, 2, "개")}${plus(m.groupValues[3])}"
        },
        Rule("评价", Regex("""$NUM(?:$OSP(\++))?${OSP}条${OSP}评价""")) { m, text ->
            if (!hasSafeLeftNumberBoundary(text, m.range.first)) return@Rule null
            "${amountWithCounter(m, 1, 2, "개")}${plus(m.groupValues[3])} 후기"
        },
        Rule("评价", Regex("""(累计)?${OSP}评价$OSP$NUM(?:$OSP(\++))?(?:${OSP}(条))?""")) { m, text ->
            if (hasNegationBefore(text, m.range.first)) return@Rule null
            val hasTiao = m.groupValues[5].isNotEmpty()
            val hasWanOrPlus = m.groupValues[3].isNotEmpty() || m.groupValues[4].isNotEmpty()
            // `条`가 없으면 `累计`가 있고 만 단위·`+`가 있을 때만 확정한다(`评价4.8` 평점과 구분한다).
            if (!hasTiao && (m.groupValues[1].isEmpty() || !hasWanOrPlus)) return@Rule null
            if (!hasSafeRightBoundary(text, m.range.last + 1, emptySet(), allowBaoyou = true)) return@Rule null
            // `条` 뒤(빈칸 너머)에 한자가 이어지면 확정하지 않는다. 단 `包邮`처럼 다른 확정 문구가 오면 허용한다.
            // 기존 `N条评价`와 겹치는 경우도 여기서 걸려 기존 규칙에 맡긴다.
            val nextNonSpace = nextNonSpaceIndex(text, m.range.last + 1)
            if (nextNonSpace < text.length && isHan(text[nextNonSpace])) {
                if (!hasTiao || !startsWithFixedSalesPhrase(text, nextNonSpace)) return@Rule null
            }
            val prefix = if (m.groupValues[1].isNotEmpty()) "누적 " else ""
            "$prefix${amountWithCounter(m, 2, 3, "개")}${plus(m.groupValues[4])} 후기"
        },
        Rule("好评率", Regex("""好评率$OSP$PLAIN_NUM$OSP%""")) { m, text ->
            if (hasNegationBefore(text, m.range.first)) return@Rule null
            if (!hasSafeRightBoundary(text, m.range.last + 1, RATE_BLOCKED_AFTER)) return@Rule null
            val rate = m.groupValues[1].replace(",", "").toBigDecimalOrNull() ?: return@Rule null
            if (rate < BigDecimal.ZERO || rate > HUNDRED) return@Rule null
            "호평률 ${plain(m.groupValues[1])}%"
        },
        Rule("限购", Regex("""限购$OSP$NUM${OSP}件""")) { m, text ->
            if (hasNegationBefore(text, m.range.first)) return@Rule null
            if (!hasSafeRightBoundary(text, m.range.last + 1, JIAN_BLOCKED_AFTER, allowBaoyou = true)) return@Rule null
            "${amountWithCounter(m, 1, 2, "개")}까지만 구매 가능"
        },
        Rule("仅剩", Regex("""仅剩$OSP$NUM${OSP}件""")) { m, text ->
            if (!hasSafeRightBoundary(text, m.range.last + 1, JIAN_BLOCKED_AFTER, allowBaoyou = true)) return@Rule null
            "${amountWithCounter(m, 1, 2, "개")}만 남음"
        },
        Rule("发货", Regex("""((?:[1-9]\d*|0)(?:\.\d+)?)${OSP}小时${OSP}内${OSP}发货""")) { m, text ->
            if (!hasSafeLeftNumberBoundary(text, m.range.first)) return@Rule null
            val after = text.getOrNull(m.range.last + 1)
            if (after != null && after in SHIPPING_BLOCKED_AFTER) return@Rule null
            "${plain(m.groupValues[1])}시간 이내 발송"
        },
        Rule("折", Regex("""(?:(打)$OSP)?((?:[1-9]\d*|0)(?:\.\d+)?)${OSP}折""")) { m, text ->
            val hasDa = m.groupValues[1].isNotEmpty()
            if (hasDa) {
                val prev = text.getOrNull(m.range.first - 1)
                if (prev != null && isHan(prev) && prev !in DA_DISCOUNT_MODIFIERS) return@Rule null
            } else {
                if (!hasSafeLeftNumberBoundary(text, m.range.first)) return@Rule null
                val beforeNumber = previousNonSpaceIndex(text, m.range.first - 1)
                if (beforeNumber >= 0 && text[beforeNumber] == '打') {
                    val beforeDa = text.getOrNull(beforeNumber - 1)
                    if (beforeDa == null || !isHan(beforeDa) || beforeDa !in DA_NOUN_OR_MEASURE_PREFIXES) {
                        return@Rule null
                    }
                }
            }
            if (!hasSafeRightBoundary(text, m.range.last + 1, ZHE_BLOCKED_AFTER, allowBaoyou = true)) {
                return@Rule null
            }
            if (isFollowedByFoldableProduct(text, m.range.last + 1)) {
                return@Rule null
            }
            val value = m.groupValues[2].toBigDecimalOrNull() ?: return@Rule null
            if (value <= BigDecimal.ZERO || value >= BigDecimal.TEN) return@Rule null
            val percent = (BigDecimal.TEN - value) * BigDecimal.TEN
            "${percent.stripTrailingZeros().toPlainString()}% 할인"
        },
    )

    private fun buyerRule(actionZh: String, actionKo: String): Rule =
        Rule(actionZh, Regex("""$NUM(?:$OSP(\++))?${OSP}人$OSP$actionZh""")) { m, text ->
            if (!hasSafeLeftNumberBoundary(text, m.range.first)) return@Rule null
            val after = text.getOrNull(m.range.last + 1)
            if (after != null && after in BUYER_BLOCKED_AFTER) return@Rule null
            "${amountWithCounter(m, 1, 2, "명")}${plus(m.groupValues[3])} $actionKo"
        }

    fun split(text: String, glossary: Glossary? = null): List<Part> {
        if (text.isEmpty()) return emptyList()
        val protectedRanges = findProtectedRanges(text)
        val protectedMaxSpan = protectedRanges.maxOfOrNull { it.last - it.first + 1 } ?: 0
        val glossaryIndex = glossary?.let { indexOf(it) }
        val glossaryRanges = glossaryIndex?.let { findGlossaryRanges(text, it) }.orEmpty()
        val glossaryMaxSpan = glossaryIndex?.maxTermLength ?: 0

        // 규칙마다 필수 키워드 존재 여부·탐색 커서·다음 유효 매칭을 기억해 선형 시간을 지킨다.
        val states = Array(RULES.size) { index ->
            RuleState(initialExhausted = !text.contains(RULES[index].requiredToken))
        }
        val parts = mutableListOf<Part>()
        var cursor = 0
        var rawStart = 0
        while (cursor < text.length) {
            var best: MatchResult? = null
            var bestKo: String? = null
            for (ruleIndex in RULES.indices) {
                val rule = RULES[ruleIndex]
                val state = states[ruleIndex]
                while (!state.exhausted) {
                    val cached = state.match
                    if (cached != null && cached.range.first >= cursor) break
                    val from = maxOf(state.searchFrom, cursor)
                    if (from > text.length) {
                        state.exhausted = true
                        state.match = null
                        state.ko = null
                        break
                    }
                    val match = rule.regex.find(text, from)
                    if (match == null) {
                        state.exhausted = true
                        state.match = null
                        state.ko = null
                        break
                    }
                    state.searchFrom = match.range.first + 1
                    val ko = rule.format(match, text)
                    if (ko != null &&
                        !crossesRangeBoundary(match.range, protectedRanges, protectedMaxSpan) &&
                        !crossesRangeBoundary(match.range, glossaryRanges, glossaryMaxSpan)
                    ) {
                        state.match = match
                        state.ko = ko
                        break
                    }
                }
                val candidate = if (!state.exhausted) state.match else null
                if (candidate != null && (best == null || candidate.range.first < best.range.first)) {
                    best = candidate
                    bestKo = state.ko
                    if (candidate.range.first == cursor) break
                }
            }
            val match = best ?: break
            val ko = bestKo ?: break
            if (match.range.first > rawStart) {
                parts += Part.Raw(text.substring(rawStart, match.range.first))
            }
            parts += Part.Fixed(ko)
            cursor = match.range.last + 1
            rawStart = cursor
        }
        if (rawStart < text.length) {
            parts += Part.Raw(text.substring(rawStart))
        }
        return if (parts.isEmpty()) listOf(Part.Raw(text)) else parts
    }

    // ProtectedTokens는 모두 영문자를 포함하고 한자를 넘지 않으므로, 영문이 든 구간만 잘라 선형 시간에 찾는다.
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

    private fun indexOf(glossary: Glossary): GlossaryIndex {
        cachedGlossary?.let { (cached, index) ->
            if (cached === glossary) return index
        }
        val grouped = HashMap<Char, MutableList<String>>()
        var maxLen = 0
        for (term in glossary.terms) {
            val zh = term.zh
            if (zh.isEmpty()) continue
            if (zh.length > maxLen) maxLen = zh.length
            grouped.getOrPut(zh[0]) { mutableListOf() }.add(zh)
        }
        for (list in grouped.values) {
            list.sortByDescending { it.length }
        }
        return GlossaryIndex(grouped, maxLen).also { cachedGlossary = glossary to it }
    }

    private fun findGlossaryRanges(text: String, index: GlossaryIndex): List<IntRange> {
        if (index.maxTermLength == 0) return emptyList()
        val ranges = mutableListOf<IntRange>()
        for (i in text.indices) {
            val candidates = index.termsByFirstChar[text[i]] ?: continue
            for (zh in candidates) {
                if (text.startsWith(zh, i)) {
                    ranges += i until (i + zh.length)
                }
            }
        }
        return ranges
    }

    /**
     * 보호 토큰이나 용어집 낱말이 매칭 구간 밖으로 걸쳐 있으면 경계를 가로지르는 것이므로 막는다.
     * `2w`·`10W`·`人付款`처럼 판매 문구 자체의 진부분 구간으로 완전히 들어오는 경우만 허용한다.
     */
    private fun crossesRangeBoundary(matchRange: IntRange, sortedRanges: List<IntRange>, maxSpan: Int): Boolean {
        if (sortedRanges.isEmpty()) return false
        val minStart = (matchRange.first - maxSpan).coerceAtLeast(0)
        var lo = 0
        var hi = sortedRanges.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sortedRanges[mid].first < minStart) lo = mid + 1 else hi = mid
        }
        for (i in lo until sortedRanges.size) {
            val range = sortedRanges[i]
            if (range.first > matchRange.last) break
            if (matchRange.first <= range.last && range.first <= matchRange.last) {
                val properSubset = matchRange.first <= range.first &&
                    range.last <= matchRange.last &&
                    (range.first > matchRange.first || range.last < matchRange.last)
                if (!properSubset) return true
            }
        }
        return false
    }

    private fun hasNegationBefore(text: String, start: Int): Boolean =
        start > 0 && text[start - 1] in NEGATION_PREFIXES

    private fun hasSafeLeftNumberBoundary(text: String, start: Int): Boolean {
        if (start <= 0) return true
        val prev = text[start - 1]
        if (isAsciiLetter(prev) || prev in UNSAFE_BEFORE_NUMBER) return false
        val nonSpace = previousNonSpaceIndex(text, start - 1)
        if (nonSpace < 0) return true
        val ch = text[nonSpace]
        if (nonSpace < start - 1 && ch in SPACED_RANGE_OR_CURRENCY_BEFORE) return false
        if (ch == '至' || ch == '到') {
            val beforeRangeWord = previousNonSpaceIndex(text, nonSpace - 1)
            if (beforeRangeWord >= 0 && isAsciiDigit(text[beforeRangeWord])) return false
        }
        return true
    }

    private fun hasSafeRightBoundary(
        text: String,
        endExclusive: Int,
        extraBlocked: Set<Char>,
        allowBaoyou: Boolean = false,
    ): Boolean {
        if (endExclusive >= text.length) return true
        val next = text[endExclusive]
        if (isAsciiAlphaNumeric(next) || next in ".,%‰+-~～—–/") return false
        if (next == '包') {
            return allowBaoyou && text.startsWith("包邮", endExclusive)
        }
        if (next in extraBlocked) return false
        val nonSpace = nextNonSpaceIndex(text, endExclusive)
        if (nonSpace > endExclusive && nonSpace < text.length && text[nonSpace] in "亿%‰") {
            return false
        }
        return true
    }

    // 이 위치에서 바로 시작하는 확정 판매 문구가 있는지로만 판단한다. `包邮`도 허용한다.
    private fun startsWithFixedSalesPhrase(text: String, from: Int): Boolean {
        if (from >= text.length) return false
        if (text.startsWith("包邮", from)) return true
        return RULES.any { rule -> rule.regex.matchAt(text, from) != null }
    }

    private fun isFollowedByFoldableProduct(text: String, endExclusive: Int): Boolean {
        val wordStart = nextNonSpaceIndex(text, endExclusive)
        if (wordStart >= text.length) return false
        if (text[wordStart] in ZHE_FOLDABLE_HEAD_CHARS) return true
        if (ZHE_FOLDABLE_WORDS.any { text.startsWith(it, wordStart) }) return true
        var i = wordStart
        val limit = minOf(text.length, wordStart + 4)
        while (i < limit && isHan(text[i])) {
            if (text[i] == '伞') return true
            i++
        }
        return false
    }

    private fun previousNonSpaceIndex(text: String, from: Int): Int {
        var i = from
        while (i >= 0 && isHorizontalSpace(text[i])) i--
        return i
    }

    private fun nextNonSpaceIndex(text: String, from: Int): Int {
        var i = from
        while (i < text.length && isHorizontalSpace(text[i])) i++
        return i
    }

    private fun isHorizontalSpace(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\u00A0'

    private fun isHan(ch: Char): Boolean = ch in '\u4e00'..'\u9fff'

    private fun isAsciiLetter(ch: Char): Boolean = ch in 'A'..'Z' || ch in 'a'..'z'

    private fun isAsciiDigit(ch: Char): Boolean = ch in '0'..'9'

    private fun isAsciiAlphaNumeric(ch: Char): Boolean = isAsciiLetter(ch) || isAsciiDigit(ch)

    private fun amount(match: MatchResult, coreGroup: Int, unitGroup: Int): String {
        val core = match.groupValues[coreGroup]
        val unit = match.groupValues[unitGroup].takeIf { it.isNotEmpty() }
        val value = BigDecimal(core.replace(",", ""))
        return if (unit != null) {
            "${commaGrouped(value.stripTrailingZeros().toPlainString())}만"
        } else {
            plain(core)
        }
    }

    // 만 단위일 때는 카운터와 띄어 쓴다(예: 1만 명, 1만 위안). 평범한 수는 붙여 쓴다(예: 2,000명).
    private fun amountWithCounter(match: MatchResult, coreGroup: Int, unitGroup: Int, counter: String): String {
        val formatted = amount(match, coreGroup, unitGroup)
        return if (formatted.endsWith("만")) "$formatted $counter" else "$formatted$counter"
    }

    private fun plain(core: String): String =
        commaGrouped(BigDecimal(core.replace(",", "")).stripTrailingZeros().toPlainString())

    private fun plus(raw: String): String = if (raw.isNotEmpty()) " 이상" else ""

    private fun commaGrouped(plainValue: String): String {
        val negative = plainValue.startsWith("-")
        val unsigned = if (negative) plainValue.substring(1) else plainValue
        val integerPart = unsigned.substringBefore('.')
        val fractionPart = unsigned.substringAfter('.', "")
        val grouped = StringBuilder()
        var count = 0
        for (i in integerPart.length - 1 downTo 0) {
            grouped.append(integerPart[i])
            count++
            if (count == 3 && i > 0) {
                grouped.append(',')
                count = 0
            }
        }
        val result = grouped.reverse().toString()
        val withFraction = if (fractionPart.isNotEmpty()) "$result.$fractionPart" else result
        return if (negative) "-$withFraction" else withFraction
    }
}
