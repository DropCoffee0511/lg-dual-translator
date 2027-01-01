package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingButtonPositionTest {

    @Test
    fun defaultFractionPlacesButtonAtBottomRightWithMargin() {
        // 1080x2340 화면, 64dp(216px) 버튼, 16dp(54px) 여백
        val pos = FloatingButtonPosition.fromFraction(
            fractionX = FloatingButtonPosition.DEFAULT_X_FRACTION,
            fractionY = FloatingButtonPosition.DEFAULT_Y_FRACTION,
            containerWidth = 1080,
            containerHeight = 2340,
            buttonWidth = 216,
            buttonHeight = 216,
            margin = 54,
        )
        assertEquals(1080f - 216f - 54f, pos.x, 0.01f)
        assertEquals(2340f - 216f - 54f, pos.y, 0.01f)
    }

    @Test
    fun clampPreventsButtonFromLeavingScreenEdges() {
        val topLeft = FloatingButtonPosition.clamp(
            x = -300f,
            y = -150f,
            containerWidth = 1080,
            containerHeight = 2340,
            buttonWidth = 216,
            buttonHeight = 216,
            margin = 54,
        )
        assertEquals(54f, topLeft.x, 0.01f)
        assertEquals(54f, topLeft.y, 0.01f)

        val bottomRight = FloatingButtonPosition.clamp(
            x = 5000f,
            y = 9000f,
            containerWidth = 1080,
            containerHeight = 2340,
            buttonWidth = 216,
            buttonHeight = 216,
            margin = 54,
        )
        assertEquals(810f, bottomRight.x, 0.01f)
        assertEquals(2070f, bottomRight.y, 0.01f)
    }

    @Test
    fun roundTripsDraggedPositionThroughNormalizedFractionAcrossResize() {
        val fraction = FloatingButtonPosition.toFraction(
            x = 243f,
            y = 1062f,
            containerWidth = 1080,
            containerHeight = 2340,
            buttonWidth = 216,
            buttonHeight = 216,
            margin = 54,
        )
        assertEquals(0.25f, fraction.x, 0.001f)
        assertEquals(0.50f, fraction.y, 0.001f)

        val restored = FloatingButtonPosition.fromFraction(
            fractionX = fraction.x,
            fractionY = fraction.y,
            containerWidth = 1080,
            containerHeight = 2340,
            buttonWidth = 216,
            buttonHeight = 216,
            margin = 54,
        )
        assertEquals(243f, restored.x, 0.05f)
        assertEquals(1062f, restored.y, 0.05f)

        // 화면 크기가 바뀌어도 비율을 유지해 화면 안에 복원한다.
        val resized = FloatingButtonPosition.fromFraction(
            fractionX = fraction.x,
            fractionY = fraction.y,
            containerWidth = 2340,
            containerHeight = 1080,
            buttonWidth = 216,
            buttonHeight = 216,
            margin = 54,
        )
        assertTrue(resized.x >= 54f && resized.x <= 2340f - 216f - 54f)
        assertTrue(resized.y >= 54f && resized.y <= 1080f - 216f - 54f)
    }

    @Test
    fun handlesInvalidFractionsAndTinyContainersSafely() {
        val sanitized = FloatingButtonPosition.fromFraction(
            fractionX = Float.NaN,
            fractionY = -2f,
            containerWidth = 1080,
            containerHeight = 2340,
            buttonWidth = 216,
            buttonHeight = 216,
            margin = 54,
        )
        assertEquals(810f, sanitized.x, 0.01f)
        assertEquals(54f, sanitized.y, 0.01f)

        val tiny = FloatingButtonPosition.clamp(
            x = 999f,
            y = -999f,
            containerWidth = 240,
            containerHeight = 240,
            buttonWidth = 216,
            buttonHeight = 216,
            margin = 54,
        )
        assertTrue(tiny.x >= 0f && tiny.x + 216f <= 240f)
        assertTrue(tiny.y >= 0f && tiny.y + 216f <= 240f)
    }
}
