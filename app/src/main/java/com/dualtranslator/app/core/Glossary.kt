package com.dualtranslator.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

data class GlossaryTerm(
    val zh: String,
    val ko: String,
    val wrong: List<String>,
    val rewrite: String? = null,
    val domain: String? = null,
)

sealed interface Segment {
    data class Term(val ko: String) : Segment
    data class Raw(val text: String) : Segment
}

class Glossary(
    val terms: List<GlossaryTerm>,
    val domainHints: Map<String, List<String>> = emptyMap(),
) {
    fun segment(text: String, activeDomains: Set<String>? = null): List<Segment> {
        val sorted = usableTerms(activeDomains).sortedByDescending { it.zh.length }
        val result = mutableListOf<Segment>()
        var i = 0
        val rawBuf = StringBuilder()
        while (i < text.length) {
            val match = sorted.firstOrNull { t -> t.zh.isNotEmpty() && text.startsWith(t.zh, i) }
            if (match != null) {
                if (rawBuf.isNotEmpty()) { result.add(Segment.Raw(rawBuf.toString())); rawBuf.clear() }
                result.add(Segment.Term(match.ko))
                i += match.zh.length
            } else {
                rawBuf.append(text[i])
                i++
            }
        }
        if (rawBuf.isNotEmpty()) result.add(Segment.Raw(rawBuf.toString()))
        return result
    }

    fun prepareForEngine(text: String): String {
        var out = text
        // 긴 용어부터 바꿔야 짧은 용어가 긴 용어의 일부를 먼저 바꾸지 않는다.
        for (term in terms.filter { it.rewrite != null }.sortedByDescending { it.zh.length }) {
            out = out.replace(term.zh, term.rewrite!!)
        }
        val expanded = expandWanNumbers(out)
        return PRICE_PATTERN.replace(expanded) { match -> match.groupValues[1] + "元" }
    }

    // `1.2万`처럼 만 단위 숫자를 번역기가 크기를 틀리지 않게 쉼표 있는 정수로 푼다. 가격의 만은 기존 가격 치환에 맡긴다.
    // 정규식 역추적이 생기지 않게 숫자 덩어리를 앞에서 한 번만 훑는다.
    private fun expandWanNumbers(text: String): String {
        if (!text.contains('万')) return text
        val result = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            if (!text[i].isDigit()) {
                result.append(text[i])
                i++
                continue
            }
            var end = i
            while (end < text.length && (text[end].isDigit() || text[end] == ',' || text[end] == '.')) end++
            var wanIndex = end
            var spaces = 0
            while (wanIndex < text.length && (text[wanIndex] == ' ' || text[wanIndex] == '\t') && spaces < 2) {
                wanIndex++
                spaces++
            }
            if (wanIndex < text.length && text[wanIndex] == '万') {
                val token = text.substring(i, end)
                if (isValidNumberToken(token) && !shouldKeepWan(text, i, wanIndex)) {
                    result.append(expandedWanValue(token) ?: text.substring(i, wanIndex + 1))
                } else {
                    result.append(text.substring(i, wanIndex + 1))
                }
                i = wanIndex + 1
            } else {
                result.append(text.substring(i, end))
                i = end
            }
        }
        return result.toString()
    }

    private fun isValidNumberToken(token: String): Boolean {
        if (token.isEmpty() || token.count { it == '.' } > 1) return false
        val parts = token.split('.')
        val intPart = parts[0]
        if (intPart.isEmpty()) return false
        if (parts.size == 2 && (parts[1].isEmpty() || !parts[1].all { it.isDigit() })) return false
        return if (intPart.contains(',')) {
            val groups = intPart.split(',')
            groups.first().length in 1..3 && groups.first().all { it.isDigit() } &&
                groups.drop(1).all { it.length == 3 && it.all { c -> c.isDigit() } }
        } else {
            intPart.all { it.isDigit() }
        }
    }

    private fun shouldKeepWan(text: String, start: Int, wanIndex: Int): Boolean {

        // 가격이므로 기존 가격 치환 결과(`1.2万元`)를 그대로 둔다.
        var pricePrev = start - 1
        while (pricePrev >= 0 && text[pricePrev].isWhitespace()) pricePrev--
        if (pricePrev >= 0 && (text[pricePrev] == '¥' || text[pricePrev] == '￥')) return true

        // 숫자·소수점·쉼표·영문자에 이어지는 수는 다른 토큰의 일부일 수 있다.
        val prev = text.getOrNull(start - 1)
        if (prev != null && (prev.isDigit() || prev == '.' || prev == ',' || prev.isAsciiLetter())) return true

        // 범위(`1-2万`, `1至2万`)와 `第1.5万`는 크기가 아니라 다른 뜻이다.
        var q = start - 1
        while (q >= 0 && text[q].isHorizontalSpace()) q--
        if (q >= 0) {
            val pc = text[q]
            if (pc == '第') return true
            if (pc in RANGE_MARKERS || pc == '/') {
                var r = q - 1
                while (r >= 0 && text[r].isHorizontalSpace()) r--
                if (r >= 0 && text[r].isDigit()) return true
            }
        }

        if (text.getOrNull(wanIndex + 1) == '亿') return true
        // `万向`처럼 만이 다른 낱말의 첫 글자이면 수량이 아니다.
        if (WAN_WORDS.any { text.startsWith(it, wanIndex) }) return true
        return false
    }

    private fun expandedWanValue(token: String): String? {
        val number = token.replace(",", "")
        val scaled = BigDecimal(number).multiply(BigDecimal(10_000)).stripTrailingZeros()
        // 정수가 아니면(예: `1.23456万`) 원래 표기를 그대로 둔다.
        if (scaled.scale() > 0) return null
        return commaGrouped(scaled.toPlainString())
    }

    private fun commaGrouped(integer: String): String {
        val result = StringBuilder()
        var count = 0
        for (i in integer.lastIndex downTo 0) {
            result.append(integer[i])
            count++
            if (count == 3 && i > 0) {
                result.append(',')
                count = 0
            }
        }
        return result.reverse().toString()
    }

    private fun Char.isAsciiLetter(): Boolean = this in 'A'..'Z' || this in 'a'..'z'

    private fun Char.isHorizontalSpace(): Boolean = this == ' ' || this == '\t' || this == '\u00A0'

    fun activeDomains(batchText: String): Set<String> {
        val result = mutableSetOf<String>()
        for (domain in terms.mapNotNull { it.domain }.toSet()) {
            val presentCount = terms
                .filter { it.domain == domain }
                .map { it.zh }
                .distinct()
                .count { batchText.contains(it) }
            // 같은 분야 용어가 화면에 셋 이상 있거나 분야 힌트 단어가 하나라도 있으면 그 분야로 본다.
            val hintHit = domainHints[domain]?.any { batchText.contains(it) } == true
            if (presentCount >= 3 || hintHit) result += domain
        }
        return result
    }

    fun postCorrect(source: String, translated: String, activeDomains: Set<String>? = null): String {
        var out = translated
        for (t in usableTerms(activeDomains)) {
            if (source.contains(t.zh)) {
                for (w in t.wrong) out = replaceWrongWithParticleFix(out, w, t.ko)
            }
        }
        return out
    }

    // 용어로 바꾼 바로 그 자리 뒤의 조사가 있으면 용어 끝 받침에 맞게 고친다. 끼워 넣은 용어 안은 다시 찾지 않는다.
    private fun replaceWrongWithParticleFix(text: String, wrong: String, ko: String): String {
        if (wrong.isEmpty()) return text
        val result = StringBuilder()
        var searchFrom = 0
        while (true) {
            val pos = text.indexOf(wrong, searchFrom)
            if (pos < 0) {
                result.append(text.substring(searchFrom))
                return result.toString()
            }
            result.append(text.substring(searchFrom, pos)).append(ko)
            val afterWrong = pos + wrong.length
            val fixed = particleFixAt(text, afterWrong, ko)
            if (fixed != null) {
                result.append(fixed.first)
                searchFrom = fixed.second
            } else {
                searchFrom = afterWrong
            }
        }
    }

    private fun particleFixAt(text: String, afterWrong: Int, ko: String): Pair<String, Int>? {
        val last = ko.lastOrNull() ?: return null
        if (last !in '\uAC00'..'\uD7A3') return null

        // 으로도·으로는·으로만 같은 복합 조사와 으로가 긴 것부터 본다.
        val coreLength: Int
        var suffix = ""
        when {
            text.startsWith("으로", afterWrong) -> {
                coreLength = 2
                val third = text.getOrNull(afterWrong + 2)
                if (third == '도' || third == '는' || third == '만') suffix = third.toString()
            }
            text.startsWith("로", afterWrong) &&
                text.getOrNull(afterWrong + 1) in COMPOUND_SUFFIXES -> {
                coreLength = 1
                suffix = text[afterWrong + 1].toString()
            }
            afterWrong < text.length && text[afterWrong] in SINGLE_PARTICLES -> coreLength = 1
            else -> return null
        }
        val particleLength = coreLength + suffix.length
        val afterParticle = afterWrong + particleLength
        // 조사 다음이 한글이면 조사가 아니므로 그대로 둔다.
        if (afterParticle < text.length && text[afterParticle] in '\uAC00'..'\uD7A3') return null

        val jongseong = (last.code - 0xAC00) % 28
        val hasBatchim = jongseong != 0
        val isRieul = jongseong == 8
        val original = text.substring(afterWrong, afterWrong + coreLength)
        val fixedCore = when (original) {
            "은", "는" -> if (hasBatchim) "은" else "는"
            "이", "가" -> if (hasBatchim) "이" else "가"
            "을", "를" -> if (hasBatchim) "을" else "를"
            "과", "와" -> if (hasBatchim) "과" else "와"
            // 받침이 없거나 ㄹ 받침이면 로가 된다.
            else -> if (!hasBatchim || isRieul) "로" else "으로"
        }
        return (fixedCore + suffix) to afterParticle
    }

    private fun usableTerms(activeDomains: Set<String>?): List<GlossaryTerm> =
        if (activeDomains == null) {
            terms
        } else {
            terms.filter { it.domain == null || it.domain in activeDomains }
        }

    companion object {
        // ¥ 기호를 숫자 뒤의 元으로 바꾸면 번역기가 엔화로 오역하지 않는다.
        private val PRICE_PATTERN =
            Regex("""[¥￥]\s*((?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?(?:万)?)""")

        private val RANGE_MARKERS = setOf('-', '~', '～', '—', '–', '至', '到')
        private val SINGLE_PARTICLES = setOf('은', '는', '이', '가', '을', '를', '과', '와', '로')
        private val COMPOUND_SUFFIXES = setOf('도', '는', '만')
        private val WAN_WORDS = listOf(
            "万向", "万能", "万圣", "万国", "万象", "万物", "万事", "万宝", "万达", "万科", "万分", "万一", "万花", "万年",
            "万用", "万斯", "万代", "万里马",
        )

        fun fromJson(json: String): Glossary {
            val obj = JSONObject(json)
            val arr: JSONArray = obj.getJSONArray("terms")
            val list = mutableListOf<GlossaryTerm>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val wrongArr = o.optJSONArray("wrong")
                val wrong = mutableListOf<String>()
                if (wrongArr != null) for (j in 0 until wrongArr.length()) wrong.add(wrongArr.getString(j))
                val rewrite = o.optString("rewrite").takeIf { it.isNotEmpty() }
                val domain = o.optString("domain").takeIf { it.isNotEmpty() }
                list.add(GlossaryTerm(o.getString("zh"), o.getString("ko"), wrong, rewrite, domain))
            }
            val hints = mutableMapOf<String, List<String>>()
            val hintsObj = obj.optJSONObject("domainHints")
            if (hintsObj != null) {
                for (key in hintsObj.keys()) {
                    val arr = hintsObj.getJSONArray(key)
                    hints[key] = List(arr.length()) { arr.getString(it) }
                }
            }
            return Glossary(list, hints)
        }
    }
}
