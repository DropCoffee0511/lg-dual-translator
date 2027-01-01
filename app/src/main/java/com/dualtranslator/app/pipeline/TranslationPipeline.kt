package com.dualtranslator.app.pipeline

import android.graphics.Bitmap
import com.dualtranslator.app.core.BlockFilter
import com.dualtranslator.app.core.Glossary
import com.dualtranslator.app.core.ParagraphMerger
import com.dualtranslator.app.core.PriceMatch
import com.dualtranslator.app.core.TranslationResult
import com.dualtranslator.app.core.TranslatedItem
import com.dualtranslator.app.core.OcrLine
import com.dualtranslator.app.core.PriceParser
import com.dualtranslator.app.core.SalesPhrases
import com.dualtranslator.app.ocr.OcrEngine
import com.dualtranslator.app.translate.TranslatorEngine
import kotlinx.coroutines.CancellationException

class TranslationPipeline(
    private val ocr: OcrEngine,
    private val translator: TranslatorEngine,
    private val statusBarHeight: Int = 0,
    private val onOcrTimed: (Long) -> Unit = {},
    private val glossary: Glossary? = null,
) {

    suspend fun run(bitmap: Bitmap): TranslationResult {
        val startedAt = System.nanoTime()
        val lines = ocr.recognize(bitmap)
        onOcrTimed((System.nanoTime() - startedAt) / 1_000_000)
        return process(lines, bitmap.width, bitmap.height)
    }

    suspend fun process(lines: List<OcrLine>, width: Int, height: Int): TranslationResult {
        // 상태바 줄은 번역과 장애물 양쪽에서 모두 제외하고, 병합 뒤 걸러진 블록은 장애물로 남긴다.
        val merged = ParagraphMerger.merge(
            lines.filterNot { BlockFilter.isStatusBarLine(it.box, statusBarHeight) },
        )
        val (blocks, droppedBlocks) = merged.partition { BlockFilter.keep(it.text) }
        val untranslatedBoxes = droppedBlocks
            .filter { it.text.isNotBlank() }
            .map { it.box }
        val keptPrices: List<List<PriceMatch>> = blocks.map { PriceParser.extract(it.text) }

        // 신뢰도가 낮고 용어집 용어도 가격도 없는 블록은 번역하지 않고 원문이 그대로 보이게 둔다.
        val lowConfidenceIndices = blocks.indices.filter { index ->
            val block = blocks[index]
            glossary != null &&
                block.confidence < MIN_CONFIDENCE &&
                keptPrices[index].isEmpty() &&
                !hasGlossaryTerm(block.text)
        }.toSet()
        val untranslated = untranslatedBoxes.toMutableList()
        lowConfidenceIndices.sorted().forEach { untranslated += blocks[it].box }

        val activeBlocks = blocks.filterIndexed { index, _ -> index !in lowConfidenceIndices }
        val activePrices = blocks.indices
            .filter { it !in lowConfidenceIndices }
            .map { keptPrices[it] }
        val translated = activeBlocks.map { it.text }.toMutableList()

        val targetIndices = activeBlocks.indices.filter { index ->
            !isPriceOnly(activeBlocks[index].text, activePrices[index])
        }

        var translationFailed = false
        val invalidIndices = mutableSetOf<Int>()
        if (targetIndices.isNotEmpty()) {
            try {
                val results = translateWithSalesPhrases(targetIndices.map { activeBlocks[it].text })
                targetIndices.forEachIndexed { order, blockIndex ->
                    val translatedText = results.getOrNull(order)
                    if (translatedText == null || !isUsableTranslation(translatedText)) {
                        // 가격이 있으면 원문 글이라도 남겨 원화 금액이 함께 사라지지 않게 한다.
                        if (activePrices[blockIndex].isEmpty()) invalidIndices += blockIndex
                    } else {
                        translated[blockIndex] = translatedText
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // OCR 텍스트는 로그에 남기지 않으므로 예외 메시지 그대로 출력하지 않는다.
                translationFailed = true
            }
        }
        invalidIndices.sorted().forEach { untranslated += activeBlocks[it].box }

        val items = activeBlocks.mapIndexed { index, block ->
            TranslatedItem(
                id = index,
                source = block.text,
                translated = translated[index],
                box = block.box,
                prices = activePrices[index],
                lineCount = block.lineCount,
            )
        }.filterIndexed { index, _ -> index !in invalidIndices }
        return TranslationResult(items, width, height, translationFailed, untranslated)
    }

    // 정형 판매 문구는 규칙으로 만들고, 나머지 부분만 기존 번역 경로에 보내 순서를 지킨다.
    // 고정 조각이 없는 줄은 원문 그대로 보내고, Raw 조각 중 하나라도 번역에 실패하면 줄 전체를 실패로 돌린다.
    private suspend fun translateWithSalesPhrases(texts: List<String>): List<String?> {
        val partsByText = texts.map { SalesPhrases.split(it, glossary) }
        val hasFixedByIndex = BooleanArray(partsByText.size) { index ->
            partsByText[index].any { it is SalesPhrases.Part.Fixed }
        }
        if (hasFixedByIndex.none { it }) {
            return translator.translateBatch(texts)
        }

        val batchInputs = mutableListOf<String>()
        for (index in texts.indices) {
            if (!hasFixedByIndex[index]) {
                batchInputs += texts[index]
            } else {
                for (part in partsByText[index]) {
                    if (part is SalesPhrases.Part.Raw && needsRawTranslation(part.text)) {
                        batchInputs += part.text.trim()
                    }
                }
            }
        }

        val batchOutputs = if (batchInputs.isNotEmpty()) translator.translateBatch(batchInputs) else emptyList()
        var cursor = 0
        return texts.indices.map { index ->
            if (!hasFixedByIndex[index]) {
                batchOutputs.getOrNull(cursor++)
            } else {
                var rawFailed = false
                val joined = partsByText[index].joinToString(" ") { part ->
                    when (part) {
                        is SalesPhrases.Part.Fixed -> part.ko
                        is SalesPhrases.Part.Raw -> when {
                            part.text.isBlank() -> ""
                            !needsRawTranslation(part.text) -> part.text.trim()
                            else -> {
                                val rawTranslated = batchOutputs.getOrNull(cursor++)
                                if (rawTranslated == null || !isUsableTranslation(rawTranslated)) {
                                    rawFailed = true
                                    ""
                                } else {
                                    rawTranslated
                                }
                            }
                        }
                    }
                }.replace(WHITESPACE, " ").trim()
                if (rawFailed) null else joined
            }
        }
    }

    private fun needsRawTranslation(rawText: String): Boolean {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty() || !BlockFilter.hasHan(trimmed)) return false
        return !isPriceOnly(trimmed, PriceParser.extract(trimmed))
    }

    // 가격이 있고 한자가 元·万 외에 없는 블록은 번역하지 않고 원문 그대로 둔다.
    private fun isPriceOnly(text: String, prices: List<PriceMatch>): Boolean {
        if (prices.isEmpty()) return false
        val withoutCurrencyHan = text.replace("元", "").replace("万", "")
        return !BlockFilter.hasHan(withoutCurrencyHan)
    }

    private fun hasGlossaryTerm(text: String): Boolean {
        val terms = glossary?.terms ?: return false
        return terms.any { it.zh.isNotEmpty() && text.contains(it.zh) }
    }

    private fun isUsableTranslation(translated: String): Boolean {
        if (translated.isBlank()) return false
        if (hasRepeatedWord(translated)) return false
        return !isHanOnly(translated)
    }

    private fun hasRepeatedWord(translated: String): Boolean {
        val words = translated.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        var runLength = 1
        for (i in 1 until words.size) {
            runLength = if (words[i] == words[i - 1]) runLength + 1 else 1
            if (runLength >= 3) return true
        }
        return false
    }

    private fun isHanOnly(translated: String): Boolean {
        val hasHan = translated.any { BlockFilter.hasHan(it.toString()) }
        val hasHangul = translated.any { it in '\uAC00'..'\uD7A3' }
        return hasHan && !hasHangul
    }

    companion object {
        const val MIN_CONFIDENCE = 0.4f
        private val WHITESPACE = Regex("\\s+")
    }
}
