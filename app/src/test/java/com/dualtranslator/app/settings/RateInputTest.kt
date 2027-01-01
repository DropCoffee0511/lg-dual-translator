package com.dualtranslator.app.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RateInputTest {

    @Test
    fun validRateInputsParseToDouble() {
        assertEquals(195.0, SettingsStore.parseRate("195")!!, 1e-6)
        assertEquals(201.5, SettingsStore.parseRate(" 201.5 ")!!, 1e-6)
        assertEquals(10000.0, SettingsStore.parseRate("10000")!!, 1e-6)
    }

    @Test
    fun invalidRateInputsReturnNull() {
        assertNull(SettingsStore.parseRate("0"))
        assertNull(SettingsStore.parseRate("-1"))
        assertNull(SettingsStore.parseRate("abc"))
        assertNull(SettingsStore.parseRate(""))
        assertNull(SettingsStore.parseRate("   "))
        assertNull(SettingsStore.parseRate("NaN"))
        assertNull(SettingsStore.parseRate("Infinity"))
        assertNull(SettingsStore.parseRate("-Infinity"))
        assertNull(SettingsStore.parseRate("10001"))
    }
}
