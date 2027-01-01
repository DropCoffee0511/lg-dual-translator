package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GlossaryTest {
    @Test
    fun fromJsonLoadsAtLeast40UniqueRequired() {
        val json = File("src/main/assets/taobao_glossary.json").readText()
        val g = Glossary.fromJson(json)
        assertTrue(g.terms.size >= 300)
        assertEquals(g.terms.map { it.zh }.toSet().size, g.terms.size)
        val required = mapOf("包邮" to "무료배송","拍下" to "주문하기","券后" to "쿠폰적용가","现货" to "즉시발송","预售" to "예약판매","均码" to "프리사이즈","运费险" to "반품보험","满减" to "금액대별할인","官方立减" to "공식즉시할인","定金" to "예약금","尾款" to "잔금","七天无理由" to "7일무조건반품","领券" to "쿠폰받기","已售" to "판매량","好评" to "호평","尺码" to "사이즈")
        for ((z,k) in required) assertEquals(k, g.terms.first { it.zh == z }.ko)
    }

    @Test
    fun segmentLongestFirst() {
        val g = Glossary(listOf(GlossaryTerm("七天无理由","7일무조건반품",emptyList()), GlossaryTerm("理由","이유",emptyList())))
        val segs = g.segment("七天无理由退货")
        assertEquals("Term(ko=7일무조건반품)", segs[0].toString())
        assertEquals("Raw(text=退货)", segs[1].toString())
    }

    @Test
    fun fromJsonReadsOptionalRewriteAndDefaultsToNull() {
        val without = Glossary.fromJson("""{"terms":[{"zh":"包邮","ko":"무료배송","wrong":[]}]}""")
        assertEquals(null, without.terms[0].rewrite)

        val with = Glossary.fromJson("""{"terms":[{"zh":"性价比很高","ko":"가성비가 좋음","wrong":[],"rewrite":"很划算"}]}""")
        assertEquals("很划算", with.terms[0].rewrite)
    }

    @Test
    fun prepareForEngineAppliesLongestRewriteFirst() {
        val g = Glossary(
            listOf(
                GlossaryTerm("性价比高", "가성비 좋음", emptyList(), rewrite = "很划算"),
                GlossaryTerm("性价比很高", "가성비가 좋음", emptyList(), rewrite = "很划算"),
            )
        )
        assertEquals("很划算不错", g.prepareForEngine("性价比很高不错"))
    }

    @Test
    fun prepareForEngineConvertsYenPriceToYuanNotation() {
        val g = Glossary(emptyList())
        assertEquals("99.5元", g.prepareForEngine("¥99.5"))
        assertEquals("花了99.5元买的", g.prepareForEngine("花了¥99.5买的"))
        assertEquals("1,299.00元", g.prepareForEngine("￥1,299.00"))
        assertEquals("1.2万元", g.prepareForEngine("¥1.2万"))
    }

    @Test
    fun assetContainsAddedTermsWithoutReplacingExistingOnes() {
        val json = File("src/main/assets/taobao_glossary.json").readText()
        val g = Glossary.fromJson(json)
        val byZh = g.terms.associateBy { it.zh }

        assertEquals("가성비가 좋음", byZh.getValue("性价比很高").ko)
        assertEquals("很划算", byZh.getValue("性价比很高").rewrite)
        assertEquals("가성비 좋음", byZh.getValue("性价比高").ko)
        assertEquals("很划算", byZh.getValue("性价比高").rewrite)
        assertEquals("가성비", byZh.getValue("性价比").ko)
        assertEquals("한 치수 작은 것", byZh.getValue("小一码").ko)
        assertEquals(listOf("작은 코드", "소규모 코드"), byZh.getValue("小一码").wrong)
        assertEquals("한 치수 큰 것", byZh.getValue("大一码").ko)
        assertEquals(listOf("큰 코드"), byZh.getValue("大一码").wrong)
        assertEquals("친구에게도 추천했어요", byZh.getValue("已经推荐给朋友了").ko)

        assertEquals(listOf("화물 보험", "운임 보험"), byZh.getValue("运费险").wrong)
        assertEquals("호평", byZh.getValue("好评").ko)
        assertEquals("색상 분류", byZh.getValue("颜色分类").ko)
        assertEquals("매장", byZh.getValue("店铺").ko)
        assertEquals("고객센터", byZh.getValue("客服").ko)

        val colors = mapOf(
            "黑色" to "블랙", "白色" to "화이트", "米白色" to "아이보리", "米色" to "베이지",
            "红色" to "레드", "蓝色" to "블루", "灰色" to "그레이", "粉色" to "핑크",
            "绿色" to "그린", "黄色" to "옐로", "紫色" to "퍼플", "棕色" to "브라운",
            "咖啡色" to "커피브라운", "卡其色" to "카키", "杏色" to "살구색",
            "藏青色" to "네이비", "驼色" to "카멜",
        )
        for ((zh, ko) in colors) assertEquals("$zh 사전 값", ko, byZh.getValue(zh).ko)

        val clothing = mapOf(
            "秋冬" to "가을·겨울", "春夏" to "봄·여름", "保暖" to "보온", "毛衣" to "스웨터",
            "针织衫" to "니트", "外套" to "아우터", "卫衣" to "맨투맨", "连衣裙" to "원피스",
            "牛仔裤" to "청바지", "慵懒风" to "릴랙스 스타일", "休闲" to "캐주얼",
            "女士" to "여성", "男士" to "남성", "儿童" to "아동", "透气" to "통기성",
            "跑步鞋" to "러닝화", "运动鞋" to "운동화", "小白鞋" to "흰색 스니커즈",
            "登山鞋" to "등산화", "魔术贴" to "벨크로", "百搭" to "어디에나 어울리는",
            "舒适" to "편안한", "轻便" to "가벼운", "防滑" to "미끄럼 방지", "防水" to "방수",
            "耐磨" to "내마모", "户外" to "아웃도어",
        )
        for ((zh, ko) in clothing) assertEquals("$zh 사전 값", ko, byZh.getValue(zh).ko)

        val screen = mapOf(
            "商品评价" to "상품 후기", "差评" to "나쁜 평가", "规格" to "옵션",
            "加购" to "장바구니 담기", "确认收货" to "수령 확인", "参数" to "상품 정보",
            "详情" to "상세 정보", "关注" to "팔로우",
        )
        for ((zh, ko) in screen) assertEquals("$zh 사전 값", ko, byZh.getValue(zh).ko)
    }

    @Test
    fun prepareForEngineExpandsWanNumbersWithCommas() {
        val g = Glossary(emptyList())
        assertEquals("评价12,000条", g.prepareForEngine("评价1.2万条"))
        assertEquals("销量15,000件", g.prepareForEngine("销量1.5万件"))
        assertEquals("15,000毫安充电宝", g.prepareForEngine("1.5万毫安充电宝"))
        assertEquals("100,000+", g.prepareForEngine("10万+"))
        assertEquals("5,000", g.prepareForEngine("0.5万"))
        assertEquals("1,000,000", g.prepareForEngine("100万"))
        assertEquals("12,000,000", g.prepareForEngine("1,200万"))
        assertEquals("12,000", g.prepareForEngine("1.2 万"))
        assertEquals("12,000", g.prepareForEngine("1.2  万"))
        assertEquals("1,000,000件…25,000人", g.prepareForEngine("100万件…2.5万人"))
    }

    @Test
    fun prepareForEngineLeavesNonIntegerWanUnchanged() {
        val g = Glossary(emptyList())
        assertEquals("1.23456万", g.prepareForEngine("1.23456万"))
    }

    @Test
    fun prepareForEngineKeepsPriceWanHandlingUnchanged() {
        val g = Glossary(emptyList())
        assertEquals("1.2万元", g.prepareForEngine("¥1.2万"))
        assertEquals("1.2万元", g.prepareForEngine("¥ 1.2万"))
        assertEquals("花了99.5元买的", g.prepareForEngine("花了¥99.5买的"))
    }

    @Test
    fun prepareForEngineDoesNotExpandRangesOrGuardedPrecedingChars() {
        val g = Glossary(emptyList())
        for (text in listOf("1-2万", "1~2万", "1—2万", "1–2万", "1至2万", "1到2万", "第1.5万名", "a1.5万", ".5万", "1,5万")) {
            assertEquals(text, g.prepareForEngine(text))
        }
    }

    @Test
    fun prepareForEngineDoesNotExpandWanThatStartsAnotherWord() {
        val g = Glossary(emptyList())
        for (word in listOf("万向", "万能", "万圣", "万国", "万象", "万物", "万事", "万宝", "万达", "万科", "万分", "万一", "万花", "万年", "万用", "万斯", "万代", "万里马")) {
            val text = "2" + word + "轮"
            assertEquals(text, g.prepareForEngine(text))
        }
        assertEquals("3万亿", g.prepareForEngine("3万亿"))
        assertEquals("4万向轮", g.prepareForEngine("4万向轮"))
        // 거리인 `4万里`는 풀고, 분수 `3/4万`은 풀지 않는다.
        assertEquals("40,000里", g.prepareForEngine("4万里"))
        assertEquals("3/4万", g.prepareForEngine("3/4万"))
        assertEquals("3/4万件", g.prepareForEngine("3/4万件"))
    }

    @Test
    fun prepareForEngineHandlesEightThousandCharNumbers() {
        val g = Glossary(emptyList())
        val withoutWan = "1" + ",000".repeat(2000)
        assertEquals(withoutWan, g.prepareForEngine(withoutWan))
        assertEquals("10" + ",000".repeat(2001), g.prepareForEngine(withoutWan + "万"))
        // `万`이 있어도 긴 숫자 덩어리는 한 번만 훑어 그 뒤의 작은 만 단위까지 같은 결과로 처리한다.
        assertEquals(withoutWan + " 10,000", g.prepareForEngine(withoutWan + " 1万"))
    }

    @Test
    fun postCorrectAdjustsParticleAtReplacementSite() {
        val cushion = Glossary(listOf(GlossaryTerm("缓冲", "쿠션", listOf("버퍼"))))
        assertEquals("쿠션을", cushion.postCorrect("缓冲", "버퍼를"))
        assertEquals("쿠션이", cushion.postCorrect("缓冲", "버퍼가"))
        assertEquals("쿠션은", cushion.postCorrect("缓冲", "버퍼는"))
        assertEquals("쿠션을", cushion.postCorrect("缓冲", "버퍼을"))
        assertEquals("쿠션과", cushion.postCorrect("缓冲", "버퍼와"))
        assertEquals("쿠션으로", cushion.postCorrect("缓冲", "버퍼로"))
        assertEquals("쿠션으로", cushion.postCorrect("缓冲", "버퍼으로"))
        assertEquals("쿠션을 쿠션이 아닌 쿠션을.", cushion.postCorrect("缓冲", "버퍼를 버퍼가 아닌 버퍼를."))

        val skin = Glossary(listOf(GlossaryTerm("敏感肌", "민감성 피부", listOf("민감한 근육"))))
        assertEquals("민감성 피부는", skin.postCorrect("敏感肌", "민감한 근육은"))
        assertEquals("민감성 피부가", skin.postCorrect("敏感肌", "민감한 근육가"))
        assertEquals("민감성 피부를", skin.postCorrect("敏感肌", "민감한 근육를"))
        assertEquals("민감성 피부와", skin.postCorrect("敏感肌", "민감한 근육와"))
        assertEquals("민감성 피부로", skin.postCorrect("敏感肌", "민감한 근육으로"))

        // ㄹ 받침은 으로가 아니라 로가 된다.
        val model = Glossary(listOf(GlossaryTerm("模型", "모델", listOf("버퍼"))))
        assertEquals("모델을", model.postCorrect("模型", "버퍼를"))
        assertEquals("모델로", model.postCorrect("模型", "버퍼으로"))
        assertEquals("모델로", model.postCorrect("模型", "버퍼로"))
    }

    @Test
    fun postCorrectAdjustsCompoundParticles() {
        val cushion = Glossary(listOf(GlossaryTerm("缓冲", "쿠션", listOf("버퍼"))))
        assertEquals("쿠션으로도", cushion.postCorrect("缓冲", "버퍼으로도"))
        assertEquals("쿠션으로도", cushion.postCorrect("缓冲", "버퍼로도"))
        assertEquals("쿠션으로는", cushion.postCorrect("缓冲", "버퍼으로는"))
        assertEquals("쿠션으로만", cushion.postCorrect("缓冲", "버퍼으로만"))

        val skin = Glossary(listOf(GlossaryTerm("敏感肌", "민감성 피부", listOf("민감한 근육"))))
        assertEquals("민감성 피부로만", skin.postCorrect("敏感肌", "민감한 근육으로만"))
        assertEquals("민감성 피부로는", skin.postCorrect("敏感肌", "민감한 근육로는"))

        val model = Glossary(listOf(GlossaryTerm("模型", "모델", listOf("버퍼"))))
        assertEquals("모델로도", model.postCorrect("模型", "버퍼으로도"))
        assertEquals("모델로는", model.postCorrect("模型", "버퍼로는"))

        // 복합 조사 뒤에 한글이 이어지면 조사가 아니므로 그대로 둔다.
        assertEquals("쿠션로도착", cushion.postCorrect("缓冲", "버퍼로도착"))
    }

    @Test
    fun postCorrectLeavesParticleBeforeHangulAndNonHangulEndingAlone() {
        val cushion = Glossary(listOf(GlossaryTerm("缓冲", "쿠션", listOf("버퍼"))))
        // 조사 다음이 한글이면 조사가 아니므로 그대로 둔다.
        assertEquals("쿠션이지만", cushion.postCorrect("缓冲", "버퍼이지만"))
        assertEquals("쿠션가방", cushion.postCorrect("缓冲", "버퍼가방"))

        val english = Glossary(listOf(GlossaryTerm("缓冲", "cushion", listOf("버퍼"))))
        assertEquals("cushion를", english.postCorrect("缓冲", "버퍼를"))

        // ko가 wrong을 포함해도 한 번만 바뀐 결과가 안정적으로 나온다.
        val containing = Glossary(listOf(GlossaryTerm("缓冲", "버퍼 쿠션", listOf("버퍼"))))
        assertEquals("버퍼 쿠션을", containing.postCorrect("缓冲", "버퍼를"))
    }

    @Test
    fun prepareForEngineExpandsWanInLongInput() {
        val g = Glossary(emptyList())
        val input = "销量1.5万件".repeat(5000)
        assertEquals("销量15,000件".repeat(5000), g.prepareForEngine(input))
    }

    @Test
    fun fromJsonReadsDomainAndHints() {
        val g = Glossary.fromJson(
            """{"terms":[{"zh":"苹果","ko":"사과","wrong":[],"domain":"food"}],""" +
                """"domainHints":{"food":["大米","面粉"]}}"""
        )
        assertEquals("food", g.terms[0].domain)
        assertEquals(listOf("大米", "面粉"), g.domainHints.getValue("food"))
    }

    @Test
    fun domainTermsApplyOnlyWithEnoughEvidence() {
        val g = Glossary(
            terms = listOf(
                GlossaryTerm("苹果", "사과", emptyList(), domain = "food"),
                GlossaryTerm("大米", "쌀", emptyList()),
                GlossaryTerm("面粉", "밀가루", emptyList()),
            ),
            domainHints = mapOf("food" to listOf("大米")),
        )

        assertEquals(emptySet<String>(), g.activeDomains("苹果手机"))
        assertEquals(setOf("food"), g.activeDomains("苹果大米"))
        assertEquals("Raw(text=苹果)", g.segment("苹果", g.activeDomains("苹果手机"))[0].toString())
        assertEquals("Term(ko=사과)", g.segment("苹果", g.activeDomains("苹果大米"))[0].toString())
    }

    @Test
    fun assetContainsDomainTerms() {
        val g = Glossary.fromJson(File("src/main/assets/taobao_glossary.json").readText())
        val byZh = g.terms.associateBy { it.zh }
        assertEquals("사과", byZh.getValue("苹果").ko)
        assertEquals("food", byZh.getValue("苹果").domain)
        assertEquals("electronics", byZh.getValue("内存").domain)
        assertEquals("fashion", byZh.getValue("套装").domain)
        assertTrue(g.domainHints.getValue("electronics").contains("显卡"))
    }

    @Test
    fun postCorrectOnlyWhenSourceContainsZh() {
        val g = Glossary(listOf(GlossaryTerm("券后","쿠폰적용가",listOf("무료 우편"))))
        assertEquals("x", g.postCorrect("abc","x"))
    }

    @Test
    fun newShoppingTermsAreSegmentedAndUnique() {
        val json = File("src/main/assets/taobao_glossary.json").readText()
        val g = Glossary.fromJson(json)
        val byZh = g.terms.associateBy { it.zh }

        val newTerms = listOf(
            "防晒" to "자외선 차단",
            "棒球帽" to "야구 모자",
            "大容量" to "대용량",
            "双肩包" to "백팩",
            "心率监测" to "심박 모니터링",
            "运动手表" to "스포츠 워치",
            "收纳" to "수납",
            "扫地机器人" to "로봇 청소기",
            "充电宝" to "보조 배터리",
            "次日达" to "익일 도착",
            "爆款" to "히트 상품",
            "免费" to "무료",
            "散热风扇" to "냉각 팬",
            "手机壳" to "휴대폰 케이스",
            "保鲜膜" to "비닐 랩",
            "网红" to "SNS 인기",
        )
        for ((zh, ko) in newTerms) {
            assertTrue("새 용어 없음: $zh", byZh.containsKey(zh))
            assertEquals("$zh 번역", ko, byZh.getValue(zh).ko)
        }
        val duplicates = g.terms.map { it.zh }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        assertTrue("중복 zh: $duplicates", duplicates.isEmpty())

        val sample = newTerms.joinToString("，") { it.first }
        val terms = g.segment(sample).filterIsInstance<Segment.Term>()
        assertEquals(newTerms.size, terms.size)
        assertEquals(newTerms.map { it.second }, terms.map { it.ko })

        val already = mapOf(
            "跑步鞋" to "러닝화", "人付款" to "명 구매", "综合" to "종합",
            "销量" to "판매순", "筛选" to "필터",
        )
        for ((zh, ko) in already) assertEquals("$zh 기존 값", ko, byZh.getValue(zh).ko)
    }
}
