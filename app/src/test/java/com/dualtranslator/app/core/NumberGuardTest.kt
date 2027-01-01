package com.dualtranslator.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberGuardTest {

    @Test
    fun acceptsEquivalentUnitRenderings() {
        assertTrue(NumberGuard.isPreserved("价格99元包邮", "가격 99위안 무료배송"))
        assertTrue(NumberGuard.isPreserved("8折促销", "20% 할인 행사"))
        assertTrue(NumberGuard.isPreserved("1.2万人付款", "1.2만 명 구매"))
        assertTrue(NumberGuard.isPreserved("¥99", "¥99"))
        assertTrue(NumberGuard.isPreserved("16GB内存", "16GB 메모리"))
    }

    @Test
    fun acceptsHanNumeralsCorrespondingToArabicNumbers() {
        assertTrue(NumberGuard.isPreserved("七天无理由", "7일 무조건 반품"))
        assertTrue(NumberGuard.isPreserved("包邮", "무료배송"))
    }

    @Test
    fun acceptsFullwidthNumbers() {
        assertTrue(NumberGuard.isPreserved("１６GB", "16GB"))
    }

    @Test
    fun acceptsUnitEquivalencesAndHanNumeralExplanations() {
        assertTrue(NumberGuard.isPreserved("券后¥99", "쿠폰가 99위안"))
        assertTrue(NumberGuard.isPreserved("满300减40", "300위안 이상 40위안 할인"))
        assertTrue(NumberGuard.isPreserved("立减20", "20위안 즉시 할인"))
        assertTrue(NumberGuard.isPreserved("第二件半价", "두 번째 상품 반값"))
        assertTrue(NumberGuard.isPreserved("两件装", "2개 세트"))
        assertTrue(NumberGuard.isPreserved("三星手机", "삼성 휴대폰"))
        assertTrue(NumberGuard.isPreserved("一次性", "일회용"))
        assertTrue(NumberGuard.isPreserved("四季", "사계절"))
        assertTrue(NumberGuard.isPreserved("一般", "일반"))
        assertTrue(NumberGuard.isPreserved("百亿补贴", "100억 보조금"))
        assertTrue(NumberGuard.isPreserved("500克", "500g"))
        assertTrue(NumberGuard.isPreserved("1.8米", "1.8m"))
        assertTrue(NumberGuard.isPreserved("买一送一", "1+1"))
        assertTrue(NumberGuard.isPreserved("7天无理由退货", "7일 무조건 반품"))
        assertTrue(NumberGuard.isPreserved("24小时发货", "24시간 내 발송"))
        assertTrue(NumberGuard.isPreserved("88折", "12% 할인"))
        assertTrue(NumberGuard.isPreserved("8.8折", "12% 할인"))
        assertTrue(NumberGuard.isPreserved("2千克", "2kg"))
        assertTrue(NumberGuard.isPreserved("2公斤", "2킬로그램"))
        assertTrue(NumberGuard.isPreserved("10厘米", "10cm"))
        assertTrue(NumberGuard.isPreserved("5毫米", "5mm"))
        assertTrue(NumberGuard.isPreserved("2升", "2L"))
        assertTrue(NumberGuard.isPreserved("500毫升", "500ml"))
    }

    @Test
    fun rejectsCurrencyChangesJinAsKgAndSwappedDiscountOrder() {
        assertFalse(NumberGuard.isPreserved("券后¥99", "쿠폰가 99원"))
        assertFalse(NumberGuard.isPreserved("¥99", "99달러"))
        assertFalse(NumberGuard.isPreserved("500斤", "500kg"))
        assertFalse(NumberGuard.isPreserved("满300减40", "40위안 할인 300위안 이상"))
    }

    @Test
    fun rejectsChangedMissingOrInventedNumbers() {
        assertFalse(NumberGuard.isPreserved("券后99元", "쿠폰가 9위안"))
        assertFalse(NumberGuard.isPreserved("券后¥99", "쿠폰가 ¥99만"))
        assertFalse(NumberGuard.isPreserved("¥99-199", "¥99-1"))
        assertFalse(NumberGuard.isPreserved("满300减40", "300 이상 4 할인"))
        assertFalse(NumberGuard.isPreserved("16GB", "116GB"))
        assertFalse(NumberGuard.isPreserved("包邮", "무료배송 100개"))
    }
}
