package com.dualtranslator.app.core

import kotlin.math.roundToInt

/**
 * 굵은 ¥를 4로 읽은 경우를 화소 모양으로 구별한다.
 * 진짜 4를 YEN으로 판정하는 일이 가장 위험하므로 YEN 조건은 보수적으로 잡고,
 * 애매하면 UNKNOWN으로 돌려준다.
 */
object YenGlyphClassifier {

    enum class Result { YEN, DIGIT, UNKNOWN }

    data class GlyphMask(val width: Int, val height: Int, val pixels: BooleanArray)

    fun classify(pixels: BooleanArray, width: Int, height: Int): Result {
        val trimmed = trimToForeground(pixels, width, height) ?: return Result.UNKNOWN
        val w = trimmed.width
        val h = trimmed.height
        if (w < MIN_WIDTH || h < MIN_HEIGHT) return Result.UNKNOWN
        val mask = trimmed.pixels

        val foreground = mask.count { it }
        val fillRatio = foreground.toDouble() / (w * h)
        if (fillRatio < MIN_FILL || fillRatio > MAX_FILL) return Result.UNKNOWN
        val aspect = w.toDouble() / h
        if (aspect < MIN_ASPECT || aspect > MAX_ASPECT) return Result.UNKNOWN

        val mirrorDiff = mirrorDifferenceRatio(mask, w, h)
        val topRows = topRowCount(h)
        val topCentroid = zoneCentroidX(mask, w, 0, topRows)
        val topClusterAverage = (0 until topRows).map { y -> rowClusters(mask, w, y) }.average()
        val centerEmptyTop = (0 until topRows).count { y -> !mask[w / 2 + y * w] }.toDouble() / topRows
        val bottomStart = h - maxOf(1, h * BOTTOM_STRIP_PERCENT / 100)
        val bottomCentroid = zoneCentroidX(mask, w, bottomStart, h)

        val looksYen =
            mirrorDiff <= MAX_YEN_MIRROR_DIFF &&
                topClusterAverage >= MIN_YEN_TOP_CLUSTERS &&
                centerEmptyTop >= MIN_YEN_CENTER_EMPTY_TOP &&
                topCentroid in CENTER_RANGE &&
                bottomCentroid in CENTER_RANGE
        if (looksYen) return Result.YEN

        // 4 쪽 단서가 두 가지 이상 겹칠 때만 DIGIT으로 본다.
        var digitSignals = 0
        if (mirrorDiff >= MIN_DIGIT_MIRROR_DIFF) digitSignals++
        if (topCentroid >= DIGIT_CENTROID) digitSignals++
        if (bottomCentroid >= DIGIT_CENTROID) digitSignals++
        if (topClusterAverage <= MAX_DIGIT_TOP_CLUSTERS) digitSignals++
        return if (digitSignals >= 2) Result.DIGIT else Result.UNKNOWN
    }

    fun classifyFirstGlyph(pixels: BooleanArray, width: Int, height: Int): Result {
        val glyph = extractFirstGlyph(pixels, width, height) ?: return Result.UNKNOWN
        return classify(glyph.pixels, glyph.width, glyph.height)
    }

    /**
     * 세로 투영의 빈 열로 첫 글자만 잘라 낸다. 왼쪽 끝의 아주 좁은 조각은 건너뛴다.
     * 첫 덩어리가 글자 하나보다 넓으면, 뒤의 깨끗한 숫자 폭으로 잡은 예상 위치 부근에서
     * 전경이 가장 적은 열로 나눈다. 나눌 수 없으면 null이다.
     */
    fun extractFirstGlyph(pixels: BooleanArray, width: Int, height: Int): GlyphMask? {
        val range = firstGlyphColumnRange(pixels, width, height) ?: return null
        return segmentMask(pixels, width, height, range.first, range.second)
    }

    /** 첫 글자의 열 범위(시작 포함, 끝 제외)이다. 분리할 수 없으면 null이다. */
    fun firstGlyphColumnRange(pixels: BooleanArray, width: Int, height: Int): Pair<Int, Int>? {
        if (width <= 0 || height <= 0 || pixels.size != width * height) return null
        val runs = trimNarrowEnds(columnRuns(pixels, width, height), height)
        if (runs.isEmpty()) return null
        // 첫 글자 뒤에 다른 글자가 있어야 분리한 것이다.
        if (runs.size < 2) return null
        val first = runs.first()
        val firstWidth = first.second - first.first
        val expected = expectedDigitWidth(runs, height)
        val firstEnd = if (firstWidth.toFloat() > wideWidth(expected, height)) {
            if (expected == null) return null
            val boundaries = findSplitBoundaries(pixels, width, height, first.first, first.second, expected)
                ?: return null
            val pieceWidth = boundaries.first() - first.first
            if (pieceWidth < expected * MIN_PIECE_RATIO || pieceWidth > expected * MAX_PIECE_RATIO) return null
            boundaries.first()
        } else {
            first.second
        }
        if (firstEnd - first.first > height * MAX_FIRST_GLYPH_ASPECT) return null
        return first.first to firstEnd
    }

    /**
     * 판정(`correctedBarePriceText`)과 같은 분할로 첫 글자 범위를 구한다.
     * 起를 폭 추정에 넣지 않으므로 ¥ 지우기 범위가 판정과 어긋나지 않는다.
     */
    fun firstGlyphColumnRange(pixels: BooleanArray, width: Int, height: Int, bareText: String): Pair<Int, Int>? {
        val segments = segmentLineForText(pixels, width, height, bareText.trim()) ?: return null
        val first = segments.firstOrNull() ?: return null
        if (first.low) return null
        return first.start to first.end
    }

    /**
     * 전경 글자 덩어리 수를 센다. 쉼표·소수점처럼 아래쪽에만 있는 낮은 덩어리와
     * 양쪽 끝의 아주 좁은 조각은 세지 않는다. 글자 하나보다 넓은 덩어리가 있어
     * 확신할 수 없으면 -1을 돌려준다.
     */
    fun countGlyphBlobs(pixels: BooleanArray, width: Int, height: Int): Int {
        if (width <= 0 || height <= 0 || pixels.size != width * height) return 0
        val runs = trimNarrowEnds(columnRuns(pixels, width, height), height)
        if (runs.isEmpty()) return 0
        val segments = runsWithLowMarks(pixels, width, height, runs) ?: return -1
        val cleanWidths = segments.filter { !it.low && it.width <= height * MAX_SINGLE_ASPECT }.map { it.width }
        val expected = medianWidth(cleanWidths)
        val hasWide = segments.any { !it.low && it.width.toFloat() > wideWidth(expected, height) }
        if (hasWide) return -1
        return segments.count { !it.low }
    }

    /**
     * 첫 글자가 ¥ 모양일 때 덩어리 수로 ¥를 4로 읽은 경우와 기호만 빠진 경우를 가른다.
     * 덩어리 수가 읽은 글자 수(숫자 + 起)와 같으면 앞의 4를 떼고, 하나 많으면 숫자는
     * 그대로 두고 ¥만 붙인다. 그 밖에는(붙어 나눌 수 없음, 개수 불일치) null이다.
     */
    fun correctedBarePriceText(pixels: BooleanArray, width: Int, height: Int, bareText: String): String? {
        val text = bareText.trim()
        if (!PriceHints.isBareNumber(text)) return null
        val digits = text.count { it.isDigit() }
        if (digits < 2) return null
        val readGlyphCount = digits + if (text.endsWith("起")) 1 else 0
        val segments = segmentLineForText(pixels, width, height, text) ?: return null
        val first = segments.firstOrNull() ?: return null
        if (first.low) return null
        val firstMask = segmentMask(pixels, width, height, first.start, first.end)
        if (classify(firstMask.pixels, firstMask.width, firstMask.height) != Result.YEN) return null
        val blobs = segments.count { !it.low }
        return when {
            blobs == readGlyphCount -> PriceHints.recoverYenMisread(text)
            blobs == readGlyphCount + 1 -> "¥" + text
            else -> null
        }
    }

    private data class Segment(val start: Int, val end: Int, val low: Boolean = false) {
        val width: Int get() = end - start
    }

    private fun segmentLineForText(pixels: BooleanArray, width: Int, height: Int, text: String): List<Segment>? {
        val runs = trimNarrowEnds(columnRuns(pixels, width, height), height)
        if (runs.isEmpty()) return null
        val marked = runsWithLowMarks(pixels, width, height, runs) ?: return null
        val hasQi = text.endsWith("起")
        val expected = expectedDigitWidth(marked, height, excludeLast = hasQi)
        val segments = mutableListOf<Segment>()
        for ((index, segment) in marked.withIndex()) {
            if (segment.low) {
                segments += segment
                continue
            }
            val isQiRun = hasQi && index == marked.lastIndex
            if (isQiRun) {
                if (segment.width > height * MAX_QI_ASPECT) return null
                segments += segment
                continue
            }
            if (segment.width.toFloat() <= wideWidth(expected, height)) {
                // 글자 하나보다 넓은데 높이보다도 넓으면 한 글자로 볼 수 없다.
                if (expected != null &&
                    segment.width > expected * MAX_PIECE_RATIO &&
                    segment.width > height
                ) {
                    return null
                }
                segments += segment
                continue
            }
            if (expected == null) return null
            val boundaries = findSplitBoundaries(pixels, width, height, segment.start, segment.end, expected)
                ?: return null
            var prev = segment.start
            for (boundary in boundaries + segment.end) {
                val pieceWidth = boundary - prev
                if (pieceWidth < expected * MIN_PIECE_RATIO || pieceWidth > expected * MAX_PIECE_RATIO) return null
                segments += Segment(prev, boundary)
                prev = boundary
            }
        }
        // 아직 글자 수가 모자라면(붙은 숫자 한 쌍 등) 가장 넓은 덩어리부터 골짜기에서 나눈다.
        val readGlyphCount = text.count { it.isDigit() } + if (hasQi) 1 else 0
        var result = segments.toList()
        var guard = 0
        while (result.count { !it.low } < readGlyphCount && guard < readGlyphCount) {
            if (expected == null) return null
            result = splitWidestOnce(pixels, width, height, result, expected, hasQi) ?: return null
            guard++
        }
        return result
    }

    private fun splitWidestOnce(
        pixels: BooleanArray,
        width: Int,
        height: Int,
        segments: List<Segment>,
        expected: Float,
        hasQi: Boolean,
    ): List<Segment>? {
        val targetIndex = segments.indices
            .filter { index ->
                val segment = segments[index]
                !segment.low &&
                    !(hasQi && index == segments.lastIndex) &&
                    segment.width.toFloat() > expected * COUNT_DRIVEN_MIN_RATIO
            }
            .maxByOrNull { segments[it].width }
            ?: return null
        val target = segments[targetIndex]
        val boundaries = findSplitBoundaries(
            pixels, width, height, target.start, target.end, expected, forcedPieces = 2,
        ) ?: return null
        val pieces = mutableListOf<Segment>()
        var prev = target.start
        for (boundary in boundaries + target.end) {
            val pieceWidth = boundary - prev
            if (pieceWidth < expected * MIN_PIECE_RATIO || pieceWidth > expected * MAX_PIECE_RATIO) return null
            pieces += Segment(prev, boundary)
            prev = boundary
        }
        return segments.subList(0, targetIndex) + pieces + segments.subList(targetIndex + 1, segments.size)
    }

    private fun runsWithLowMarks(
        pixels: BooleanArray,
        width: Int,
        height: Int,
        runs: List<Pair<Int, Int>>,
    ): List<Segment>? {
        var lineTop = height
        var lineBottom = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (pixels[x + y * width]) {
                    if (y < lineTop) lineTop = y
                    if (y > lineBottom) lineBottom = y
                }
            }
        }
        if (lineBottom < 0) return null
        val lineHeight = lineBottom - lineTop + 1
        return runs.map { (xStart, xEnd) ->
            var runTop = height
            var runBottom = -1
            for (x in xStart until xEnd) {
                for (y in 0 until height) {
                    if (pixels[x + y * width]) {
                        if (y < runTop) runTop = y
                        if (y > runBottom) runBottom = y
                    }
                }
            }
            val runHeight = if (runBottom < 0) 0 else runBottom - runTop + 1
            val isLowMark =
                runHeight.toDouble() < lineHeight * LOW_MARK_MAX_HEIGHT_RATIO &&
                    runBottom >= lineTop + lineHeight * LOW_MARK_BOTTOM_RATIO
            Segment(xStart, xEnd, isLowMark)
        }
    }

    private fun expectedDigitWidth(segments: List<Segment>, height: Int, excludeLast: Boolean = false): Float? {
        val widths = segments.filterIndexed { index, segment ->
            !segment.low &&
                index != 0 &&
                !(excludeLast && index == segments.lastIndex) &&
                segment.width >= height * CLEAN_MIN_WIDTH_RATIO &&
                segment.width <= height * MAX_SINGLE_ASPECT
        }.map { it.width }
        return medianWidth(widths)
    }

    private fun expectedDigitWidth(runs: List<Pair<Int, Int>>, height: Int): Float? {
        val marked = runs.map { Segment(it.first, it.second) }
        // 낮은 덩어리 여부는 호출자가 이미 분리한 폭만으로 보므로, 마스크 없이도 쓸 수 있게
        // 낮은 덩어리는 폭만으로 대략 거른다(점·쉼표는 좁다).
        val widths = marked.filterIndexed { index, segment ->
            index != 0 &&
                segment.width >= height * CLEAN_MIN_WIDTH_RATIO &&
                segment.width <= height * MAX_SINGLE_ASPECT
        }.map { it.width }
        return medianWidth(widths)
    }

    private fun medianWidth(widths: List<Int>): Float? {
        if (widths.isEmpty()) return null
        val sorted = widths.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid].toFloat()
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2f
        }
    }

    private fun wideWidth(expected: Float?, height: Int): Float =
        // 글자 하나는 높이보다 넓지 않으므로(¥·숫자 모두 0.9배 이하), 둘 다 넘을 때만 넓다고 본다.
        if (expected != null) maxOf(expected * WIDE_RATIO, height.toFloat())
        else (height * MAX_SINGLE_ASPECT).toFloat()

    private fun findSplitBoundaries(
        pixels: BooleanArray,
        width: Int,
        height: Int,
        runStart: Int,
        runEnd: Int,
        expected: Float,
        forcedPieces: Int? = null,
    ): List<Int>? {
        val runWidth = runEnd - runStart
        val pieces = forcedPieces ?: (runWidth / expected).roundToInt()
        if (pieces < 2) return null
        val minPiece = maxOf(2, (expected * MIN_PIECE_RATIO).roundToInt())
        val window = maxOf(1, (expected * SPLIT_WINDOW_RATIO).roundToInt())
        val boundaries = mutableListOf<Int>()
        var prev = runStart
        for (i in 1 until pieces) {
            val ideal = runStart + runWidth * i / pieces
            val lo = maxOf(prev + minPiece, ideal - window)
            val hi = minOf(runEnd - minPiece, ideal + window)
            if (lo > hi) return null
            var bestCol = lo
            var bestCount = Int.MAX_VALUE
            var bestDist = Int.MAX_VALUE
            for (col in lo..hi) {
                var count = 0
                for (y in 0 until height) {
                    if (pixels[col + y * width]) count++
                }
                val dist = kotlin.math.abs(col - ideal)
                if (count < bestCount || (count == bestCount && dist < bestDist)) {
                    bestCol = col
                    bestCount = count
                    bestDist = dist
                }
            }
            if (bestCount.toDouble() > height * MAX_SPLIT_COLUMN_RATIO) return null
            boundaries += bestCol
            prev = bestCol
        }
        return boundaries
    }

    private fun segmentMask(pixels: BooleanArray, width: Int, height: Int, start: Int, end: Int): GlyphMask {
        val glyphWidth = end - start
        val glyphPixels = BooleanArray(glyphWidth * height) { i ->
            val x = start + i % glyphWidth
            val y = i / glyphWidth
            pixels[x + y * width]
        }
        return GlyphMask(glyphWidth, height, glyphPixels)
    }

    private fun trimNarrowEnds(runs: List<Pair<Int, Int>>, height: Int): List<Pair<Int, Int>> {
        var start = 0
        while (start < runs.size && isNarrowFragment(runs[start], height)) start++
        var end = runs.size
        while (end > start && isNarrowFragment(runs[end - 1], height)) end--
        return runs.subList(start, end)
    }

    private fun columnRuns(pixels: BooleanArray, width: Int, height: Int): List<Pair<Int, Int>> {
        val columnHasForeground = BooleanArray(width) { x ->
            (0 until height).any { y -> pixels[x + y * width] }
        }
        val runs = mutableListOf<Pair<Int, Int>>()
        var x = 0
        while (x < width) {
            if (!columnHasForeground[x]) {
                x++
                continue
            }
            val start = x
            while (x < width && columnHasForeground[x]) x++
            runs += start to x
        }
        return runs
    }

    private fun isNarrowFragment(run: Pair<Int, Int>, height: Int): Boolean =
        (run.second - run.first).toDouble() < height * MIN_RUN_WIDTH_RATIO

    private fun trimToForeground(pixels: BooleanArray, width: Int, height: Int): GlyphMask? {
        if (width <= 0 || height <= 0 || pixels.size != width * height) return null
        var minX = width
        var maxX = -1
        var minY = height
        var maxY = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (pixels[x + y * width]) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < 0) return null
        val trimmedWidth = maxX - minX + 1
        val trimmedHeight = maxY - minY + 1
        val trimmed = BooleanArray(trimmedWidth * trimmedHeight) { i ->
            val x = minX + i % trimmedWidth
            val y = minY + i / trimmedWidth
            pixels[x + y * width]
        }
        return GlyphMask(trimmedWidth, trimmedHeight, trimmed)
    }

    private fun mirrorDifferenceRatio(mask: BooleanArray, width: Int, height: Int): Double {
        var diff = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (mask[x + y * width] != mask[width - 1 - x + y * width]) diff++
            }
        }
        return diff.toDouble() / (width * height)
    }

    private fun zoneCentroidX(mask: BooleanArray, width: Int, yStart: Int, yEnd: Int): Double {
        var sum = 0.0
        var count = 0
        for (y in yStart until yEnd) {
            for (x in 0 until width) {
                if (mask[x + y * width]) {
                    // 0(왼쪽 끝) ~ 1(오른쪽 끝) 중심 좌표다.
                    sum += if (width > 1) x.toDouble() / (width - 1) else 0.5
                    count++
                }
            }
        }
        return if (count == 0) Double.NaN else sum / count
    }

    private fun rowClusters(mask: BooleanArray, width: Int, y: Int): Int {
        var clusters = 0
        var previous = false
        for (x in 0 until width) {
            val foreground = mask[x + y * width]
            if (foreground && !previous) clusters++
            previous = foreground
        }
        return clusters
    }

    private fun topRowCount(height: Int): Int = maxOf(1, height * TOP_STRIP_PERCENT / 100)

    private const val MIN_WIDTH = 5
    private const val MIN_HEIGHT = 8
    private const val MIN_FILL = 0.08
    private const val MAX_FILL = 0.75
    private const val MIN_ASPECT = 0.45
    private const val MAX_ASPECT = 1.15
    private const val TOP_STRIP_PERCENT = 25
    private const val BOTTOM_STRIP_PERCENT = 20

    // 단독 글자 픽스처에서 ¥는 0.18 이하였지만 가격 문자열 속 ¥는 작아 0.31까지 커진다.
    // 4는 좌우 차이뿐 아니라 상단 획 수·중심·중앙 빈 공간 조건에서도 모두 걸리므로 함께 본다.
    private const val MAX_YEN_MIRROR_DIFF = 0.32
    private const val MIN_DIGIT_MIRROR_DIFF = 0.27
    private const val MIN_YEN_TOP_CLUSTERS = 1.6
    private const val MAX_DIGIT_TOP_CLUSTERS = 1.35
    private const val MIN_YEN_CENTER_EMPTY_TOP = 0.7
    private const val DIGIT_CENTROID = 0.58
    private const val MAX_FIRST_GLYPH_ASPECT = 1.4
    // 왼쪽 끝 조각은 높이의 10% 미만일 때만 건너뛴다. 진짜 1의 폭은 보통 이보다 넓다.
    private const val MIN_RUN_WIDTH_RATIO = 0.10
    private const val LOW_MARK_MAX_HEIGHT_RATIO = 0.40
    private const val LOW_MARK_BOTTOM_RATIO = 0.75
    // 글자 하나보다 넓은 덩어리는 깨끗한 숫자 폭 중앙값의 1.35배를 넘을 때로 본다.
    private const val WIDE_RATIO = 1.35f
    private const val MAX_SINGLE_ASPECT = 1.15
    private const val MAX_QI_ASPECT = 1.4
    // '1'처럼 좁은 글자는 폭 중앙값을 흐리므로 깨끗한 숫자 폭에서 제외한다.
    private const val CLEAN_MIN_WIDTH_RATIO = 0.5
    private const val SPLIT_WINDOW_RATIO = 0.35f
    private const val MIN_PIECE_RATIO = 0.4f
    private const val MAX_PIECE_RATIO = 1.5f
    private const val MAX_SPLIT_COLUMN_RATIO = 0.35
    private const val COUNT_DRIVEN_MIN_RATIO = 1.05f

    private val CENTER_RANGE = 0.38..0.62
}
