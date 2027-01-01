package com.dualtranslator.app.core

object BlockFilter {
    // 중국어 OCR 범위만 한자로 보아 숫자·기호 블록과 구분한다.
    private val HAN_RANGES = listOf(
        0x3400..0x4DBF,
        0x4E00..0x9FFF,
        0xF900..0xFAFF,
        0x20000..0x2A6DF,
        0x2A700..0x2B73F,
        0x2B740..0x2B81F,
        0x2B820..0x2CEAF,
        0x2CEB0..0x2EBEF,
        0x30000..0x3134F,
    )

    fun keep(text: String): Boolean =
        hasHan(text) || PriceParser.extract(text).isNotEmpty()

    /** 상태바 아이콘이 한자로 잘못 읽히므로, 화면 맨 위 상태바 높이 안에 완전히 들어가는 줄은 버린다. */
    fun isStatusBarLine(box: Box, statusBarHeight: Int): Boolean =
        statusBarHeight > 0 && box.bottom <= statusBarHeight

    fun hasHan(text: String): Boolean =
        text.codePoints().anyMatch { codePoint -> HAN_RANGES.any { codePoint in it } }
}
