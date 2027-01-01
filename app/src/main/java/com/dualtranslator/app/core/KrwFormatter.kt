package com.dualtranslator.app.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

object KrwFormatter {
    // 좁은 박스에서도 "(약 158,730 / 원)"처럼 쪼개지지 않도록 줄바꿈 금지 공백을 쓴다.
    fun badge(cny: BigDecimal, rate: Double): String = "(약\u00A0${amount(cny, rate)})"

    /** 좁은 칸에서 금액 숫자가 잘리지 않도록 쓰는 짧은 표기. */
    fun amount(cny: BigDecimal, rate: Double): String {
        val krw = cny.multiply(BigDecimal.valueOf(rate))
            .setScale(0, RoundingMode.HALF_UP)
            .toBigInteger()
        // 기본 로캘이 독일어처럼 쉼표 구분을 쓰지 않아도 표기가 일관되도록 로캘을 고정한다.
        val grouped = String.format(Locale.US, "%,d", krw)
        return "${grouped}원"
    }
}
