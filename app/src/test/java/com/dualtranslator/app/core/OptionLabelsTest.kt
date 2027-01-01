package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OptionLabelsTest {

    @Test
    fun fixedLabelsMatchSpecTable() {
        val labels = OptionLabels.labels
        assertEquals("색상", labels["颜色"])
        assertEquals("색상 분류", labels["颜色分类"])
        assertEquals("사이즈", labels["尺码"])
        assertEquals("크기", labels["尺寸"])
        assertEquals("신발 사이즈", labels["鞋码"])
        assertEquals("세트 1", labels["套餐一"])
        assertEquals("세트 2", labels["套餐二"])
        assertEquals("세트 구성", labels["套装含"])
        assertEquals("피부 타입", labels["适用面部"])
        assertEquals("피부 타입", labels["适合肤质"])
        assertEquals("소비 전력", labels["功率"])
        assertEquals("배터리 지속시간", labels["续航"])
        assertEquals("충전 시간", labels["充电时间"])
        assertEquals("발송 시간", labels["发货时间"])
        assertEquals("넥 라인", labels["领型"])
        assertEquals("허리 라인", labels["腰型"])
        assertEquals("연령", labels["年龄"])
        assertFalse(labels.containsKey("注意"))
        assertFalse(labels.containsKey("颜色分类X"))
    }
}
