package com.dualtranslator.app.ui

import com.dualtranslator.app.core.Box
import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomableOverlayHitTest {

    @Test
    fun insideTapPrefersSmallerTopmostBoxInReverseDrawOrder() {
        // 인덱스 0은 먼저 그려진 큰 박스, 인덱스 1은 나중에 위에 그려진 작은 박스
        val boxes = listOf(
            Box(100, 100, 400, 300),
            Box(150, 140, 240, 190),
        )
        assertEquals(1, ZoomableOverlayView.findTargetItemIndex(boxes, fx = 180f, fy = 160f, maxDistance = 24f))
        assertEquals(0, ZoomableOverlayView.findTargetItemIndex(boxes, fx = 320f, fy = 260f, maxDistance = 24f))
    }

    @Test
    fun outsideTapSelectsNearestBoxWithin8dpAndIgnoresBeyondThreshold() {
        val boxes = listOf(
            Box(100, 100, 200, 130),
            Box(230, 100, 330, 130),
        )
        // 두 박스 사이(x=218): 오른쪽 박스(230)까지 거리 12, 왼쪽 박스(200)까지 거리 18 → 인덱스 1 선택
        assertEquals(1, ZoomableOverlayView.findTargetItemIndex(boxes, fx = 218f, fy = 115f, maxDistance = 24f))
        // 왼쪽 박스 바로 위 20px(허용 24px 이내) → 인덱스 0 선택
        assertEquals(0, ZoomableOverlayView.findTargetItemIndex(boxes, fx = 150f, fy = 80f, maxDistance = 24f))
        // 허용 반경(24px) 밖인 30px 거리 → 선택 안 됨(-1)
        assertEquals(-1, ZoomableOverlayView.findTargetItemIndex(boxes, fx = 150f, fy = 65f, maxDistance = 24f))
    }
}
