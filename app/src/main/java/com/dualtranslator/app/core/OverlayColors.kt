package com.dualtranslator.app.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

object OverlayColors {
    const val MAX_SAMPLES_PER_ITEM = 160
    const val MAX_CELL_BOUND_READS = 600
    const val EXPANDED_BG_ALPHA = 140
    const val DARK_TEXT_COLOR = 0xFF1A1A1A.toInt()
    const val LIGHT_TEXT_COLOR = 0xFFFFFFFF.toInt()
    const val LIGHT_BG_KRW_COLOR = 0xFFC62828.toInt()
    const val DARK_BG_KRW_COLOR = 0xFFFFD54F.toInt()

    private const val BLACK_COLOR = 0xFF000000.toInt()
    private const val MIN_CONTRAST = 4.5
    private const val CLUSTER_TOLERANCE = 24
    private const val CELL_CHANNEL_DIFF_THRESHOLD = 18
    private const val CELL_TOTAL_DIFF_THRESHOLD = 32
    private const val CELL_FINE_SCAN_PX = 80

    data class Style(
        val opaqueBgColor: Int,
        val expandedBgColor: Int,
        val textColor: Int,
        val krwColor: Int,
        val sourceColor: Int,
    )

    fun relativeLuminance(color: Int): Double {
        val r = linearize((color ushr 16) and 0xFF)
        val g = linearize((color ushr 8) and 0xFF)
        val b = linearize(color and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun contrastRatio(c1: Int, c2: Int): Double {
        val l1 = relativeLuminance(c1)
        val l2 = relativeLuminance(c2)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    /**
     * 글자 획과 섞여 배경색이 탁해지지 않도록 가장 많은 색 묶음(최빈 이웃 클러스터)을 찾고
     * 그 묶음 내부 화소들의 채널별 중앙값을 배경색으로 돌려준다.
     */
    fun pickBackgroundColor(samples: IntArray, count: Int = samples.size): Int {
        val n = min(count, samples.size)
        if (n <= 0) return LIGHT_TEXT_COLOR

        var bestIndex = 0
        var bestClusterSize = 0
        for (i in 0 until n) {
            val ci = samples[i]
            val ri = (ci ushr 16) and 0xFF
            val gi = (ci ushr 8) and 0xFF
            val bi = ci and 0xFF
            var neighbors = 0
            for (j in 0 until n) {
                val cj = samples[j]
                if (
                    abs(ri - ((cj ushr 16) and 0xFF)) <= CLUSTER_TOLERANCE &&
                    abs(gi - ((cj ushr 8) and 0xFF)) <= CLUSTER_TOLERANCE &&
                    abs(bi - (cj and 0xFF)) <= CLUSTER_TOLERANCE
                ) {
                    neighbors++
                }
            }
            if (neighbors > bestClusterSize) {
                bestClusterSize = neighbors
                bestIndex = i
            }
        }

        val rs = IntArray(n)
        val gs = IntArray(n)
        val bs = IntArray(n)
        var inlierCount = 0
        if (bestClusterSize > 1) {
            val center = samples[bestIndex]
            val cr = (center ushr 16) and 0xFF
            val cg = (center ushr 8) and 0xFF
            val cb = center and 0xFF
            for (i in 0 until n) {
                val c = samples[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                if (
                    abs(r - cr) <= CLUSTER_TOLERANCE &&
                    abs(g - cg) <= CLUSTER_TOLERANCE &&
                    abs(b - cb) <= CLUSTER_TOLERANCE
                ) {
                    rs[inlierCount] = r
                    gs[inlierCount] = g
                    bs[inlierCount] = b
                    inlierCount++
                }
            }
        }
        if (inlierCount == 0) {
            for (i in 0 until n) {
                val c = samples[i]
                rs[i] = (c ushr 16) and 0xFF
                gs[i] = (c ushr 8) and 0xFF
                bs[i] = c and 0xFF
            }
            inlierCount = n
        }

        rs.sort(0, inlierCount)
        gs.sort(0, inlierCount)
        bs.sort(0, inlierCount)
        val mid = inlierCount / 2
        return packArgb(0xFF, rs[mid], gs[mid], bs[mid])
    }

    /**
     * 원문 박스의 바로 바깥(2px) 둘레와 테두리(0px)에서 최대 [maxSamples](<=200)개 이하만 표본을 뽑는다.
     */
    fun sampleBackgroundColor(
        box: Box,
        frameWidth: Int,
        frameHeight: Int,
        maxSamples: Int = MAX_SAMPLES_PER_ITEM,
        buffer: IntArray = IntArray(maxSamples.coerceIn(1, 200)),
        pixelAt: (x: Int, y: Int) -> Int,
    ): Int {
        if (frameWidth <= 0 || frameHeight <= 0) return LIGHT_TEXT_COLOR
        val limit = maxSamples.coerceIn(1, 200)
        val buf = if (buffer.size >= limit) buffer else IntArray(limit)

        val left = box.left.coerceIn(0, frameWidth - 1)
        val top = box.top.coerceIn(0, frameHeight - 1)
        val right = box.right.coerceIn(left + 1, frameWidth)
        val bottom = box.bottom.coerceIn(top + 1, frameHeight)

        var count = 0

        fun sampleRing(ringLeft: Int, ringTop: Int, ringRight: Int, ringBottom: Int, ringBudget: Int) {
            if (ringBudget <= 0 || count >= limit) return
            val sideBudget = max(2, ringBudget / 4)
            val clampedX0 = ringLeft.coerceIn(0, frameWidth - 1)
            val clampedX1 = ringRight.coerceIn(0, frameWidth - 1)
            val clampedY0 = ringTop.coerceIn(0, frameHeight - 1)
            val clampedY1 = ringBottom.coerceIn(0, frameHeight - 1)

            fun sampleHorizontal(y: Int) {
                if (y !in 0 until frameHeight || count >= limit) return
                val span = (clampedX1 - clampedX0 + 1).coerceAtLeast(1)
                val steps = min(sideBudget, min(span, limit - count))
                for (k in 0 until steps) {
                    val x = if (steps <= 1) {
                        (clampedX0 + clampedX1) / 2
                    } else {
                        clampedX0 + ((clampedX1 - clampedX0) * k) / (steps - 1)
                    }
                    buf[count++] = pixelAt(x, y)
                    if (count >= limit) return
                }
            }

            fun sampleVertical(x: Int) {
                if (x !in 0 until frameWidth || count >= limit) return
                val yStart = min(clampedY0 + 1, clampedY1)
                val yEnd = max(yStart, clampedY1 - 1)
                val span = (yEnd - yStart + 1).coerceAtLeast(1)
                val steps = min(sideBudget, min(span, limit - count))
                for (k in 0 until steps) {
                    val y = if (steps <= 1) {
                        (yStart + yEnd) / 2
                    } else {
                        yStart + ((yEnd - yStart) * k) / (steps - 1)
                    }
                    buf[count++] = pixelAt(x, y)
                    if (count >= limit) return
                }
            }

            sampleHorizontal(ringTop)
            sampleHorizontal(ringBottom)
            sampleVertical(ringLeft)
            sampleVertical(ringRight)
        }

        val outerBudget = (limit * 2) / 3
        sampleRing(left - 2, top - 2, right + 1, bottom + 1, outerBudget)
        sampleRing(left, top, right - 1, bottom - 1, limit - count)

        if (count == 0) {
            buf[count++] = pixelAt(left, top)
        }
        return pickBackgroundColor(buf, count)
    }

    /**
     * 원문 박스 좌우 끝에서 바깥으로 가며 원문 높이 안의 3개 높이(위·가운데·아래)에서
     * 배경색과 크게 다른 화소를 만나면 멈춰 카드·쿠폰 칸의 가로 범위 [left, right)를 구한다.
     * 항목당 화소 읽기는 최대 [maxReads](<=600)개를 넘지 않는다.
     */
    fun findCellHorizontalBounds(
        box: Box,
        bgColor: Int,
        frameWidth: Int,
        frameHeight: Int,
        maxReads: Int = MAX_CELL_BOUND_READS,
        pixelAt: (x: Int, y: Int) -> Int,
    ): Pair<Int, Int> {
        if (frameWidth <= 0 || frameHeight <= 0) return 0 to frameWidth.coerceAtLeast(0)
        val limit = maxReads.coerceIn(6, MAX_CELL_BOUND_READS)

        val left = box.left.coerceIn(0, frameWidth - 1)
        val top = box.top.coerceIn(0, frameHeight - 1)
        val right = box.right.coerceIn(left + 1, frameWidth)
        val bottom = box.bottom.coerceIn(top + 1, frameHeight)

        val leftDist = left
        val rightDist = frameWidth - right
        val totalDist = leftDist + rightDist
        if (totalDist <= 0) return 0 to frameWidth

        val h = bottom - top
        val yTop = top + (h - 1) / 6
        val yMid = top + (h - 1) / 2
        val yBot = bottom - 1 - (h - 1) / 6

        val bgR = (bgColor ushr 16) and 0xFF
        val bgG = (bgColor ushr 8) and 0xFF
        val bgB = bgColor and 0xFF

        var reads = 0
        fun readPx(x: Int, y: Int): Int {
            reads++
            return pixelAt(x, y)
        }

        fun isDifferent(pixel: Int): Boolean {
            val dr = abs(((pixel ushr 16) and 0xFF) - bgR)
            val dg = abs(((pixel ushr 8) and 0xFF) - bgG)
            val db = abs((pixel and 0xFF) - bgB)
            return max(dr, max(dg, db)) >= CELL_CHANNEL_DIFF_THRESHOLD ||
                (dr + dg + db) >= CELL_TOTAL_DIFF_THRESHOLD
        }

        // 세 높이 중 두 곳 이상이 배경색과 크게 다르면 카드·쿠폰 경계로 판정한다.
        fun isBoundaryColumn(x: Int, readCap: Int): Boolean {
            if (reads + 2 > readCap) return false
            var diffCount = 0
            if (isDifferent(readPx(x, yMid))) diffCount++
            if (isDifferent(readPx(x, yTop))) diffCount++
            if (diffCount == 2) return true
            if (diffCount == 0) return false
            if (reads + 1 > readCap) return false
            if (isDifferent(readPx(x, yBot))) diffCount++
            return diffCount >= 2
        }

        fun scanOutward(startEdge: Int, dir: Int, endInclusive: Int, readCap: Int): Int {
            var lastInside = startEdge
            var x = if (dir < 0) startEdge - 1 else startEdge
            while (if (dir < 0) x >= endInclusive else x <= endInclusive) {
                if (reads + 2 > readCap) {
                    return if (dir < 0) 0 else frameWidth
                }
                if (isBoundaryColumn(x, readCap)) {
                    // 멀리서 건너뛰며 읽다가 경계를 만났다면 직전 통과 위치부터 1px씩 좁혀 정확한 경계를 찾는다.
                    var refineX = if (dir < 0) lastInside - 1 else lastInside
                    while (refineX != x && reads + 2 <= readCap) {
                        if (isBoundaryColumn(refineX, readCap)) {
                            return if (dir < 0) refineX + 1 else refineX
                        }
                        refineX += dir
                    }
                    return if (dir < 0) x + 1 else x
                }
                lastInside = if (dir < 0) x else x + 1
                val distFromBox = if (dir < 0) startEdge - x else x - startEdge + 1
                val step = if (distFromBox < CELL_FINE_SCAN_PX) {
                    1
                } else {
                    val remainingDist = abs(endInclusive - x)
                    val remainingCols = ((readCap - reads - 18).coerceAtLeast(3)) / 3
                    ceil(remainingDist / remainingCols.toFloat()).toInt().coerceAtLeast(1)
                }
                if (x == endInclusive) break
                val nextX = x + dir * step
                x = if (dir < 0) max(endInclusive, nextX) else min(endInclusive, nextX)
            }
            return if (dir < 0) 0 else frameWidth
        }

        val leftCap = when {
            leftDist == 0 -> 0
            rightDist == 0 -> limit
            else -> limit / 2
        }
        val cellLeft = if (leftDist == 0) 0 else scanOutward(left, -1, 0, leftCap)
        val cellRight = if (rightDist == 0) frameWidth else scanOutward(right, 1, frameWidth - 1, limit)
        return cellLeft to cellRight
    }

    fun resolveStyle(bgColor: Int): Style {
        val opaqueBg = (0xFF shl 24) or (bgColor and 0x00FFFFFF)
        val expandedBg = (EXPANDED_BG_ALPHA shl 24) or (bgColor and 0x00FFFFFF)

        val blackContrast = contrastRatio(opaqueBg, BLACK_COLOR)
        val whiteContrast = contrastRatio(opaqueBg, LIGHT_TEXT_COLOR)
        val isLightBg = blackContrast >= whiteContrast
        val highContrastFallback = if (isLightBg) BLACK_COLOR else LIGHT_TEXT_COLOR

        val preferredText = if (isLightBg) DARK_TEXT_COLOR else LIGHT_TEXT_COLOR
        val textColor = if (contrastRatio(opaqueBg, preferredText) >= MIN_CONTRAST) {
            preferredText
        } else {
            highContrastFallback
        }

        val primaryKrw = if (isLightBg) LIGHT_BG_KRW_COLOR else DARK_BG_KRW_COLOR
        val secondaryKrw = if (isLightBg) DARK_BG_KRW_COLOR else LIGHT_BG_KRW_COLOR
        val krwColor = when {
            contrastRatio(opaqueBg, primaryKrw) >= MIN_CONTRAST -> primaryKrw
            contrastRatio(opaqueBg, secondaryKrw) >= MIN_CONTRAST -> secondaryKrw
            else -> highContrastFallback
        }

        val sourceColor = resolveMutedSourceColor(opaqueBg, textColor, isLightBg)
        return Style(
            opaqueBgColor = opaqueBg,
            expandedBgColor = expandedBg,
            textColor = textColor,
            krwColor = krwColor,
            sourceColor = sourceColor,
        )
    }

    private fun resolveMutedSourceColor(bgColor: Int, textColor: Int, isLightBg: Boolean): Int {
        val textContrast = contrastRatio(bgColor, textColor)
        val tr = (textColor ushr 16) and 0xFF
        val tg = (textColor ushr 8) and 0xFF
        val tb = textColor and 0xFF
        val br = (bgColor ushr 16) and 0xFF
        val bg = (bgColor ushr 8) and 0xFF
        val bb = bgColor and 0xFF

        var step = 72
        while (step >= 1) {
            val t = step / 200.0
            val r = (tr + (br - tr) * t).roundToInt().coerceIn(0, 255)
            val g = (tg + (bg - tg) * t).roundToInt().coerceIn(0, 255)
            val b = (tb + (bb - tb) * t).roundToInt().coerceIn(0, 255)
            val candidate = packArgb(0xFF, r, g, b)
            if (candidate != textColor) {
                val c = contrastRatio(bgColor, candidate)
                if (c >= MIN_CONTRAST && c < textContrast) {
                    return candidate
                }
            }
            step--
        }

        // 교차 회색(#767676 근처)에서 비율 보간이 반올림으로 0에 수렴할 때 1단계씩 배경 쪽으로 옅게 이동한다.
        val dir = if (isLightBg) 1 else -1
        var best = textColor
        for (delta in 1..20) {
            val candidate = packArgb(
                0xFF,
                (tr + dir * delta).coerceIn(0, 255),
                (tg + dir * delta).coerceIn(0, 255),
                (tb + dir * delta).coerceIn(0, 255),
            )
            val c = contrastRatio(bgColor, candidate)
            if (candidate != textColor && c >= MIN_CONTRAST && c < textContrast) {
                best = candidate
            }
        }
        return best
    }

    private fun linearize(channel: Int): Double {
        val s = (channel and 0xFF) / 255.0
        return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    private fun packArgb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
}
