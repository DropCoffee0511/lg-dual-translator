package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PiiMaskerTest {

    @Test
    fun masksPhoneCardNationalIdEmailAndOrderNumbersAndRestoresExactly() {
        val masker = PiiMasker()
        val raw =
            "收件人电话 138-1234-5678 备用 010-9876-5432 邮箱 buyer_99@taobao.com " +
                "身份证 11010519920815341X 银行卡 6222 0212 3456 7890 123 " +
                "订单号 2026122899123456 运单 SF1423567890123"

        val masked = masker.mask(raw)

        assertFalse(masked.masked.contains("138-1234-5678"))
        assertFalse(masked.masked.contains("010-9876-5432"))
        assertFalse(masked.masked.contains("buyer_99@taobao.com"))
        assertFalse(masked.masked.contains("11010519920815341X"))
        assertFalse(masked.masked.contains("6222 0212 3456 7890 123"))
        assertFalse(masked.masked.contains("2026122899123456"))
        assertFalse(masked.masked.contains("SF1423567890123"))

        assertTrue(masked.masked.contains("⟦1⟧"))
        assertEquals(7, masked.placeholders.size)

        val translated = "수령인 전화 ⟦1⟧ 예비 ⟦2⟧ 이메일 ⟦3⟧ 신분증 ⟦4⟧ 카드 ⟦5⟧ 주문번호 ⟦6⟧ 운송장 ⟦7⟧"
        val restored = PiiMasker.unmask(translated, masked.placeholders)
        assertEquals(
            "수령인 전화 138-1234-5678 예비 010-9876-5432 이메일 buyer_99@taobao.com " +
                "신분증 11010519920815341X 카드 6222 0212 3456 7890 123 " +
                "주문번호 2026122899123456 운송장 SF1423567890123",
            restored,
        )
    }

    @Test
    fun keepsPricesAndProductModelNamesUnmasked() {
        val masker = PiiMasker()
        val raw = "官方旗舰店 RTX4060Ti WH-1000XM5 iPhone15Pro V50S A2849 券后 ¥1,299.50 原价 2599元 ¥1.5万"

        val masked = masker.mask(raw)

        assertEquals(raw, masked.masked)
        assertTrue(masked.placeholders.isEmpty())
    }

    @Test
    fun masksSpacedDottedAndPrefixedNumberSequences() {
        val mustMask = listOf(
            "13812345678 万先生",
            "13812345678 元",
            "138 12345678",
            "1381234 5678",
            "138.1234.5678",
            "021 1234 5678",
            "0571 88886666",
            "110105 19920815 341X",
            "SF 1423 5678 90123",
            "tel13812345678",
            "V13812345678",
            "JDVA12345678901",
            "2026122899123456.",
            "buyer @taobao.com",
            "buyer＠taobao.com",
            "１３８１２３４５６７８",
            "１３８ １２３４ ５６７８",
            "(021)12345678",
            "138  12345678",
            "110 105 199 208 153 41",
        )
        for (raw in mustMask) {
            val masked = PiiMasker().mask(raw)
            assertTrue("가려야 함: $raw", masked.placeholders.isNotEmpty())
            assertFalse("원문이 그대로 남으면 안 됨: $raw -> ${masked.masked}", masked.masked.contains(raw))
        }
    }

    @Test
    fun keepsPricesAndModelSpecsUnmasked() {
        val mustKeep = listOf(
            "¥1299",
            "1.2万人付款",
            "E5-2696V4",
            "LGA2011-3",
            "DDR4 3200MHz 16G",
            "¥99 ¥199 ¥299",
            "8G 16G 32G 2133",
            "36 37 38 39 40 41",
            "¥99 199 299 399",
            "2026-12-28 10:30",
        )
        for (raw in mustKeep) {
            val masked = PiiMasker().mask(raw)
            assertEquals(raw, masked.masked)
            assertTrue(masked.placeholders.isEmpty())
        }
    }

    @Test
    fun reusesSamePlaceholderForRepeatedPiiAcrossSameMaskerSession() {
        val masker = PiiMasker()
        val first = masker.mask("联系电话 13912345678")
        val second = masker.mask("再次确认 13912345678 与订单 9876543210")

        assertEquals("联系电话 ⟦1⟧", first.masked)
        assertEquals("再次确认 ⟦1⟧ 与订单 ⟦2⟧", second.masked)
        assertEquals(
            "재확인 13912345678 및 주문 9876543210",
            PiiMasker.unmask("재확인 ⟦1⟧ 및 주문 ⟦2⟧", second.placeholders),
        )
    }

    @Test
    fun masksFullWidthBracketAndDashPhones() {
        for (phone in listOf("（021）12345678", "（０２１）１２３４５６７８", "021—12345678", "021–12345678")) {
            val masked = PiiMasker().mask("电话$phone").masked
            org.junit.Assert.assertFalse(masked, masked.any { it.isDigit() && it != '0' && it != '1' })
            org.junit.Assert.assertFalse(masked, masked.contains(phone))
        }
    }

    @Test
    fun masksPhonesWithRepeatedSpacedOrUnusualDashes() {
        val phones = listOf(
            "021——12345678", "021--12345678", "021 - 12345678", "021 —— 12345678", "0571―88886666",
            "021−12345678", "021‑12345678", "021─12345678", "(021)-12345678", "（021）——12345678",
            "138——1234——5678",
        )
        for (phone in phones) {
            val result = PiiMasker().mask("电话 $phone 联系")
            assertFalse("$phone -> ${result.masked}", result.masked.any { it.isDigit() && it != '1' })
            assertEquals("电话 ⟦1⟧ 联系", result.masked)
            assertEquals("电话 $phone 联系", PiiMasker.unmask(result.masked, result.placeholders))
        }
    }

    @Test
    fun masksNumberThatOverlapsAnotherMaskedNumber() {
        for (text in listOf("021 - 12345678 13812345678", "(021)12345678 / 021 - 87654321 13912345678")) {
            val result = PiiMasker().mask(text)
            assertFalse(result.masked, Regex("""\d{5,}""").containsMatchIn(result.masked))
            assertEquals(text, PiiMasker.unmask(result.masked, result.placeholders))
        }
    }

    @Test
    fun keepsRangesWithRepeatedDashesUnmasked() {
        for (text in listOf("¥99——199", "2025——2026款", "36——42码", "2026-12-01 - 2026-12-30", "满300 - 40", "0.5 - 1.5米")) {
            assertEquals(text, PiiMasker().mask(text).masked)
        }
    }

    @Test
    fun masksSpacedAndMultiDashMobileAndServicePhonesAndRestores() {
        val mustMask = listOf(
            "138 - 1234 - 5678",
            "139- 8765 -4321",
            "158    -    2345    -    6789",
            "138----1234----5678",
            "138----------1234----------5678",
            "１３８ － １２３４ － ５６７８",
            "１３８　－　１２３４　－　５６７８",
            "１３８－－－－１２３４－－－－５６７８",
            "138 – 1234 — 5678",
            "186 — 1122 ― 3344",
            "400 - 123 - 4567",
            "400 - 8123 - 456",
            "800 - 820 - 8888",
            "800 - 8123 - 456",
            "400----123----4567",
            "800----8123----456",
            "４００ － １２３ － ４５６７",
            "８００ － ８１２３ － ４５６",
        )
        for (raw in mustMask) {
            val wrapped = "电话 $raw 联系"
            val result = PiiMasker().mask(wrapped)
            assertEquals("가려야 함: $raw", "电话 ⟦1⟧ 联系", result.masked)
            assertEquals("복원돼야 함: $raw", wrapped, PiiMasker.unmask(result.masked, result.placeholders))
        }
    }

    @Test
    fun keepsF33ReviewAndUnitSuffixedInputsUnmasked() {
        val mustKeep = listOf(
            // 가리지 않아야 하는 목록
            "¥1299 - 1599",
            "36 - 45码",
            "2026 - 12 - 29",
            "100 - 200 - 300元",
            "500+ - 1000+",
            "10 - 20 - 30cm",
            // 앞뒤 숫자·통화 기호·단위 경계(전화번호 묶음 모양과 겹치는 경우)
            "9138 - 1234 - 5678",
            "138 - 1234 - 56789",
            "1400 - 123 - 4567",
            "400 - 123 - 45678",
            "0.400 - 123 - 4567",
            "400 - 123 - 4567.50",
            "¥400 - 800 - 1200",
            "¥ 400 - 800 - 1200",
            "￥ 138 - 1000 - 2000",
            "150 - 1000 - 1500mm",
            "150 - 1000 - 1500 mm",
            "400 - 600 - 1000cm",
            "400 - 600 - 1000 cm",
            "400 - 600 - 1000g",
            "400 - 600 - 1000 g",
            "150 - 1000 - 2000ml",
            "150 - 1000 - 2000 ml",
            "400 - 600 - 1000克",
            "400 - 600 - 1000 克",
            "150 - 1000 - 1500毫米",
            "400 - 600 - 1000毫升",
            "400 - 600 - 1000个",
            "400 - 600 - 1000 个",
            "400 - 600 - 1000包",
            "400 - 600 - 1000 包",
            "400 - 600 - 1000件",
            "400 - 600 - 1000 件",
            "400 - 800 - 1200元",
            "400 - 800 - 1200 元",
            "135 - 1000 - 1200码",
            // 가리지 않아야 하는 입력 1
            "¥99.00 - 1299.00",
            "¥1299.00 - 1599.00",
            "128.00 - 1599.00元",
            "尺寸 1200 - 1500 - 1800mm",
            "规格 500 - 1000 - 2000g",
            "100 - 500 - 1000件起批",
            "型号 RTX 4060 - 4070 - 4080",
            "满1000 - 100 2000 - 300",
            "有效期 2026.12.01 - 2026.12.31",
            "活动时间 2026-12-01 00:00 - 2026-12-31 23:59",
            "2026 - 12 - 29 14:30",
            // 가리지 않아야 하는 입력 2
            "净含量 300 - 500 - 1000克",
            "容量 250 - 500 - 1000毫升",
            "尺寸 800 - 1000 - 1200毫米",
            "尺寸 1000 - 1200 - 1500 - 1800毫米",
            "尺寸 800 - 1000 - 1200 mm",
            "批发 100 - 500 - 1000个",
            "规格 100 - 300 - 1000包",
            "功率 500 - 800 - 1200瓦",
            "¥ 500 - 800 - 1000",
            "尺码 36\u00A038\u00A040\u00A042码",
            "¥99\u00A0199\u00A0299",
        )
        for (raw in mustKeep) {
            val masked = PiiMasker().mask(raw)
            assertEquals("가리면 안 됨: $raw", raw, masked.masked)
            assertTrue("자리표시자가 없어야 함: $raw", masked.placeholders.isEmpty())
        }
    }

    @Test
    fun keepsMainMaskingOnF33ReviewRegressionCases() {
        val mustStillMask = listOf(
            "账号 1 - 622 848 001 234 567 89" to "账号 1 - ⟦1⟧",
            "卡1----110 105 199 208 153 41" to "卡1----⟦1⟧",
            "622 848 001 234 567 89 - 12 34" to "⟦1⟧ - 12 34",
            "卡号 6228-48-01 2345-67-89" to "卡号 ⟦1⟧",
            "电话 4008-12-34 8009-56-78" to "电话 ⟦1⟧",
            "卡号 6222-02-12 3456-08-19" to "卡号 ⟦1⟧",
            "卡号 6222-02-12-3456-08-19" to "卡号 ⟦1⟧",
            "电话 4008-10-15 8009-06-20" to "电话 ⟦1⟧",
            "+86(021)1234-5678" to "+86⟦1⟧",
            "0086(0755)8888-6666" to "0086⟦1⟧",
            "客服1(021)12345678" to "客服1⟦1⟧",
            "(021)\n1234-5678" to "⟦1⟧",
            "021-\n12345678" to "⟦1⟧",
        )
        for ((raw, expected) in mustStillMask) {
            val result = PiiMasker().mask(raw)
            assertEquals("main과 동일하게 가려야 함: $raw", expected, result.masked)
            assertEquals(raw, PiiMasker.unmask(result.masked, result.placeholders))
        }
    }

    @Test(timeout = 10_000L)
    fun handlesTwoThousandCharRepeatedInputsQuickly() {
        val inputs = listOf(
            "1" + " -".repeat(1000),
            "1".repeat(2000),
            "12 - 34 ".repeat(250),
            "138 - " + "1234 - ".repeat(285),
            "400 - " + "123 - ".repeat(333),
            "800 - " + "1234 - ".repeat(285),
            "138" + "-".repeat(1990) + "1234",
            "-".repeat(2000),
        )
        for (input in inputs) {
            val result = PiiMasker().mask(input)
            assertTrue(result.masked.isNotEmpty())
        }
    }

    @Test
    fun keepsMeterLiAndMuRangesUnmaskedWhileMaskingPhoneBeforeSurnameMi() {
        val mustKeep = listOf(
            "150 - 1000 - 1500米",
            "150 - 1000 - 1500 米",
            "150 - 1000 - 1500里",
            "150 - 1000 - 1500 里",
            "150 - 1000 - 1500亩",
            "150 - 1000 - 1500 亩",
        )
        for (raw in mustKeep) {
            val result = PiiMasker().mask(raw)
            assertEquals("단위 범위는 가리면 안 됨: $raw", raw, result.masked)
            assertTrue("자리표시자가 없어야 함: $raw", result.placeholders.isEmpty())
        }

        val phoneWithHonorific = "138 - 1234 - 5678 米先生"
        val masked = PiiMasker().mask(phoneWithHonorific)
        assertEquals("⟦1⟧ 米先生", masked.masked)
        assertEquals(phoneWithHonorific, PiiMasker.unmask(masked.masked, masked.placeholders))
    }
}
