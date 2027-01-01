package com.dualtranslator.app.translate

import com.dualtranslator.app.core.Glossary
import com.dualtranslator.app.core.OptionLabels
import com.dualtranslator.app.core.ProtectedTokens
import com.dualtranslator.app.core.Segment
import java.math.BigDecimal

class GlossaryTranslator(
    private val engine: TranslatorEngine,
    private val glossary: Glossary
) : TranslatorEngine {

    private data class RawPart(val text: String, val kept: Boolean)

    private data class OptionSplit(
        val pieces: List<String>,
        val delimiters: List<Char>,
        val hasColonAfterHan: Boolean,
    )

    override suspend fun translateBatch(texts: List<String>): List<String> {
        if (texts.isEmpty()) return emptyList()

        val activeDomains = glossary.activeDomains(texts.joinToString("\n"))
        val hanCount = { s: String -> s.count { it in '\u4e00'..'\u9fff' } }

        // 옵션 줄은 통째로 번역하지 않고 조각별로 번역한다.
        val optionIndices = texts.indices.filter { index -> isOptionLine(texts[index]) }.toSet()

        // 한자 16자 초과라도 문장부호가 없고 사전 용어가 절반 이상을 덮는 상품명은 통째로 번역하지 않는다.
        val longIndices = texts.indices.filter { index ->
            val text = texts[index]
            val han = hanCount(text)
            han > 16 && index !in optionIndices && !isProductNameLike(text, han, activeDomains)
        }

        val wholeResults = mutableMapOf<Int, String>()
        if (longIndices.isNotEmpty()) {
            val translated = engine.translateBatch(
                longIndices.map { glossary.prepareForEngine(texts[it]) }
            )
            longIndices.forEachIndexed { order, index ->
                val corrected = glossary.postCorrect(texts[index], translated[order], activeDomains)
                // 보호 토큰이나 금액이 빠지거나 바뀌었으면 통째 번역을 버리고 조각 번역으로 되돌린다.
                if (isPreservedInLongResult(texts[index], corrected)) {
                    wholeResults[index] = ProtectedTokens.restore(texts[index], corrected)
                }
            }
        }

        val optionResults = mutableMapOf<Int, String>()
        if (optionIndices.isNotEmpty()) {
            val allPieces = mutableListOf<String>()
            val splitsByIndex = mutableMapOf<Int, OptionSplit>()
            // 엔진에 보내지 않는 조각(이름표·시간 값·한자 없는 값)의 고정 결과다.
            val fixedByIndex = mutableMapOf<Int, List<String?>>()
            for (index in optionIndices.sorted()) {
                val split = splitOptionLine(texts[index])
                splitsByIndex[index] = split
                fixedByIndex[index] = split.pieces.mapIndexed { pieceIndex, piece ->
                    val trimmed = piece.trim()
                    val delimiter = split.delimiters.getOrNull(pieceIndex)
                    val label = if (delimiter == ':' || delimiter == '：') OptionLabels.labels[trimmed] else null
                    val fixed = label ?: durationValue(trimmed) ?: trimmed.takeIf { p -> p.none { it in '\u4e00'..'\u9fff' } }
                    if (fixed == null) {
                        allPieces += trimmed
                        null
                    } else {
                        fixed
                    }
                }
            }
            val translatedPieces = if (allPieces.isNotEmpty()) {
                translateSegmented(allPieces, allPieces.indices.toList(), activeDomains)
            } else {
                emptyMap()
            }
            var sentCursor = 0
            for ((index, split) in splitsByIndex) {
                val joined = fixedByIndex.getValue(index).map { fixed ->
                    if (fixed != null) fixed else translatedPieces.getValue(sentCursor++)
                }
                optionResults[index] = joinOptionPieces(joined, split.delimiters)
            }
        }

        val segmentedIndices = texts.indices.filter { it !in wholeResults && it !in optionResults }
        val segmentedResults = translateSegmented(texts, segmentedIndices, activeDomains)

        return texts.indices.map { index ->
            (wholeResults[index] ?: optionResults[index] ?: segmentedResults.getValue(index))
                .replace(WHITESPACE, " ")
                .trim()
        }
    }

    private suspend fun translateSegmented(
        texts: List<String>,
        indices: List<Int>,
        activeDomains: Set<String>,
    ): Map<Int, String> {
        if (indices.isEmpty()) return emptyMap()
        val hanCount = { s: String -> s.count { it in '\u4e00'..'\u9fff' } }
        val segmentsByIndex = indices.associateWith { glossary.segment(texts[it], activeDomains) }

        val rawToTranslate = linkedSetOf<String>()
        for (segments in segmentsByIndex.values) {
            for (seg in segments) {
                if (seg is Segment.Raw) {
                    for (part in splitKeptParts(seg.text)) {
                        // 짧은 문구의 가격과 보호 토큰은 번역기로 보내지 않고 그대로 남긴다.
                        if (!part.kept && hanCount(part.text) > 0) {
                            rawToTranslate.add(glossary.prepareForEngine(part.text))
                        }
                    }
                }
            }
        }
        val rawTranslations = if (rawToTranslate.isNotEmpty()) {
            engine.translateBatch(rawToTranslate.toList())
        } else emptyList()
        val rawMap = rawToTranslate.toList().zip(rawTranslations).toMap()

        return indices.associateWith { index ->
            segmentsByIndex.getValue(index).flatMap { seg ->
                when (seg) {
                    is Segment.Term -> listOf(seg.ko)
                    is Segment.Raw -> splitKeptParts(seg.text).map { part ->
                        if (part.kept) {
                            part.text
                        } else {
                            rawMap[glossary.prepareForEngine(part.text)] ?: part.text
                        }
                    }
                }
            }.joinToString(" ")
        }
    }

    private fun isOptionLine(text: String): Boolean {
        if (text.any { it in "。！？!?" }) return false
        val split = splitOptionLine(text)
        if (!split.hasColonAfterHan) return false
        if (split.delimiters.none { it in OPTION_SEPARATORS }) return false
        if (!split.pieces.all { piece -> piece.count { it in '\u4e00'..'\u9fff' } <= 10 }) return false

        // 안내·후기 이름표로 시작하면 옵션 줄이 아니다.
        val firstColon = split.delimiters.indexOfFirst { it == ':' || it == '：' }
        val firstLabel = if (firstColon >= 0) split.pieces[firstColon].trim() else split.pieces.firstOrNull()?.trim()
        if (firstLabel in EXCLUDED_FIRST_LABELS) return false

        // 쉼표는 뒤 조각이 새 이름표일 때만 나누는 자리다. 쉼표 조각이 모두 한자 4자 이하이면 예외로 본다.
        val commaIndices = split.delimiters.indices.filter { split.delimiters[it] == ',' || split.delimiters[it] == '，' }
        if (commaIndices.isNotEmpty()) {
            val labelCommas = commaIndices.all { commaIndex ->
                val nextPiece = split.pieces.getOrNull(commaIndex + 1)
                val nextDelimiter = split.delimiters.getOrNull(commaIndex + 1)
                nextPiece != null && (nextDelimiter == ':' || nextDelimiter == '：') &&
                    nextPiece.trim().count { it in '\u4e00'..'\u9fff' } in 1..6
            }
            if (!labelCommas) {
                var chunkHan = 0
                var allShort = true
                split.pieces.forEachIndexed { index, piece ->
                    chunkHan += piece.count { it in '\u4e00'..'\u9fff' }
                    val delimiter = split.delimiters.getOrNull(index)
                    if (delimiter == ',' || delimiter == '，') {
                        if (chunkHan > 4) allShort = false
                        chunkHan = 0
                    }
                }
                if (chunkHan > 4) allShort = false
                if (!allShort) return false
            }
        }
        return true
    }

    private fun splitOptionLine(text: String): OptionSplit {
        val ranges = protectedRanges(text)
        var rangeIndex = 0
        fun isProtected(index: Int): Boolean {
            while (rangeIndex < ranges.size && index > ranges[rangeIndex].last) rangeIndex++
            return rangeIndex < ranges.size && index in ranges[rangeIndex]
        }

        val pieces = mutableListOf<String>()
        val delimiters = mutableListOf<Char>()
        var hasColonAfterHan = false
        var start = 0
        for (i in text.indices) {
            if (isProtected(i)) continue
            val c = text[i]
            if (c !in OPTION_DELIMITERS) continue
            // 숫자 사이의 쉼표·콜론·슬래시는 값의 일부이므로 나누지 않는다.
            if (c == ',' || c == ':' || c == '/' || c == '，' || c == '：') {
                val prevDigit = i > 0 && text[i - 1].isDigit()
                val nextDigit = i + 1 < text.length && text[i + 1].isDigit()
                if (prevDigit && nextDigit) continue
            }
            if (c == ':' || c == '：') {
                var p = i - 1
                while (p >= 0 && text[p].isWhitespace()) p--
                if (p >= 0 && text[p] in '\u4e00'..'\u9fff') hasColonAfterHan = true
            }
            pieces += text.substring(start, i)
            delimiters += c
            start = i + 1
        }
        pieces += text.substring(start)
        return OptionSplit(pieces, delimiters, hasColonAfterHan)
    }

    private fun durationValue(piece: String): String? {
        val match = DURATION_PIECE.matchEntire(piece) ?: return null
        val number = match.groupValues[1]
        return when (match.groupValues[2]) {
            "小时内" -> "${number}시간 이내"
            "天内" -> "${number}일 이내"
            "小时" -> "${number}시간"
            "个月" -> "${number}개월"
            else -> "${number}일"
        }
    }

    private fun joinOptionPieces(pieces: List<String>, delimiters: List<Char>): String {
        val result = StringBuilder()
        pieces.forEachIndexed { index, piece ->
            result.append(piece)
            if (index < delimiters.size) {
                result.append(
                    when (delimiters[index]) {
                        ':', '：' -> ": "
                        '/' -> " / "
                        '；', ';' -> "; "
                        else -> ", "
                    }
                )
            }
        }
        return result.toString()
    }

    private fun isPreservedInLongResult(original: String, translated: String): Boolean =
        ProtectedTokens.isPreserved(original, translated) && amountsPreserved(original, translated)

    private fun amountsPreserved(original: String, translated: String): Boolean {
        val originalAmounts = YEN_AMOUNT.findAll(original)
            .map { normalizedAmount(it.groupValues[1]) }
            .toList()
            .sorted()
        if (originalAmounts.isEmpty()) return true
        return originalAmounts == extractResultAmounts(translated).sorted()
    }

    private fun extractResultAmounts(translated: String): List<String> {
        val matches = mutableListOf<Pair<IntRange, String>>()
        for (pattern in listOf(YEN_AMOUNT, YUAN_AMOUNT, WON_AMOUNT)) {
            for (match in pattern.findAll(translated)) {
                matches += match.range to normalizedAmount(match.groupValues[1])
            }
        }
        val kept = mutableListOf<Pair<IntRange, String>>()
        for ((range, amount) in matches.sortedBy { it.first.first }) {
            if (kept.any { range.first <= it.first.last && it.first.first <= range.last }) continue
            kept += range to amount
        }
        return kept.map { it.second }
    }

    private fun normalizedAmount(number: String): String {
        val plain = number.replace(",", "")
        return try {
            BigDecimal(plain).stripTrailingZeros().toPlainString()
        } catch (e: Exception) {
            plain
        }
    }

    private fun isProductNameLike(text: String, hanCount: Int, activeDomains: Set<String>): Boolean {
        if (hanCount <= 0) return false
        if (text.any { it in SENTENCE_PUNCTUATION }) return false
        return coveredHanCount(text, activeDomains) * 2 >= hanCount
    }

    private fun coveredHanCount(text: String, activeDomains: Set<String>): Int {
        val sorted = glossary.terms
            .filter { it.domain == null || it.domain in activeDomains }
            .sortedByDescending { it.zh.length }
        var covered = 0
        var i = 0
        while (i < text.length) {
            val match = sorted.firstOrNull { t -> t.zh.isNotEmpty() && text.startsWith(t.zh, i) }
            if (match != null) {
                covered += match.zh.count { it in '\u4e00'..'\u9fff' }
                i += match.zh.length
            } else {
                i++
            }
        }
        return covered
    }

    private fun protectedRanges(text: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        ranges += PRICE_TOKEN.findAll(text).map { it.range }
        ranges += ProtectedTokens.find(text).map { it.range }
        val merged = mutableListOf<IntRange>()
        for (range in ranges.sortedBy { it.first }) {
            val last = merged.lastOrNull()
            if (last != null && range.first <= last.last) {
                if (range.last > last.last) merged[merged.lastIndex] = last.first..range.last
            } else {
                merged += range
            }
        }
        return merged
    }

    private fun splitKeptParts(text: String): List<RawPart> {
        val merged = protectedRanges(text)

        val parts = mutableListOf<RawPart>()
        var cursor = 0
        for (range in merged) {
            if (range.first > cursor) {
                parts += RawPart(text.substring(cursor, range.first), kept = false)
            }
            parts += RawPart(text.substring(range), kept = true)
            cursor = range.last + 1
        }
        if (cursor < text.length) {
            parts += RawPart(text.substring(cursor), kept = false)
        }
        return parts
    }

    private companion object {
        val WHITESPACE = Regex("\\s+")
        val PRICE_TOKEN = Regex("""[¥￥]\s*(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?(?:万)?""")
        val YEN_AMOUNT = Regex("""[¥￥]\s*((?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?)""")
        val YUAN_AMOUNT = Regex("""((?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?)\s*元""")
        val WON_AMOUNT = Regex("""((?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?)\s*위안""")
        const val SENTENCE_PUNCTUATION = "，。！？,!?;；"
        val OPTION_DELIMITERS = setOf(':', '：', '/', '、', '；', ';', ',', '，')
        val OPTION_SEPARATORS = setOf('/', '、', '；', ';', ',', '，')
        val EXCLUDED_FIRST_LABELS = setOf("注意", "提示", "温馨提示", "说明", "备注", "追评", "评价", "客服", "回复", "公告", "通知")
        val DURATION_PIECE = Regex("""^((?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?)(小时内|天内|小时|个月|天)$""")
    }
}
