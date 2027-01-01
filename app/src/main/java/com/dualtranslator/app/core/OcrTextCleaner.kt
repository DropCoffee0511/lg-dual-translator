package com.dualtranslator.app.core

object OcrTextCleaner {
    private val TRADITIONAL_TO_SIMPLIFIED = mapOf(
        '減' to '减',
        '內' to '内',
        '戶' to '户',
        '沒' to '没',
        '費' to '费',
        '険' to '险',
        '險' to '险',
        '間' to '间',
        '裝' to '装',
        '銷' to '销',
        '滿' to '满',
        '満' to '满',
        '評' to '评',
        '價' to '价',
        '価' to '价',
        '貨' to '货',
        '購' to '购',
        '僅' to '仅',
        '則' to '则',
        '條' to '条',
        '時' to '时',
        '發' to '发',
        '萬' to '万',
        '郵' to '邮',
        '運' to '运',
        '達' to '达',
        '換' to '换',
        '優' to '优',
        '補' to '补',
        '貼' to '贴',
        '專' to '专',
        '熱' to '热',
        '搶' to '抢',
        '實' to '实',
        '際' to '际',
        '單' to '单',
    )

    private val CORRECTIONS = listOf(
        "包郎" to "包邮",
        "定全" to "定金",
        "满减减" to "满减",
        "轻使" to "轻便",
        "请单" to "清单",
    )

    private val WHITESPACE = Regex("\\s+")

    // 타오바오가 붙이는 원화 참고가(约₩170783)의 ₩는 ¥나 4로 읽혀 엉뚱한 금액이 된다. 앱이 따로 환산하므로 버린다.
    private val WON_ESTIMATE_BEFORE_SALES =
        Regex("""^约.{0,3}?\d[\d,]+\s+(?=\d[\d,.]*万?\+?\s*人(?:付款|收货))""")
    private val WON_ESTIMATE_ONLY = Regex("""^约\s*(?:[₩¥￥WwY要]|4\s)\s*\d[\d,]{2,}$""")

    // 참고가와 구매자 수가 붙어 읽히면(约4419650+人付款) 어디서 나눌지 알 수 없어 줄째 버린다.
    private val WON_ESTIMATE_GLUED = Regex("""^约[^\s\u4e00-\u9fff]*要?R?[^\s\u4e00-\u9fff]{4,}\+\s*人(?:付款|收货)$""")

    // 위치 핀은 o로, 카메라·마이크 아이콘은 回0로, 타오바오 로고는 淘로 읽힌다.
    private val ICON_BEFORE_HAN = Regex("""^[oO]\s*(?=[\u4e00-\u9fff])""")
    private val ICON_ONLY = Regex("""^(?:[回口]\s*[0oOQlI1]?|淘)$""")

    private val UNUSABLE = listOf(WON_ESTIMATE_ONLY, WON_ESTIMATE_GLUED, ICON_ONLY)

    fun simplifyChar(ch: Char): Char = TRADITIONAL_TO_SIMPLIFIED[ch] ?: ch

    fun simplify(text: String): String = buildString(text.length) {
        for (ch in text) append(simplifyChar(ch))
    }

    /** 표시할 내용이 없는 줄은 빈 문자열로 돌려준다. */
    fun clean(text: String): String {
        var corrected = simplify(text)
        for ((wrong, right) in CORRECTIONS) {
            corrected = corrected.replace(wrong, right)
        }
        // 태그 테두리가 글자로 읽히는 경우가 있어 해당 문자는 공백으로 바꾼다.
        val spaced = corrected
            .replace('|', ' ')
            .replace('[', ' ')
            .replace(']', ' ')
        val line = WHITESPACE.replace(spaced, " ").trim()
        if (UNUSABLE.any { it.matches(line) }) return ""
        return ICON_BEFORE_HAN.replace(WON_ESTIMATE_BEFORE_SALES.replace(line, ""), "")
    }
}
