package com.dualtranslator.app.translate

import com.dualtranslator.app.core.Glossary
import com.dualtranslator.app.core.GlossaryTerm
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GlossaryTranslatorTest {
    class FakeEngine : TranslatorEngine {
        val received = mutableListOf<List<String>>()
        override suspend fun translateBatch(texts: List<String>): List<String> {
            received.add(texts)
            return texts.map { "[${it}]" }
        }
    }

    @Test
    fun baoyouNoEngine() = runBlocking {
        val g = Glossary(listOf(GlossaryTerm("包邮","무료배송",emptyList<String>())))
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, g)
        assertEquals("무료배송", (gt.translateBatch(listOf("包邮")))[0])
        assertEquals(0, fe.received.size)
    }

    @Test
    fun yishouNoEngine() = runBlocking {
        val g = Glossary(listOf(GlossaryTerm("已售","판매량",emptyList<String>())))
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, g)
        assertEquals("판매량 2000+", (gt.translateBatch(listOf("已售2000+")))[0])
        assertEquals(0, fe.received.size)
    }

    @Test
    fun qitianRemainderExact() = runBlocking {
        val g = Glossary(listOf(GlossaryTerm("七天无理由","7일무조건반품",emptyList<String>())))
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, g)
        assertEquals("7일무조건반품 [退货]", (gt.translateBatch(listOf("七天无理由退货")))[0])
        assertEquals(listOf(listOf("退货")), fe.received)
    }

    @Test
    fun longSentencePassedWhole() = runBlocking {
        val long = "这是一个非常长的中文句子用来测试整句翻译功能超过十六个汉字"
        val g = Glossary(emptyList<GlossaryTerm>())
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, g)
        assertEquals("[$long]", (gt.translateBatch(listOf(long)))[0])
        assertEquals(listOf(listOf(long)), fe.received)
    }

    @Test
    fun dedupRawAcrossTexts() = runBlocking {
        val g = Glossary(listOf(GlossaryTerm("包邮","무료배송",emptyList<String>()), GlossaryTerm("已售","판매량",emptyList<String>())))
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, g)
        val r = gt.translateBatch(listOf("红色包邮","红色已售"))
        assertEquals("[红色] 무료배송", r[0])
        assertEquals("[红色] 판매량", r[1])
        assertEquals(listOf(listOf("红色")), fe.received)
    }

    @Test
    fun longWithGlossaryPostCorrect() = runBlocking {
        val long = "这是一个非常长的中文句子用来测试整句翻译功能超过十六个汉字包邮"
        val g = Glossary(listOf(GlossaryTerm("包邮","무료배송",listOf("무료 우편"))))
        val fe = FakeEngine()
        fe.received.clear()
        // make engine return wrong phrase
        val fake = object : TranslatorEngine {
            val rec = mutableListOf<List<String>>()
            override suspend fun translateBatch(texts: List<String>): List<String> {
                rec.add(texts); return texts.map { it.replace("包邮","무료 우편") }
            }
        }
        val gt = GlossaryTranslator(fake, g)
        val r = gt.translateBatch(listOf(long))[0]
        assertEquals(true, r.contains("무료배송"))
        assertEquals(listOf(listOf(long)), fake.rec)
    }

    @Test
    fun postCorrectNoZhKeepsWrong() = runBlocking {
        val g = Glossary(listOf(GlossaryTerm("包邮","무료배송",listOf("무료 우편"))))
        assertEquals("무료 우편", g.postCorrect("无此词", "무료 우편"))
    }

    @Test
    fun mixedOrderPreserved() = runBlocking {
        val long = "这是一个非常长的中文句子用来测试整句翻译功能超过十六个汉字"
        val g = Glossary(listOf(GlossaryTerm("包邮","무료배송",emptyList<String>())))
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, g)
        val r = gt.translateBatch(listOf("包邮", long))
        assertEquals(2, r.size)
        assertEquals("무료배송", r[0])
    }

    private fun assetGlossary(): Glossary =
        Glossary.fromJson(File("src/main/assets/taobao_glossary.json").readText())

    @Test
    fun shortPriceAfterTermStaysOutOfEngine() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, assetGlossary())

        assertEquals("쿠폰적용가 ¥99.5", gt.translateBatch(listOf("券后¥99.5"))[0])
        assertEquals(0, fe.received.size)
    }

    @Test
    fun shortMixedRawSendsOnlyNonPriceFragmentsToEngine() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, Glossary(emptyList<GlossaryTerm>()))

        val result = gt.translateBatch(listOf("花了¥99.5买的"))[0]

        assertEquals(listOf(listOf("花了", "买的")), fe.received)
        assertEquals("[花了] ¥99.5 [买的]", result)
    }

    @Test
    fun longSentenceSendsPreparedTextToEngine() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, assetGlossary())
        val source = "花了¥99.5买的，性价比很高，质量也特别好用起来很舒服"

        val result = gt.translateBatch(listOf(source))[0]

        // rewrite와 ¥→숫자元 변환이 적용된 문자열이 엔진에 들어가고, 긴 문장은 통째로 한 번에 전달된다.
        assertEquals(
            listOf(listOf("花了99.5元买的，很划算，质量也特别好用起来很舒服")),
            fe.received,
        )
        assertEquals("[花了99.5元买的，很划算，质量也特别好用起来很舒服]", result)
    }

    @Test
    fun longTextSendsExpandedWanNumbersToEngine() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, Glossary(emptyList<GlossaryTerm>()))
        val source = "这款充电宝容量特别大而且支持快速充电续航也非常持久耐用"

        val result = gt.translateBatch(listOf("1.5万毫安 " + source))[0]

        assertEquals(1, fe.received.size)
        assertTrue(fe.received[0].toString().contains("15,000毫安"))
        assertTrue(result.contains("15,000"))
    }

    private fun optionGlossary() = Glossary(
        listOf(
            GlossaryTerm("颜色", "색상", emptyList<String>()),
            GlossaryTerm("藏青", "네이비", emptyList<String>()),
            GlossaryTerm("卡其", "카키", emptyList<String>()),
            GlossaryTerm("灰", "그레이", emptyList<String>()),
            GlossaryTerm("款式", "스타일", emptyList<String>()),
            GlossaryTerm("直筒", "스트레이트", emptyList<String>()),
            GlossaryTerm("微喇", "부츠컷", emptyList<String>()),
            GlossaryTerm("长度", "길이", emptyList<String>()),
            GlossaryTerm("常规", "일반", emptyList<String>()),
            GlossaryTerm("尺码", "사이즈", emptyList<String>()),
        )
    )

    @Test
    fun optionLineIsSplitAndRejoinedWithPunctuation() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, optionGlossary())

        val result = gt.translateBatch(listOf("颜色：藏青 / 卡其 / 灰；款式：直筒 / 微喇；长度: 常规"))[0]

        assertEquals("색상: 네이비 / 카키 / 그레이; 스타일: 스트레이트 / 부츠컷; 길이: 일반", result)
        assertEquals(0, fe.received.size)
    }

    @Test
    fun optionLineConvertsIdeographicCommaAndSeparator() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, Glossary(optionGlossary().terms + listOf(
            GlossaryTerm("材质", "소재", emptyList<String>()),
            GlossaryTerm("棉", "면", emptyList<String>()),
        )))

        val result = gt.translateBatch(listOf("颜色：藏青、卡其，材质：棉"))[0]

        assertEquals("색상: 네이비, 카키, 소재: 면", result)
    }

    @Test
    fun noticeLinesAreNotOptionLines() = runBlocking {
        val sources = listOf(
            "注意：收到货后请先检查，有问题联系客服",
            "追评：衣服质量很好，穿着很舒服，物流也很快",
            "温馨提示：本品不支持退换，介意慎拍，默认发中通",
        )
        for (source in sources) {
            val fe = FakeEngine()
            val gt = GlossaryTranslator(fe, Glossary(emptyList<GlossaryTerm>()))

            val result = gt.translateBatch(listOf(source))[0]

            assertEquals(listOf(listOf(source)), fe.received)
            assertEquals("[$source]", result)
        }
    }

    @Test
    fun labelCommaOptionLineKeepsDimensionVerbatim() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, Glossary(optionGlossary().terms + listOf(
            GlossaryTerm("尺寸", "치수 아님", emptyList<String>()),
            GlossaryTerm("原木色", "원목색", emptyList<String>()),
            GlossaryTerm("实木", "원목", emptyList<String>()),
        )))

        val result = gt.translateBatch(listOf("尺寸：120*60cm，颜色：原木色，材质：实木"))[0]

        // 이름표는 OptionLabels의 고정어로, 한자 없는 값은 글자 그대로 둔다.
        assertEquals("크기: 120*60cm, 색상: 원목색, 소재: 원목", result)
        assertEquals(0, fe.received.size)
    }

    @Test
    fun shortCommaPiecesAreOptionLine() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, Glossary(optionGlossary().terms + listOf(
            GlossaryTerm("黑", "블랙", emptyList<String>()),
            GlossaryTerm("白", "화이트", emptyList<String>()),
        )))

        val result = gt.translateBatch(listOf("颜色：黑，白，灰"))[0]

        assertEquals("색상: 블랙, 화이트, 그레이", result)
    }

    @Test
    fun optionLabelOnlyAppliesToWholePieceBeforeColon() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, Glossary(listOf(
            GlossaryTerm("颜色分类", "컬러 분류 아님", emptyList<String>()),
            GlossaryTerm("颜色", "컬러 값", emptyList<String>()),
        )))

        val classified = gt.translateBatch(listOf("颜色分类：红色 / 款式：颜色"))[0]
        assertEquals("색상 분류: [红色] / 스타일: 컬러 값", classified)
    }

    @Test
    fun durationValuesArePolishedInsideOptionLine() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, Glossary(listOf(
            GlossaryTerm("发货", "발송", emptyList<String>()),
            GlossaryTerm("时效", "배송 시간", emptyList<String>()),
        )))

        val result = gt.translateBatch(listOf("发货：2小时内 / 3天，时效：48小时"))[0]

        assertEquals("발송: 2시간 이내 / 3일, 배송 시간: 48시간", result)
        assertEquals(0, fe.received.size)
    }

    @Test
    fun fullwidthColonBetweenDigitsIsNotSplit() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, optionGlossary())

        val result = gt.translateBatch(listOf("尺码：12：30 / 3/4"))[0]

        assertEquals("사이즈: 12：30 / 3/4", result)
    }

    @Test
    fun numericDelimitersInsideOptionLineAreNotSplit() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, optionGlossary())

        val result = gt.translateBatch(listOf("尺码：1,200 / 3/4"))[0]

        assertEquals("사이즈: 1,200 / 3/4", result)
        assertEquals(0, fe.received.size)
    }

    @Test
    fun longPieceKeepsWholeTranslationPath() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, optionGlossary())
        val source = "颜色：藏青色卡其色灰色都是非常好看的流行颜色值得购买"

        val result = gt.translateBatch(listOf(source))[0]

        assertEquals(listOf(listOf("颜色：藏青色卡其色灰色都是非常好看的流行颜色值得购买")), fe.received)
        assertEquals("[颜色：藏青色卡其色灰色都是非常好看的流行颜色值得购买]", result)
    }

    @Test
    fun productNameUsesSegmentTranslationWithoutEngine() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, assetGlossary())

        val result = gt.translateBatch(listOf("秋冬新款加厚保暖毛衣女士宽松慵懒风针织衫外套"))[0]

        assertEquals(0, fe.received.size)
        assertEquals("가을·겨울 신상 두꺼운 보온 스웨터 여성 루즈핏 릴랙스 스타일 니트 아우터", result)
        assertTrue(result.none { it in '\u4e00'..'\u9fff' })
    }

    @Test
    fun miBaiSeIsNotSplitIntoMiSeAndBaiSe() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, assetGlossary())

        assertEquals("아이보리", gt.translateBatch(listOf("米白色"))[0])
        assertEquals(0, fe.received.size)
    }

    @Test
    fun colorClassificationFromDeviceExample() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, assetGlossary())

        assertEquals("색상 분류 : 블랙", gt.translateBatch(listOf("颜色分类:黑色"))[0])
        assertEquals(0, fe.received.size)
    }

    @Test
    fun smallSizeTermFromDeviceExample() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, assetGlossary())

        val result = gt.translateBatch(listOf("换了小一码"))[0]

        assertEquals(listOf(listOf("换了")), fe.received)
        assertEquals("[换了] 한 치수 작은 것", result)
    }

    @Test
    fun recommendedToFriendIsOneTerm() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, assetGlossary())

        assertEquals("친구에게도 추천했어요", gt.translateBatch(listOf("已经推荐给朋友了"))[0])
        assertEquals(0, fe.received.size)
    }

    @Test
    fun shortProtectedTokenStaysOutOfEngine() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, Glossary(emptyList<GlossaryTerm>()))

        val result = gt.translateBatch(listOf("这款是V100显卡"))[0]

        assertEquals(listOf(listOf("这款是", "显卡")), fe.received)
        assertEquals("[这款是] V100 [显卡]", result)
    }

    @Test
    fun shortSpecTokenNextToHanStaysOutOfEngine() = runBlocking {
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, Glossary(emptyList<GlossaryTerm>()))

        val result = gt.translateBatch(listOf("64G显卡"))[0]

        assertEquals(listOf(listOf("显卡")), fe.received)
        assertEquals("64G [显卡]", result)
    }

    @Test
    fun longSentenceWithDroppedTokenFallsBackToSegmented() = runBlocking {
        val received = mutableListOf<List<String>>()
        val fake = object : TranslatorEngine {
            override suspend fun translateBatch(texts: List<String>): List<String> {
                received += texts
                return texts.map { text ->
                    if (text.contains("V100")) text.replace("V100", "") else "[$text]"
                }
            }
        }
        val gt = GlossaryTranslator(fake, Glossary(emptyList<GlossaryTerm>()))
        val source = "这款显卡采用V100加速卡，显存64G，价格¥2999非常适合工作站使用"

        val result = gt.translateBatch(listOf(source))[0]

        assertEquals(listOf("这款显卡采用V100加速卡，显存64G，价格2999元非常适合工作站使用"), received[0])
        assertTrue(result.contains("V100"))
        assertTrue(result.contains("64G"))
        assertTrue(result.contains("¥2999"))
    }

    @Test
    fun longSentenceWithChangedAmountFallsBackToSegmented() = runBlocking {
        val fake = object : TranslatorEngine {
            override suspend fun translateBatch(texts: List<String>): List<String> =
                texts.map { text ->
                    if (text.contains("2999元")) text.replace("2999元", "3000元") else "[$text]"
                }
        }
        val gt = GlossaryTranslator(fake, Glossary(emptyList<GlossaryTerm>()))
        val source = "这款显卡采用V100加速卡，显存64G，价格¥2999非常适合工作站使用"

        val result = gt.translateBatch(listOf(source))[0]

        assertTrue(result.contains("¥2999"))
        assertTrue(result.none { result.contains("3000") })
    }

    @Test
    fun longSentenceRestoresOriginalTokenSurface() = runBlocking {
        val fe = object : TranslatorEngine {
            val received = mutableListOf<List<String>>()
            override suspend fun translateBatch(texts: List<String>): List<String> {
                received += texts
                return texts.map { it.replace("PCIe 4.0", "PCIE4.0") }
            }
        }
        val gt = GlossaryTranslator(fe, Glossary(emptyList<GlossaryTerm>()))
        val source = "这块主板支持PCIe 4.0接口，散热设计非常好用起来也很稳定可靠"

        val result = gt.translateBatch(listOf(source))[0]

        assertEquals(1, fe.received.size)
        assertTrue(result.contains("PCIe 4.0"))
        assertTrue(result.none { result.contains("PCIE4.0") })
    }

    @Test
    fun domainTermAppliesWithHintEvidenceInBatch() = runBlocking {
        val g = Glossary(
            terms = listOf(
                GlossaryTerm("苹果", "사과", emptyList<String>(), domain = "food"),
                GlossaryTerm("大米", "쌀", emptyList<String>()),
                GlossaryTerm("面粉", "밀가루", emptyList<String>()),
            ),
            domainHints = mapOf("food" to listOf("大米")),
        )
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, g)

        val results = gt.translateBatch(listOf("苹果手机", "大米面粉"))

        assertEquals("사과 [手机]", results[0])
        assertEquals("쌀 밀가루", results[1])
    }

    @Test
    fun domainTermIgnoredWithoutEnoughEvidence() = runBlocking {
        val g = Glossary(
            terms = listOf(
                GlossaryTerm("苹果", "사과", emptyList<String>(), domain = "food"),
                GlossaryTerm("香蕉", "바나나", emptyList<String>(), domain = "food"),
                GlossaryTerm("葡萄", "포도", emptyList<String>(), domain = "food"),
            ),
        )
        val fe1 = FakeEngine()
        val gt1 = GlossaryTranslator(fe1, g)
        assertEquals("[苹果香蕉]", gt1.translateBatch(listOf("苹果香蕉"))[0])

        val fe2 = FakeEngine()
        val gt2 = GlossaryTranslator(fe2, g)
        assertEquals("사과 바나나 포도", gt2.translateBatch(listOf("苹果香蕉葡萄"))[0])
        assertEquals(0, fe2.received.size)
    }

    @Test
    fun emptyList() = runBlocking {
        val g = Glossary(emptyList<GlossaryTerm>())
        val fe = FakeEngine()
        val gt = GlossaryTranslator(fe, g)
        assertEquals(0, gt.translateBatch(emptyList<String>()).size)
    }
}
