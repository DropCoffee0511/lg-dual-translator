package com.dualtranslator.app.core

import kotlin.math.max
import kotlin.math.min

object FloatingButtonPosition {
    const val DEFAULT_X_FRACTION = 1f
    const val DEFAULT_Y_FRACTION = 1f

    data class Point(val x: Float, val y: Float)
    data class Fraction(val x: Float, val y: Float)

    private fun bounds(containerSize: Int, buttonSize: Int, margin: Int): Pair<Float, Float> {
        val safeContainer = containerSize.coerceAtLeast(0)
        val safeButton = buttonSize.coerceAtLeast(0)
        val safeMargin = margin.coerceAtLeast(0)
        val freeSpace = (safeContainer - safeButton).coerceAtLeast(0)
        if (freeSpace < safeMargin * 2) {
            val centered = freeSpace / 2f
            return centered to centered
        }
        val minPos = safeMargin.toFloat()
        val maxPos = (safeContainer - safeButton - safeMargin).toFloat()
        return minPos to max(minPos, maxPos)
    }

    fun clamp(
        x: Float,
        y: Float,
        containerWidth: Int,
        containerHeight: Int,
        buttonWidth: Int,
        buttonHeight: Int,
        margin: Int,
    ): Point {
        val (minX, maxX) = bounds(containerWidth, buttonWidth, margin)
        val (minY, maxY) = bounds(containerHeight, buttonHeight, margin)
        val safeX = if (x.isFinite()) min(max(x, minX), maxX) else maxX
        val safeY = if (y.isFinite()) min(max(y, minY), maxY) else maxY
        return Point(safeX, safeY)
    }

    fun toFraction(
        x: Float,
        y: Float,
        containerWidth: Int,
        containerHeight: Int,
        buttonWidth: Int,
        buttonHeight: Int,
        margin: Int,
    ): Fraction {
        val (minX, maxX) = bounds(containerWidth, buttonWidth, margin)
        val (minY, maxY) = bounds(containerHeight, buttonHeight, margin)
        val clamped = clamp(x, y, containerWidth, containerHeight, buttonWidth, buttonHeight, margin)
        val spanX = maxX - minX
        val spanY = maxY - minY
        val fx = if (spanX > 0f) ((clamped.x - minX) / spanX).coerceIn(0f, 1f) else DEFAULT_X_FRACTION
        val fy = if (spanY > 0f) ((clamped.y - minY) / spanY).coerceIn(0f, 1f) else DEFAULT_Y_FRACTION
        return Fraction(fx, fy)
    }

    fun fromFraction(
        fractionX: Float,
        fractionY: Float,
        containerWidth: Int,
        containerHeight: Int,
        buttonWidth: Int,
        buttonHeight: Int,
        margin: Int,
    ): Point {
        val (minX, maxX) = bounds(containerWidth, buttonWidth, margin)
        val (minY, maxY) = bounds(containerHeight, buttonHeight, margin)
        val fx = if (fractionX.isFinite()) fractionX.coerceIn(0f, 1f) else DEFAULT_X_FRACTION
        val fy = if (fractionY.isFinite()) fractionY.coerceIn(0f, 1f) else DEFAULT_Y_FRACTION
        return Point(
            x = minX + fx * (maxX - minX),
            y = minY + fy * (maxY - minY),
        )
    }
}
