package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GlossaryTermsTest {
    private val json = File("src/main/assets/taobao_glossary.json").readText()
    private val glossary = Glossary.fromJson(json)
    private val byZh = glossary.terms.associateBy { it.zh }

    private val tableTerms = mapOf(
    "藏青" to "네이비",
    "卡其" to "카키",
    "燕麦色" to "오트밀",
    "奶白" to "크림 화이트",
    "军绿" to "카키 그린",
    "墨绿" to "다크 그린",
    "酒红" to "와인",
    "裸色" to "누드톤",
    "藕粉" to "연근가루",
    "豆沙色" to "팥죽색",
    "牛油果绿" to "아보카도 그린",
    "克莱因蓝" to "클라인 블루",
    "碳灰" to "차콜",
    "渐变色" to "그라데이션",
    "撞色" to "배색",
    "双色" to "투톤",
    "拼色" to "컬러 블록",
    "微喇" to "세미 부츠컷",
    "阔腿裤" to "와이드 팬츠",
    "小脚裤" to "슬림 팬츠",
    "束脚裤" to "조거 팬츠",
    "九分裤" to "9부 바지",
    "七分袖" to "7부 소매",
    "圆领" to "라운드넥",
    "V领" to "브이넥",
    "高领" to "하이넥",
    "半高领" to "반하이넥",
    "方领" to "스퀘어넥",
    "翻领" to "카라넥",
    "套头" to "풀오버",
    "高腰" to "하이웨이스트",
    "低腰" to "로우웨이스트",
    "收腰" to "허리 라인",
    "百褶" to "플리츠",
    "常规款" to "기본형",
    "廓形" to "오버핏",
    "短款" to "숏 기장",
    "中长款" to "미디 기장",
    "长款" to "롱 기장",
    "加长款" to "롱 기장",
    "泡泡袖" to "퍼프 소매",
    "落肩" to "드롭숄더",
    "磨毛" to "기모 가공",
    "做旧" to "빈티지 가공",
    "水洗" to "워싱",
    "破洞" to "찢어진 디자인",
    "弹力" to "신축성",
    "冰丝" to "아이스 실크",
    "莫代尔" to "모달",
    "亚麻" to "리넨",
    "灯芯绒" to "코듀로이",
    "头层牛皮" to "통가죽",
    "PU皮" to "PU 가죽",
    "运动跑鞋" to "러닝화",
    "跑鞋" to "러닝화",
    "老爹鞋" to "어글리 슈즈",
    "板鞋" to "스니커즈",
    "乐福鞋" to "로퍼",
    "厚底" to "통굽",
    "增高" to "키높이",
    "缓冲" to "쿠션",
    "减震" to "충격 흡수",
    "防泼水" to "생활 방수",
    "抗皱" to "구김 방지",
    "免烫" to "다림질 불필요",
    "静音" to "저소음",
    "降噪" to "노이즈 캔슬링",
    "雾化" to "분무",
    "续航" to "배터리 지속시간",
    "磁吸" to "자석 부착",
    "折叠" to "접이식",
    "便携" to "휴대용",
    "恒温" to "항온",
    "感应" to "센서 감지",
    "触控" to "터치",
    "定时" to "타이머",
    "浅焙" to "약배전",
    "中焙" to "중배전",
    "深焙" to "강배전",
    "挂耳" to "드립백",
    "冻干" to "동결건조",
    "低糖" to "저당",
    "零添加" to "무첨가",
    "即食" to "즉석식품",
    "临期" to "유통기한 임박",
    "干性" to "건성",
    "油性" to "지성",
    "混合性" to "복합성",
    "敏感肌" to "민감성 피부",
    "控油" to "유분 조절",
    "提亮" to "톤업",
    "显色" to "발색",
    "水润" to "촉촉함",
    "无油" to "오일프리",
    "卸妆" to "클렌징",
    "眼影" to "아이섀도",
    "沥水架" to "물빠짐 선반",
    "抽屉式" to "서랍식",
    "免打孔" to "타공 불필요",
    "可水洗" to "물세탁 가능",
    "免送" to "무료배송",
    "同款" to "같은 상품",
    "断码" to "일부 사이즈 품절",
    "加大码" to "빅사이즈",
    "正码" to "정사이즈",
    "偏大" to "크게 나옴",
    "偏小" to "작게 나옴",
    "单人" to "1인용",
    "双人" to "2인용",
    "情侣" to "커플",
    "韩版" to "한국 스타일",
    "日系" to "일본 스타일",
    "新中式" to "신중국풍",
    "轻奢" to "준명품풍",
    "高级感" to "고급스러움",
    "显白" to "얼굴이 환해 보임",
    "遮肉" to "체형 커버",
    "小众" to "흔치 않은 디자인"
    )

    private val overlapBlockers = mapOf(
    "油性笔" to "유성펜",
    "干性油" to "건성 오일",
    "水洗标" to "세탁 라벨",
    "感应灯" to "센서등",
    "单人床" to "1인용 침대",
    "定时器" to "자동 타이머",
    "套头衫" to "풀오버",
    "高腰裤" to "하이웨이스트 팬츠",
    "低腰裤" to "로우웨이스트 팬츠",
    "可折叠" to "접이식"
    )

    private val f44Adds = mapOf(
    "挂耳耳机" to "귀걸이형 이어폰",
    "挂耳式" to "귀걸이형",
    "挂耳式耳机" to "귀걸이형 이어폰",
    "坚果藕粉" to "견과류 연근가루",
    "桂花藕粉" to "계화 연근가루",
    "藕粉色" to "인디핑크",
    "无油烟" to "연기 없는",
    "亚麻籽" to "아마씨",
    "亚麻籽油" to "아마씨유",
    "油性马克笔" to "유성 마커펜",
    "油性漆" to "유성 페인트",
    "油性记号笔" to "유성 마커펜",
    "微喇叭裤" to "세미 부츠컷 바지",
    "微喇裤" to "세미 부츠컷 바지",
    "水洗拖把" to "물세탁 대걸레",
    "水洗棉" to "워싱 면"
    )

    private val reviewBlockers = mapOf(
    "感应水龙头" to "센서 수전",
    "感应垃圾桶" to "센서 쓰레기통",
    "便携式" to "휴대용",
    "破洞牛仔裤" to "찢어진 청바지",
    "增高鞋垫" to "키높이 깔창",
    "油性头发" to "지성 모발",
    "恒温杯" to "항온 텀블러",
    "磁吸灯" to "자석 조명",
    "明星同款" to "연예인 같은 상품",
    "长款钱包" to "장지갑",
    "短款钱包" to "소지갑",
    "高领毛衣" to "하이넥 스웨터",
    "即食燕窝" to "즉석 제비집"
    )

    private val addedTerms = tableTerms + overlapBlockers + f44Adds + reviewBlockers

    private val expectedWrong = mapOf(
        "缓冲" to listOf("버퍼"),
        "静音" to listOf("음소거"),
        "敏感肌" to listOf("민감한 근육"),
        "藏青" to listOf("티베트 블루"),
        "牛油果绿" to emptyList<String>(),
    )

    private val originalZh: List<String> = listOf(
    "包邮", "拍下", "券后", "现货", "预售", "均码", "运费险", "满减",
    "官方立减", "定金", "尾款", "七天无理由", "领券", "已售", "好评", "尺码",
    "购物车", "立即购买", "店铺", "收藏", "正品", "发货地", "库存", "颜色分类",
    "退款", "客服", "旗舰店", "优惠", "退货", "换货", "包退", "赠品",
    "秒杀", "拼团", "到手价", "直播", "优惠券", "新品", "热卖", "包换",
    "运费", "加入购物车", "发货", "加厚", "新款", "宽松", "性价比很高", "性价比高",
    "性价比", "小一码", "大一码", "已经推荐给朋友了", "黑色", "白色", "米白色", "米色",
    "红色", "蓝色", "灰色", "粉色", "绿色", "黄色", "紫色", "棕色",
    "咖啡色", "卡其色", "杏色", "藏青色", "驼色", "秋冬", "春夏", "保暖",
    "毛衣", "针织衫", "外套", "卫衣", "连衣裙", "牛仔裤", "慵懒风", "休闲",
    "女士", "男士", "儿童", "透气", "跑步鞋", "运动鞋", "小白鞋", "登山鞋",
    "魔术贴", "百搭", "舒适", "轻便", "防滑", "防水", "耐磨", "户外",
    "商品评价", "差评", "规格", "加购", "确认收货", "参数", "详情", "关注",
    "新人专享权益", "新人红包", "新人攻略", "新人", "红包", "限时有效", "待解锁", "去使用",
    "神店榜", "神店", "淘金币", "免费短剧", "发帖有奖", "有好货", "支付支持", "推荐",
    "清单", "穿搭", "潮玩", "补贴后", "人付款", "人收货", "我的淘宝", "消息",
    "首页", "官方旗舰店", "全新升级版", "显卡", "显存", "水冷", "机箱", "支架",
    "原装正品", "机房下架", "产品尺寸", "型号", "毛重", "英伟达", "百亿补贴", "回头客",
    "综合", "销量", "筛选", "猜你喜欢", "搜索", "无尘", "免驱动", "免拆分",
    "全场包邮", "质保一年", "质保", "拆机散片", "拆机", "非常不满意", "非常满意", "满¥199包邮",
    "优惠活动", "限时优惠", "新人礼包", "新人专享价", "专享价", "补贴价", "直降", "降价",
    "打折", "折扣", "清仓", "尾货", "包邮券", "金币抵扣", "积分抵扣", "已发货",
    "待发货", "待收货", "已收货", "自动确认收货", "延长收货", "退款中", "退款成功", "退货退款",
    "仅退款", "补发", "漏发", "少发", "错发", "偏远地区", "运费模板", "售后",
    "售后服务", "在线客服", "商品详情", "图文详情", "规格参数", "包装清单", "售后保障", "正品保障",
    "销量排序", "价格排序", "综合排序", "默认排序", "品牌筛选", "只看有货", "处理器", "内存",
    "硬盘", "固态硬盘", "机械硬盘", "主板", "电源", "散热器", "风扇", "显示器",
    "键盘", "鼠标", "耳机", "音响", "充电器", "数据线", "快充", "电池",
    "屏幕", "摄像头", "闪光灯", "指纹识别", "面部识别", "蓝牙", "电池容量", "充电功率",
    "防抖", "光学变焦", "长焦", "广角", "微距", "纯棉", "涤纶", "锦纶",
    "氨纶", "羊毛", "羊绒", "羽绒服", "羽绒", "棉服", "衬衫", "短袖",
    "长袖", "连帽", "修身", "显瘦", "大码", "小码", "加绒", "薄款",
    "厚款", "夏季", "冬季", "四季", "吸汗", "速干", "运动裤", "瑜伽裤",
    "打底裤", "牛仔布", "法兰绒", "雪纺", "蕾丝", "拼接", "印花", "纯色",
    "条纹", "格子", "碎花", "收纳盒", "收纳箱", "置物架", "衣架", "晾衣架",
    "垃圾桶", "扫帚", "拖把", "水杯", "保温杯", "餐具", "锅具", "炒锅",
    "电饭煲", "空气炸锅", "洗发水", "沐浴露", "洗面奶", "面霜", "精华液", "防晒霜",
    "口红", "粉底液", "卸妆水", "洗手液", "牙膏", "牙刷", "毛巾", "浴巾",
    "纸巾", "湿巾", "苹果", "套装", "大米", "面粉", "食用油", "酱油",
    "白糖", "红糖", "辣椒", "生姜", "大蒜", "洋葱", "土豆", "西红柿",
    "黄瓜", "胡萝卜", "鸡蛋", "牛奶", "酸奶", "奶粉", "咖啡豆", "茶叶",
    "蜂蜜", "坚果", "瓜子", "花生", "核桃", "红枣", "枸杞", "燕窝",
    "海参", "鲍鱼", "虾仁", "螃蟹", "海鲜", "牛肉", "羊肉", "猪肉",
    "鸡胸肉", "扩展卡", "扩展系列", "防寒", "轻暖", "用户调研", "用户谓研", "工作模式",
    "模式一", "模式二", "模式三", "主频", "睿频", "线程", "功耗", "插槽",
    "播槽", "硅脂", "首单", "直邮", "大牌", "机架式", "支持主流平台", "高带宽",
    "高扩展", "核心", "棒球帽", "双肩包", "大容量", "运动手表", "心率监测", "防晒",
    "帽子", "围巾", "高跟鞋", "凉鞋", "球鞋", "皮鞋", "雨伞", "风衣",
    "大衣", "夹克", "裤子", "短裤", "裙子", "显高", "袖长", "肩宽",
    "腰线", "手链", "耳环", "戒指", "腰带", "拖鞋", "袜子", "内存条",
    "电源适配器", "充电宝", "手机壳", "屏幕保护膜", "散热风扇", "机箱风扇", "转接头", "延长线",
    "插线板", "插座", "灯泡", "台灯", "散热", "收纳", "收纳柜", "花瓶",
    "除湿剂", "防霉", "防潮", "防紫外线", "环保", "可回收", "一次性", "购物袋",
    "环保袋", "扫地机器人", "吸尘器", "吹风机", "电水壶", "高压锅", "砧板", "保鲜膜",
    "保鲜盒", "垃圾袋", "洗衣液", "柔顺剂", "爽身粉", "剃须刀", "电动牙刷", "牙线",
    "指甲刀", "纱布", "创可贴", "体温计", "血压计", "放大镜", "次日达", "配送",
    "发货时间", "预计送达", "物流", "快递", "签收", "拒收", "保修", "故障",
    "维修", "退款条件", "爆款", "热销", "畅销", "人气", "限时", "免费",
    "立减", "签到", "积分", "网红", "销量排行", "家电", "护目镜", "手套",
    "雨衣", "钱包", "眼镜", "墨镜", "项链"
    )

    private val originalSamples = listOf(
        "包邮" to "무료배송",
        "已售" to "판매량",
        "七天无理由" to "7일무조건반품",
        "藏青色" to "네이비",
        "卡其色" to "카키",
        "卸妆水" to "메이크업 리무버",
        "大码" to "빅사이즈",
        "打折" to "할인",
        "折扣" to "할인율",
        "项链" to "목걸이"
    )

    private val overlapCases = listOf(
        "油性笔" to listOf("T:유성펜"),
        "油性" to listOf("T:지성"),
        "干性油" to listOf("T:건성 오일"),
        "干性" to listOf("T:건성"),
        "水洗标" to listOf("T:세탁 라벨"),
        "可水洗" to listOf("T:물세탁 가능"),
        "水洗" to listOf("T:워싱"),
        "感应灯" to listOf("T:센서등"),
        "感应" to listOf("T:센서 감지"),
        "可折叠" to listOf("T:접이식"),
        "折叠" to listOf("T:접이식"),
        "单人床" to listOf("T:1인용 침대"),
        "单人" to listOf("T:1인용"),
        "定时器" to listOf("T:자동 타이머"),
        "定时" to listOf("T:타이머"),
        "板鞋" to listOf("T:스니커즈"),
        "高腰" to listOf("T:하이웨이스트"),
        "高腰裤" to listOf("T:하이웨이스트 팬츠"),
        "低腰" to listOf("T:로우웨이스트"),
        "低腰裤" to listOf("T:로우웨이스트 팬츠"),
        "套头" to listOf("T:풀오버"),
        "套头衫" to listOf("T:풀오버"),
        "中长款" to listOf("T:미디 기장"),
        "长款" to listOf("T:롱 기장"),
        "加长款" to listOf("T:롱 기장"),
        "偏大" to listOf("T:크게 나옴"),
        "偏小" to listOf("T:작게 나옴"),
        // 추가 용어
        "挂耳耳机" to listOf("T:귀걸이형 이어폰"),
        "挂耳式" to listOf("T:귀걸이형"),
        "挂耳式耳机" to listOf("T:귀걸이형 이어폰"),
        "坚果藕粉" to listOf("T:견과류 연근가루"),
        "桂花藕粉" to listOf("T:계화 연근가루"),
        "藕粉色" to listOf("T:인디핑크"),
        "无油烟" to listOf("T:연기 없는"),
        "亚麻籽" to listOf("T:아마씨"),
        "亚麻籽油" to listOf("T:아마씨유"),
        "油性马克笔" to listOf("T:유성 마커펜"),
        "油性漆" to listOf("T:유성 페인트"),
        "油性记号笔" to listOf("T:유성 마커펜"),
        "微喇叭裤" to listOf("T:세미 부츠컷 바지"),
        "微喇裤" to listOf("T:세미 부츠컷 바지"),
        "水洗拖把" to listOf("T:물세탁 대걸레"),
        "水洗棉" to listOf("T:워싱 면"),
        // 고친 용어
        "藕粉" to listOf("T:연근가루"),
        // 겹침 막이
        "感应水龙头" to listOf("T:센서 수전"),
        "感应垃圾桶" to listOf("T:센서 쓰레기통"),
        "便携式" to listOf("T:휴대용"),
        "破洞牛仔裤" to listOf("T:찢어진 청바지"),
        "增高鞋垫" to listOf("T:키높이 깔창"),
        "油性头发" to listOf("T:지성 모발"),
        "恒温杯" to listOf("T:항온 텀블러"),
        "磁吸灯" to listOf("T:자석 조명"),
        "明星同款" to listOf("T:연예인 같은 상품"),
        "长款钱包" to listOf("T:장지갑"),
        "短款钱包" to listOf("T:소지갑"),
        "高领毛衣" to listOf("T:하이넥 스웨터"),
        "即食燕窝" to listOf("T:즉석 제비집"),
        // 단독 용어
        "双人" to listOf("T:2인용"),
        "弹力" to listOf("T:신축성"),
        "破洞" to listOf("T:찢어진 디자인"),
        "增高" to listOf("T:키높이"),
        "缓冲" to listOf("T:쿠션"),
        "恒温" to listOf("T:항온"),
        "磁吸" to listOf("T:자석 부착"),
        "同款" to listOf("T:같은 상품"),
        "短款" to listOf("T:숏 기장"),
        "即食" to listOf("T:즉석식품"),
        "高领" to listOf("T:하이넥"),
        "便携" to listOf("T:휴대용")
    )

    private val reviewSplitCases = listOf(
        // 手套头는 실제 상품어가 아니라 기존 手套(장갑) 용어가 먼저 잡힌다.
        "手套头" to listOf("T:장갑", "R:头"),
        "折叠床" to listOf("T:접이식", "R:床"),
        "折叠伞" to listOf("T:접이식", "R:伞"),
        "折叠桌" to listOf("T:접이식", "R:桌"),
        "单人沙发" to listOf("T:1인용", "R:沙发"),
        "双人床" to listOf("T:2인용", "R:床"),
        "定时插座" to listOf("T:타이머", "T:콘센트"),
        "弹力绳" to listOf("T:신축성", "R:绳"),
        "弹力带" to listOf("T:신축성", "R:带"),
        "缓冲垫" to listOf("T:쿠션", "R:垫"),
        "干性皮肤" to listOf("T:건성", "R:皮肤"),
        "油性皮肤" to listOf("T:지성", "R:皮肤")
    )

    private fun render(segs: List<Segment>): List<String> =
        segs.map { seg ->
            when (seg) {
                is Segment.Term -> "T:${seg.ko}"
                is Segment.Raw -> "R:${seg.text}"
            }
        }

    @Test
    fun noDuplicateZh() {
        assertEquals(glossary.terms.size, glossary.terms.map { it.zh }.toSet().size)
    }

    @Test
    fun noEmptyKo() {
        glossary.terms.forEach { term ->
            assertTrue("빈 ko: ${term.zh}", term.ko.isNotBlank())
        }
    }

    @Test
    fun koHasNoHanzi() {
        val hanzi = Regex("[\\u4e00-\\u9fff]")
        assertTrue("한자 정규식 자체 확인", hanzi.containsMatchIn("衣"))
        glossary.terms.forEach { term ->
            assertTrue("한자 포함 ko: ${term.zh} -> ${term.ko}", !hanzi.containsMatchIn(term.ko))
        }
    }

    @Test
    fun allNewTermsPresentWithoutDomain() {
        addedTerms.forEach { (zh, ko) ->
            val term = requireNotNull(byZh[zh]) { "새 용어 없음: $zh" }
            assertEquals("$zh 번역", ko, term.ko)
            assertNull("$zh domain 금지", term.domain)
        }
    }

    @Test
    fun wrongListsAreOnlyTheSpecifiedOnes() {
        addedTerms.forEach { (zh, _) ->
            val expected = expectedWrong[zh] ?: emptyList<String>()
            assertEquals("$zh wrong", expected, byZh.getValue(zh).wrong)
        }
    }

    @Test
    fun overlapWordsSegmentAsOneTerm() {
        overlapCases.forEach { (input, expected) ->
            assertEquals(
                "segment($input)",
                expected,
                render(glossary.segment(input)),
            )
        }
    }

    @Test
    fun reviewShortTermsStaySplitWhenNatural() {
        reviewSplitCases.forEach { (input, expected) ->
            assertEquals(
                "segment($input)",
                expected,
                render(glossary.segment(input)),
            )
        }
    }

    @Test
    fun existing477Remain() {
        assertEquals(477, originalZh.size)
        originalZh.forEach { zh ->
            assertTrue("기존 용어 없음: $zh", byZh.containsKey(zh))
        }
        assertEquals(477, glossary.terms.count { it.zh in originalZh })
        originalSamples.forEach { (zh, ko) ->
            assertEquals("$zh 기존 값", ko, byZh.getValue(zh).ko)
        }
        assertEquals(477 + addedTerms.size, glossary.terms.size)
    }
}