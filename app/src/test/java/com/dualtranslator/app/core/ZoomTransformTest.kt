package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomTransformTest {

    @Test
    fun zoomClampsBetweenMinAndMaxScale() {
        val zoom = ZoomTransform()
        zoom.setBounds(viewW = 1000f, viewH = 2000f, contentW = 1000f, contentH = 2000f)

        zoom.zoomBy(10f, focusX = 500f, focusY = 1000f)
        assertEquals(4f, zoom.scale, 1e-4f)

        zoom.zoomBy(0.1f, focusX = 500f, focusY = 1000f)
        assertEquals(1f, zoom.scale, 1e-4f)

        val fresh = ZoomTransform()
        fresh.setBounds(viewW = 1000f, viewH = 2000f, contentW = 1000f, contentH = 2000f)
        fresh.zoomBy(0.1f, focusX = 200f, focusY = 300f)
        assertEquals(1f, fresh.scale, 1e-4f)
    }

    @Test
    fun zoomPreservesContentPointUnderFocusWhenNotClamped() {
        val zoom = ZoomTransform()
        zoom.setBounds(viewW = 1000f, viewH = 2000f, contentW = 1000f, contentH = 2000f)

        val focusX1 = 350f
        val focusY1 = 720f
        val beforeCx1 = (focusX1 - zoom.tx) / zoom.scale
        val beforeCy1 = (focusY1 - zoom.ty) / zoom.scale

        zoom.zoomBy(2.4f, focusX = focusX1, focusY = focusY1)

        val afterCx1 = (focusX1 - zoom.tx) / zoom.scale
        val afterCy1 = (focusY1 - zoom.ty) / zoom.scale
        assertEquals(beforeCx1, afterCx1, 1e-3f)
        assertEquals(beforeCy1, afterCy1, 1e-3f)

        zoom.panBy(dx = -40f, dy = 60f)
        val focusX2 = 420f
        val focusY2 = 900f
        val beforeCx2 = (focusX2 - zoom.tx) / zoom.scale
        val beforeCy2 = (focusY2 - zoom.ty) / zoom.scale

        zoom.zoomBy(1.3f, focusX = focusX2, focusY = focusY2)

        val afterCx2 = (focusX2 - zoom.tx) / zoom.scale
        val afterCy2 = (focusY2 - zoom.ty) / zoom.scale
        assertEquals(beforeCx2, afterCx2, 1e-3f)
        assertEquals(beforeCy2, afterCy2, 1e-3f)
    }

    @Test
    fun panKeepsEnlargedAxisCoveringViewAndSmallerAxisCentered() {
        val zoom = ZoomTransform()
        // X축은 2배 확대 뒤에도 800 < 1000(뷰보다 작음), Y축은 4000 > 2000(뷰보다 큼)
        zoom.setBounds(viewW = 1000f, viewH = 2000f, contentW = 400f, contentH = 2000f)
        zoom.zoomBy(2f, focusX = 500f, focusY = 1000f)

        val pans = listOf(
            5000f to 5000f,
            -9000f to -9000f,
            250f to -300f,
            -120f to 450f,
        )
        for ((dx, dy) in pans) {
            zoom.panBy(dx, dy)
            val scaledW = 400f * zoom.scale
            val scaledH = 2000f * zoom.scale
            assertEquals((1000f - scaledW) / 2f, zoom.tx, 1e-3f)
            assertTrue("Top edge must be <= 0, got ${zoom.ty}", zoom.ty <= 1e-3f)
            assertTrue(
                "Bottom edge must cover viewH, got ${zoom.ty + scaledH}",
                zoom.ty + scaledH >= 2000f - 1e-3f,
            )
        }

        // 두 축 모두 뷰보다 큰 경우 어떤 pan 뒤에도 두 축 모두 뷰를 덮어야 한다.
        val both = ZoomTransform()
        both.setBounds(viewW = 1000f, viewH = 2000f, contentW = 900f, contentH = 2000f)
        both.zoomBy(3f, focusX = 500f, focusY = 1000f)
        for ((dx, dy) in pans) {
            both.panBy(dx, dy)
            val scaledW = 900f * both.scale
            val scaledH = 2000f * both.scale
            assertTrue(both.tx <= 1e-3f)
            assertTrue(both.tx + scaledW >= 1000f - 1e-3f)
            assertTrue(both.ty <= 1e-3f)
            assertTrue(both.ty + scaledH >= 2000f - 1e-3f)
        }
    }

    @Test
    fun resetRestoresUnitScaleAndCenteredPosition() {
        val zoom = ZoomTransform()
        zoom.setBounds(viewW = 1000f, viewH = 2000f, contentW = 800f, contentH = 2000f)
        zoom.zoomBy(3.2f, focusX = 250f, focusY = 600f)
        zoom.panBy(dx = -300f, dy = -400f)

        zoom.reset()

        assertEquals(1f, zoom.scale, 1e-4f)
        assertEquals(100f, zoom.tx, 1e-3f)
        assertEquals(0f, zoom.ty, 1e-3f)
    }
}
