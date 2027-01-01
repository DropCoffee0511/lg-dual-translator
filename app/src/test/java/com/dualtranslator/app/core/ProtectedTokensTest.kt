package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectedTokensTest {

    private fun tokensOf(text: String): List<String> =
        ProtectedTokens.find(text).map { it.text }

    @Test
    fun findsModelAndSpecTokens() {
        val samples = listOf(
            "V100", "DDR4", "E5-2696V4", "LGA2011-3", "64G",
            "3200MHz", "PCIe 4.0", "x16", "2.5kg", "NVIDIA Tesla",
        )
        for (token in samples) {
            assertTrue("$token 포함", tokensOf("제품 $token 사양").contains(token))
        }
    }

    @Test
    fun findsTokenNextToHanCharacters() {
        assertEquals(listOf("64G"), tokensOf("64G显卡"))
        assertEquals(listOf("500mAh"), tokensOf("500mAh电池"))
    }

    @Test
    fun doesNotMatchPlainWordsAndNumbers() {
        assertTrue(tokensOf("包邮现货").isEmpty())
        assertTrue(tokensOf("hello world").isEmpty())
        assertTrue(tokensOf("1299").isEmpty())
    }

    @Test
    fun preservedChecksCaseAndSpaceDifferences() {
        val original = "PCIe 4.0接口"
        assertTrue(ProtectedTokens.isPreserved(original, "pcie4.0 그래픽카드"))
        assertFalse(ProtectedTokens.isPreserved(original, "그래픽카드"))
    }

    @Test
    fun identityIsPreservedForModelAndSpecStrings() {
        val samples = listOf(
            "SSD 512GB", "RTX 4060Ti", "RX 7800XT", "2x16GB", "16GBx2",
            "Redmi 12GB", "iPhone 15Pro", "NVMe 1TB", "4K144Hz",
            "PCIe 4.0 x16", "E5-2696V4", "LGA2011-3", "DDR4 3200MHz 16G",
        )
        for (sample in samples) {
            assertTrue("identity: $sample", ProtectedTokens.isPreserved(sample, sample))
        }
    }

    @Test
    fun preservedRequiresTokenBoundaries() {
        assertFalse(ProtectedTokens.isPreserved("V100", "V1000"))
        assertFalse(ProtectedTokens.isPreserved("V100", "XV100"))
        assertTrue(ProtectedTokens.isPreserved("V100", "V100显卡"))
    }

    @Test
    fun restoreReturnsOriginalSurfaceForm() {
        val original = "PCIe 4.0接口"
        val restored = ProtectedTokens.restore(original, "PCIE4.0 그래픽카드")
        assertEquals("PCIe 4.0 그래픽카드", restored)
    }

    @Test
    fun everyTextPreservesItselfIncludingBrandNamesEndingInDigits() {
        val names = listOf(
            "iPhone Pro Max", "Redmi Note13", "Huawei Mate60 Pro", "Xiaomi Pad6 Pro", "Nike Air Max90",
            "New Balance NB574", "GeForce RTX4060Ti", "FURY DDR4", "AUX 3.5mm", "WiFi 2.4G", "DC 5.5V",
            "SSD 512GB", "2x16GB", "4K144Hz", "PCIe 4.0 x16", "E5-2696V4", "LGA2011-3",
        )
        for (name in names) {
            org.junit.Assert.assertTrue(name, ProtectedTokens.isPreserved(name, name))
            org.junit.Assert.assertTrue(name, ProtectedTokens.isPreserved("新款${name}正品", "신상 $name 정품"))
        }
        // 조합 순서와 띄어쓰기에 따라 단어 중간에서 끊기는 경우를 고정된 난수로 넓게 확인한다.
        val random = kotlin.random.Random(42)
        val parts = names.flatMap { it.split(' ') } + listOf("三星", "包邮", "16", "3.5", "-", ".", "x", "V")
        repeat(20_000) {
            val text = (1..random.nextInt(1, 7)).joinToString("") {
                parts[random.nextInt(parts.size)] + if (random.nextBoolean()) " " else ""
            }
            org.junit.Assert.assertTrue(text, ProtectedTokens.isPreserved(text, text))
        }
        org.junit.Assert.assertFalse(ProtectedTokens.isPreserved("Redmi Note13", "Redmi Note12"))
        org.junit.Assert.assertFalse(ProtectedTokens.isPreserved("AUX 3.5mm", "AUX 13.5mm"))
    }
}
