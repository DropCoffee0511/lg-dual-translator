package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SalesPhrasesTest {

    private fun fixedOf(text: String): List<String> =
        SalesPhrases.split(text).filterIsInstance<SalesPhrases.Part.Fixed>().map { it.ko }

    private fun localize(text: String, raw: (String) -> String = { it }): String =
        SalesPhrases.split(text).joinToString(" ") { part ->
            when (part) {
                is SalesPhrases.Part.Fixed -> part.ko
                is SalesPhrases.Part.Raw -> raw(part.text.trim())
            }
        }.replace(Regex("\\s+"), " ").trim()

    @Test
    fun tableExamplesBecomeNaturalKorean() {
        assertEquals("2,000명 이상 구매 무료배송", localize("2000+人付款 包邮") { if (it == "包邮") "무료배송" else it })
        assertEquals("500명 이상 구매 무료배송", localize("500+人付款 包邮") { if (it == "包邮") "무료배송" else it })
        assertEquals("1만 명 이상 구매 무료배송", localize("1万+人付款 包邮") { if (it == "包邮") "무료배송" else it })
        assertEquals("800명 이상 구매 익일 도착", localize("800+人付款 次日达") { if (it == "次日达") "익일 도착" else it })
    }

    @Test
    fun eachRuleNormalAndBoundaryForms() {
        assertEquals(listOf("500명 구매"), fixedOf("500人付款"))
        assertEquals(listOf("2,000명 이상 구매"), fixedOf("2000+人付款"))
        assertEquals(listOf("1.2만 명 구매"), fixedOf("1.2万人付款"))
        assertEquals(listOf("2만 명 이상 구매"), fixedOf("2w+人付款"))
        assertEquals(listOf("1,234명 이상 수령"), fixedOf("1234+人收货"))
        assertEquals(listOf("2,000개 이상 판매"), fixedOf("已售2000+"))
        assertEquals(listOf("2,000개 이상 판매"), fixedOf("已售2000+件"))
        assertEquals(listOf("1만 개 이상 판매"), fixedOf("已售1万+件"))
        assertEquals(listOf("월 판매량 500개 이상"), fixedOf("月销500+"))
        assertEquals(listOf("월 판매량 1.2만 개"), fixedOf("月销1.2万"))
        assertEquals(listOf("100개 이상 후기"), fixedOf("100+条评价"))
        assertEquals(listOf("1,234명 장바구니에 담음"), fixedOf("1234人加购"))
        assertEquals(listOf("100명 이상 찜함"), fixedOf("100+人想要"))
        assertEquals(listOf("호평률 99%"), fixedOf("好评率99%"))
        assertEquals(listOf("호평률 99.9%"), fixedOf("好评率99.9%"))
        assertEquals(listOf("100 이상 구매 시 50 할인"), fixedOf("满100减50"))
        assertEquals(listOf("1만 이상 구매 시 1,000 할인"), fixedOf("满1万减1000"))
        assertEquals(listOf("20% 할인"), fixedOf("8折"))
        assertEquals(listOf("15% 할인"), fixedOf("8.5折"))
        assertEquals(listOf("30% 할인"), fixedOf("打7折"))
        assertEquals(listOf("5개까지만 구매 가능"), fixedOf("限购5件"))
        assertEquals(listOf("3개만 남음"), fixedOf("仅剩3件"))
        assertEquals(listOf("48시간 이내 발송"), fixedOf("48小时内发货"))
    }

    @Test
    fun reviewCountRulesBeforeAndAfter() {
        assertEquals(listOf("100개 후기"), fixedOf("评价100条"))
        assertEquals(listOf("1.2만 개 후기"), fixedOf("评价1.2万条"))
        assertEquals(listOf("1.2만 개 이상 후기"), fixedOf("评价1.2万+条"))
        assertEquals(listOf("누적 500개 후기"), fixedOf("累计评价500条"))
        assertEquals(listOf("누적 3만 개 이상 후기"), fixedOf("累计评价3万+条"))
        // 기존 `N条评价` 규칙과 겹치면 지금과 같은 결과가 나와야 한다.
        assertEquals(listOf("1.2만 개 후기"), fixedOf("1.2万条评价"))
        assertEquals("评价 1.2만 개 후기", localize("评价1.2万条评价"))
    }

    @Test
    fun reviewCountRuleLeavesAmbiguousFormsAlone() {
        for (raw in listOf("评价 5", "评价4.8", "评价3条裤子", "不评价3条", "未评价3条", "累计评价500", "累计评价4.8", "评价3条 裤子")) {
            assertTrue("규칙이 걸리면 안 됨: $raw", fixedOf(raw).isEmpty())
        }
    }

    @Test
    fun cumulativeReviewCountWithoutTiaoIsFixed() {
        assertEquals(listOf("누적 1.2만 개 이상 후기"), fixedOf("累计评价1.2万+"))
        assertEquals(listOf("누적 1.2만 개 후기"), fixedOf("累计评价1.2万"))
        // 뒤에 한자가 이어지면 확정하지 않는다.
        assertTrue(fixedOf("累计评价1.2万+件").isEmpty())
    }

    @Test
    fun reviewCountAllowsFollowingFixedSalesPhrase() {
        assertEquals(listOf("3개 후기"), fixedOf("评价3条包邮"))
        assertEquals(listOf("3개 후기", "호평률 98%"), fixedOf("评价3条 好评率98%"))
        assertEquals(listOf("3개 후기"), fixedOf("评价3条 包邮"))
    }

    @Test
    fun similarButDifferentSentencesDoNotMatch() {
        val noMatch = listOf(
            "2000年",
            "满意",
            "折叠",
            "1折叠",
            "8.5折叠",
            "已售后无忧",
            "月销量500+",
            "好评率99.9",
            "满减活动",
            "限购",
            "仅剩最后3件",
            "发货48小时",
            "18折",
            "10折",
        )
        for (raw in noMatch) {
            assertTrue("규칙이 걸리면 안 됨: $raw", fixedOf(raw).isEmpty())
        }
    }

    @Test
    fun mixedLineKeepsOrderAndLeavesOtherPartsToExistingTranslation() {
        val result = localize("包邮 2000+人付款 次日达") { text ->
            when (text) {
                "包邮" -> "무료배송"
                "次日达" -> "익일 도착"
                else -> text
            }
        }
        assertEquals("무료배송 2,000명 이상 구매 익일 도착", result)
    }

    @Test
    fun priceTokensStayInRawPartsUnchanged() {
        val parts = SalesPhrases.split("¥1299 500+人付款")
        assertEquals(listOf("500명 이상 구매"), parts.filterIsInstance<SalesPhrases.Part.Fixed>().map { it.ko })
        assertTrue(parts.filterIsInstance<SalesPhrases.Part.Raw>().any { it.text.contains("¥1299") })
    }

    @Test
    fun handlesUppercaseWCommaDecimalsFullReductionYuanAndOcrSpaces() {
        assertEquals(listOf("10만 개 이상 판매"), fixedOf("已售10W+"))
        assertEquals(listOf("10만 개 이상 판매"), fixedOf("已售10W+件"))
        assertEquals(listOf("월 판매량 1.5만 개 이상"), fixedOf("月销1.5W+"))
        assertEquals(listOf("2만 명 이상 구매"), fixedOf("2W+人付款"))
        assertEquals(listOf("1,200.5만 개 판매"), fixedOf("已售1,200.5万"))
        assertEquals(listOf("1,200.5만 명 구매"), fixedOf("1,200.5万人付款"))

        assertEquals("100 이상 구매 시 50위안 할인", localize("满100减50元"))
        assertEquals("300위안 이상 구매 시 30위안 할인", localize("满300元减30元"))
        assertFalse(localize("满100减50元") { if (it == "元") "위안" else it }.contains("할인 위안"))

        assertEquals(listOf("2,000명 이상 구매"), fixedOf("2000+ 人付款"))
        assertEquals(listOf("2,000명 이상 구매"), fixedOf("2000 +人付款"))
        assertEquals(listOf("2,000명 이상 구매"), fixedOf("2000 + 人付款"))
        assertEquals(listOf("2,000명 이상 구매"), fixedOf("2000+人 付款"))
    }

    @Test
    fun doesNotSwallowPrecedingWordDaBeforeDiscount() {
        assertEquals(
            listOf(SalesPhrases.Part.Raw("小苏打"), SalesPhrases.Part.Fixed("20% 할인")),
            SalesPhrases.split("小苏打8折"),
        )
        assertEquals(
            listOf(SalesPhrases.Part.Raw("一打"), SalesPhrases.Part.Fixed("20% 할인")),
            SalesPhrases.split("一打8折"),
        )
        assertEquals(
            listOf(SalesPhrases.Part.Raw("手打"), SalesPhrases.Part.Fixed("20% 할인")),
            SalesPhrases.split("手打8折"),
        )
    }

    @Test
    fun rejectsAmbiguousBoundariesUnitsFoldSpecsAndProtectedTokens() {
        val noMatch = listOf(
            // 검토 1: 다른 단위·퍼센트·범위
            "已售1亿+",
            "已售85%",
            "满100减20%",
            "满100减10-50",
            // 검토 3: 件 누락 및 다른 단위·세트
            "活动仅剩3天",
            "仅剩2小时",
            "限购500g",
            "限购1单",
            "限购2件套",
            "已售100件套",
            "限购5",
            "仅剩3",
            // 검토 4: 折后·쉼표 뒤 숫자·折起·범위
            "立减5折后95元",
            "10,8折",
            "低至5折起",
            "2-3折",
            "2折-5折",
            // 검토 6: 접이식 상품 규격·서수·시각
            "晴雨5折伞",
            "短款3折钱包",
            "华为3折屏手机",
            "4折页宣传册",
            "第1,500人付款",
            "12:30小时内发货",
            // 검토 7: 용어집 단어(折扣)·ProtectedTokens 침범
            "享2折扣券",
            "Model 500人付款",
        )
        for (raw in noMatch) {
            assertEquals("원문 전체가 Raw 하나로 남아야 함: $raw", listOf(SalesPhrases.Part.Raw(raw)), SalesPhrases.split(raw))
        }
    }

    @Test
    fun splitFinishesInLinearTimeOnRepeatedMatchesAndRejectedCandidates() {
        val adversarial = "1人付款".repeat(400) + "10折叠".repeat(400)
        val alternating = "1人付款10折叠".repeat(400)

        // 워밍업 후 큰 입력에서도 폭주 없이 빠르게 끝나는지 확인한다.
        SalesPhrases.split("1人付款10折叠")
        val startedNs = System.nanoTime()
        val parts1 = SalesPhrases.split(adversarial)
        val parts2 = SalesPhrases.split(alternating)
        val largeParts = SalesPhrases.split("1人付款".repeat(1600) + "10折叠".repeat(1600))
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000

        assertEquals(400, parts1.filterIsInstance<SalesPhrases.Part.Fixed>().size)
        assertEquals("10折叠".repeat(400), (parts1.last() as SalesPhrases.Part.Raw).text)
        assertEquals(400, parts2.filterIsInstance<SalesPhrases.Part.Fixed>().size)
        assertEquals(1600, largeParts.filterIsInstance<SalesPhrases.Part.Fixed>().size)
        assertTrue("정규식 매칭 루프가 너무 느림: ${elapsedMs}ms", elapsedMs < 500)
    }

    @Test
    fun doesNotCutAcrossCustomGlossaryTermBoundaries() {
        val glossary = Glossary(
            listOf(
                GlossaryTerm("发货地区", "발송 지역", emptyList()),
                GlossaryTerm("优惠8折券", "우대 할인권", emptyList()),
                GlossaryTerm("人付款", "명 구매", emptyList()),
            )
        )
        assertEquals(
            listOf(SalesPhrases.Part.Raw("48小时内发货地区")),
            SalesPhrases.split("48小时内发货地区", glossary),
        )
        assertEquals(
            listOf(SalesPhrases.Part.Raw("领优惠8折券")),
            SalesPhrases.split("领优惠8折券", glossary),
        )
        assertEquals(
            listOf(SalesPhrases.Part.Fixed("2,000명 이상 구매")),
            SalesPhrases.split("2000+人付款", glossary),
        )
    }

    @Test
    fun rejectsSpacedFoldableProductsAfterZheWhileKeepingDiscounts() {
        val foldableNoMatch = listOf(
            "3折 伞",
            "5折 雨伞",
            "晴雨5折雨伞",
            "短款 3折 钱包",
            "华为 3折 屏",
            "4折 页",
            "4折 宣传册",
            "3折 梯",
            "3折 人字梯",
            "3折 床",
            "3折 床垫",
            "2折 桌",
            "3折 椅",
        )
        for (raw in foldableNoMatch) {
            assertEquals("접이식 상품은 줄 전체가 Raw로 남아야 함: $raw", listOf(SalesPhrases.Part.Raw(raw)), SalesPhrases.split(raw))
        }

        assertEquals(
            listOf(SalesPhrases.Part.Fixed("20% 할인"), SalesPhrases.Part.Raw(" 包邮")),
            SalesPhrases.split("8折 包邮"),
        )
        assertEquals(
            listOf(SalesPhrases.Part.Fixed("20% 할인"), SalesPhrases.Part.Raw(" 连衣裙")),
            SalesPhrases.split("8折 连衣裙"),
        )
    }
}
