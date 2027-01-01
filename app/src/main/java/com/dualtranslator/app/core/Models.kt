package com.dualtranslator.app.core

import java.math.BigDecimal

data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

data class OcrSymbol(val text: String, val box: Box)

data class OcrLine(
    val text: String,
    val box: Box,
    val confidence: Float = 1f,
    val symbols: List<OcrSymbol> = emptyList(),
) {
    // 글자 칸 정보는 수량 단위 복원용 부가 메타데이터라 기존 줄 동등성 비교는 바꾸지 않는다.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OcrLine) return false
        return text == other.text &&
            box == other.box &&
            confidence.compareTo(other.confidence) == 0
    }

    override fun hashCode(): Int {
        var result = text.hashCode()
        result = 31 * result + box.hashCode()
        result = 31 * result + confidence.hashCode()
        return result
    }
}

data class TextBlock(
    val text: String,
    val box: Box,
    val lineCount: Int,
    val confidence: Float = 1f,
)

data class PriceMatch(val raw: String, val cny: BigDecimal)

data class TranslatedItem(
    val id: Int,
    val source: String,
    val translated: String,
    val box: Box,
    val prices: List<PriceMatch>,
    val lineCount: Int = 1,
    val aiProviderId: String? = null,
)

data class TranslationResult(
    val items: List<TranslatedItem>,
    val frameWidth: Int,
    val frameHeight: Int,
    val translationFailed: Boolean,
    val untranslatedBoxes: List<Box> = emptyList(),
)
