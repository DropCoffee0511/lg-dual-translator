package com.dualtranslator.app.core

import java.math.BigDecimal
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class KrwFormatterTest {

    @Test
    fun formatsBadgeWithNonBreakingSpaceAndThousandsSeparator() {
        assertEquals("(약\u00A024,960원)", KrwFormatter.badge(BigDecimal("128"), 195.0))
    }

    @Test
    fun formatsShortAmount() {
        assertEquals("7,800원", KrwFormatter.amount(BigDecimal("40"), 195.0))
    }

    @Test
    fun roundsHalfUpToNearestWon() {
        assertEquals("(약\u00A019,403원)", KrwFormatter.badge(BigDecimal("99.5"), 195.0))
    }

    @Test
    fun formatsLargeBadge() {
        assertEquals("(약\u00A02,340,000원)", KrwFormatter.badge(BigDecimal("12000"), 195.0))
    }

    @Test
    fun usesCommaSeparatorRegardlessOfDefaultLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("(약\u00A024,960원)", KrwFormatter.badge(BigDecimal("128"), 195.0))
            assertEquals("(약\u00A02,340,000원)", KrwFormatter.badge(BigDecimal("12000"), 195.0))
        } finally {
            Locale.setDefault(original)
        }
    }
}
