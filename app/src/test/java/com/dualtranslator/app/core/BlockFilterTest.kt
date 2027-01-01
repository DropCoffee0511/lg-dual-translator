package com.dualtranslator.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockFilterTest {

    @Test
    fun keepReturnsTrueForHanText() {
        assertTrue(BlockFilter.keep("包邮"))
    }

    @Test
    fun keepReturnsTrueForPriceOnlyText() {
        assertTrue(BlockFilter.keep("¥128"))
        assertTrue(BlockFilter.keep("RMB 50"))
    }

    @Test
    fun keepReturnsFalseForSymbolNumberOnlyText() {
        assertFalse(BlockFilter.keep("12:30"))
        assertFalse(BlockFilter.keep("★★★"))
        assertFalse(BlockFilter.keep("5G"))
    }

    @Test
    fun hasHanDetectsChineseCharacters() {
        assertTrue(BlockFilter.hasHan("包邮"))
        assertTrue(BlockFilter.hasHan("128元"))
        assertFalse(BlockFilter.hasHan("¥128"))
        assertFalse(BlockFilter.hasHan("12:30"))
        assertFalse(BlockFilter.hasHan(""))
    }
}
