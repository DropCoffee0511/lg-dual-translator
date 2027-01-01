package com.dualtranslator.app.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object OverlayLayout {
    enum class TextScale(
        val id: String,
        val factor: Float,
        val sourceTextRatio: Float,
    ) {
        SMALL(id = "small", factor = 0.85f, sourceTextRatio = SOURCE_TEXT_RATIO * 0.85f),
        NORMAL(id = "normal", factor = 1.0f, sourceTextRatio = SOURCE_TEXT_RATIO),
        LARGE(id = "large", factor = 1.2f, sourceTextRatio = LARGE_SOURCE_TEXT_RATIO),
        ;

        companion object {
            fun fromId(id: String?): TextScale =
                entries.firstOrNull { it.id == id } ?: NORMAL
        }
    }

    /** [splitsWord]는 이 폭에서 낱말 중간이 줄바꿈된다는 뜻이다. */
    data class Size(val width: Int, val height: Int, val splitsWord: Boolean = false)

    /** [truncated]면 [box] 안에 [textSize]로도 다 들어가지 않으므로 말줄임해야 한다. */
    data class Placement(
        val box: Box,
        val textSize: Float,
        val truncated: Boolean,
        val shortText: Boolean = false,
    )

    private const val SHRINK_STEP = 0.82f
    private const val CELL_MIN_TEXT_RATIO = 0.70f
    private const val TITLE_TEXT_RATIO = 0.72f

    // 글꼴 줄 높이가 글자 크기의 약 1.17배라, 이 비율이면 원문 한 줄 높이에 번역문 한 줄이 들어간다.
    private const val SOURCE_TEXT_RATIO = 0.82f
    private const val LARGE_SOURCE_TEXT_RATIO = 1.0f

    private const val CLUSTER_SIMILAR_MIN_RATIO = 0.88f
    private const val CLUSTER_MAX_MEDIAN_RATIO = 1.15f

    private const val ERASE_MARGIN_RATIO = 0.12f
    private const val MIN_ERASE_MARGIN_PX = 3

    /**
     * 번역문 박스가 서로 덮지 않게 자리와 글자 크기를 정한다.
     * 먼저 [cellBounds] 칸 안에서 [preferredSize]~70%로 맞추고, 안 들어가면 이웃·[obstacles] 전까지 넓힌다.
     * [sourceLineHeight]를 주면 원문 글자보다 커지지 않게 한다.
     * [shortMeasure]가 값을 돌려주는 항목(가격 전용)은 전체 표기가 칸에 안 들어갈 때 짧은 표기로 전환한다.
     */
    fun place(
        boxes: List<Box>,
        canvasWidth: Int,
        canvasHeight: Int,
        preferredSize: Float,
        minSize: Float,
        maxSize: Float,
        obstacles: List<Box> = emptyList(),
        cellBounds: ((index: Int) -> Pair<Int, Int>)? = null,
        sourceLineHeight: ((index: Int) -> Int)? = null,
        shortMeasure: ((index: Int, textSize: Float, maxWidth: Int) -> Size?)? = null,
        textScale: TextScale = TextScale.NORMAL,
        isPriceOnly: ((index: Int) -> Boolean)? = null,
        measure: (index: Int, textSize: Float, maxWidth: Int) -> Size,
    ): List<Placement> {
        val scaledPreferred = preferredSize * textScale.factor
        val scaledMin = min(scaledPreferred, minSize * textScale.factor)
        val effectiveMax = max(maxSize * textScale.factor, scaledPreferred)
        val titleTextRatio = TITLE_TEXT_RATIO * textScale.factor
        // 아직 놓지 않은 것은 원문 박스, 놓은 것은 넓힌 박스를 장애물로 본다.
        val occupied = boxes.toMutableList()
        val placements = arrayOfNulls<Placement>(boxes.size)
        for (index in boxes.indices.sortedWith(compareBy({ boxes[it].top }, { boxes[it].left }))) {
            val box = boxes[index]
            val itemOthers = occupied.filterIndexed { i, _ -> i != index }
            val effectiveObstacles = obstacles.filterNot { overlapsAtLeastHalf(box, it) }
            val others = if (effectiveObstacles.isEmpty()) itemOthers else itemOthers + effectiveObstacles
            val rawCell = cellBounds?.invoke(index)
            val cellLeft = rawCell?.first?.coerceIn(0, box.left) ?: 0
            val cellRight = rawCell?.second?.coerceIn(box.right, canvasWidth) ?: canvasWidth
            val sourceSize = sourceLineHeight?.let { it(index) * textScale.sourceTextRatio } ?: Float.MAX_VALUE
            val placement = placeOne(
                box = box,
                others = others,
                canvasWidth = canvasWidth,
                canvasHeight = canvasHeight,
                cellLeft = cellLeft,
                cellRight = cellRight,
                preferredSize = min(scaledPreferred, sourceSize).coerceAtLeast(scaledMin),
                minSize = scaledMin,
                maxSize = min(effectiveMax, sourceSize),
                titleTextRatio = titleTextRatio,
                shortMeasure = shortMeasure?.let { sm -> { size, width -> sm(index, size, width) } },
                measure = { size, width -> measure(index, size, width) },
            )
            occupied[index] = placement.box
            placements[index] = placement
        }
        val rawPlacements = placements.map { it!! }
        return harmonizeClusterSizes(
            boxes = boxes,
            rawPlacements = rawPlacements,
            scaledPreferred = scaledPreferred,
            scaledMin = scaledMin,
            sourceLineHeight = sourceLineHeight,
            shortMeasure = shortMeasure,
            isPriceOnly = isPriceOnly,
            measure = measure,
        )
    }

    /**
     * 원문 줄 높이에 비례(약 12%, 최소 3px)해 원문 획 찌꺼기까지 지우되,
     * 다른 항목의 원문 박스와 [obstacles]는 침범하지 않는 지우기 박스를 구한다.
     */
    fun eraseBoxes(
        boxes: List<Box>,
        canvasWidth: Int,
        canvasHeight: Int,
        obstacles: List<Box> = emptyList(),
        sourceLineHeight: ((index: Int) -> Int)? = null,
    ): List<Box> {
        return boxes.mapIndexed { index, box ->
            val lineHeight = (sourceLineHeight?.invoke(index) ?: box.height).coerceAtLeast(1)
            val margin = max(MIN_ERASE_MARGIN_PX, (lineHeight * ERASE_MARGIN_RATIO).roundToInt())
            val itemOthers = boxes.filterIndexed { i, _ -> i != index }
            // 절반 이상 겹치는 미번역 박스도 제외하지 않아, 원래 박스는 지우되 늘린 여백이 미번역 글자로 새로 들어가지 않게 한다.
            val barriers = if (obstacles.isEmpty()) itemOthers else itemOthers + obstacles

            var left = (box.left - margin).coerceAtLeast(0).coerceAtMost(box.left)
            var top = (box.top - margin).coerceAtLeast(0).coerceAtMost(box.top)
            var right = (box.right + margin).coerceAtMost(canvasWidth).coerceAtLeast(box.right)
            var bottom = (box.bottom + margin).coerceAtMost(canvasHeight).coerceAtLeast(box.bottom)

            for (other in barriers) {
                if (other.bottom <= box.top || other.top >= box.bottom) continue
                if (other.left < box.left) left = max(left, min(other.right, box.left))
                if (other.right > box.right) right = min(right, max(other.left, box.right))
            }
            for (other in barriers) {
                if (other.right <= left || other.left >= right) continue
                if (other.top < box.top) top = max(top, min(other.bottom, box.top))
                if (other.bottom > box.bottom) bottom = min(bottom, max(other.top, box.bottom))
            }
            Box(left, top, right, bottom)
        }
    }

    private fun harmonizeClusterSizes(
        boxes: List<Box>,
        rawPlacements: List<Placement>,
        scaledPreferred: Float,
        scaledMin: Float,
        sourceLineHeight: ((index: Int) -> Int)?,
        shortMeasure: ((index: Int, textSize: Float, maxWidth: Int) -> Size?)?,
        isPriceOnly: ((index: Int) -> Boolean)?,
        measure: (index: Int, textSize: Float, maxWidth: Int) -> Size,
    ): List<Placement> {
        if (boxes.size < 2) return rawPlacements
        val lineHeights = IntArray(boxes.size) { i ->
            (sourceLineHeight?.invoke(i) ?: boxes[i].height).coerceAtLeast(1)
        }
        val priceFlags = BooleanArray(boxes.size) { i ->
            isPriceOnly?.invoke(i)
                ?: (shortMeasure != null && shortMeasure(i, scaledPreferred, boxes[i].width.coerceAtLeast(1)) != null)
        }
        return rawPlacements.mapIndexed { index, placement ->
            val selfHeight = lineHeights[index]
            val selfPriceOnly = priceFlags[index]
            val peerSizes = ArrayList<Float>()
            for (j in boxes.indices) {
                if (priceFlags[j] != selfPriceOnly) continue
                if (isSimilarLineHeight(selfHeight, lineHeights[j])) {
                    peerSizes.add(rawPlacements[j].textSize)
                }
            }
            if (peerSizes.size < 2) return@mapIndexed placement
            peerSizes.sort()
            val mid = peerSizes.size / 2
            val median = if (peerSizes.size % 2 == 1) {
                peerSizes[mid]
            } else {
                (peerSizes[mid - 1] + peerSizes[mid]) / 2f
            }
            val cap = max(scaledMin, median * CLUSTER_MAX_MEDIAN_RATIO)
            if (placement.textSize <= cap + 1e-4f) {
                placement
            } else {
                shrinkToCap(
                    sourceBox = boxes[index],
                    placement = placement,
                    cappedSize = cap,
                    floorSize = scaledMin,
                    activeMeasure = { size, width ->
                        if (placement.shortText && shortMeasure != null) {
                            shortMeasure(index, size, width) ?: measure(index, size, width)
                        } else {
                            measure(index, size, width)
                        }
                    },
                )
            }
        }
    }

    private fun isSimilarLineHeight(a: Int, b: Int): Boolean =
        min(a, b).toFloat() >= max(a, b).toFloat() * CLUSTER_SIMILAR_MIN_RATIO - 1e-4f

    private fun shrinkToCap(
        sourceBox: Box,
        placement: Placement,
        cappedSize: Float,
        floorSize: Float,
        activeMeasure: (Float, Int) -> Size,
    ): Placement {
        var size = cappedSize
        while (true) {
            val need = activeMeasure(size, placement.box.width)
            if (need.width <= placement.box.width && need.height <= placement.box.height) {
                return Placement(
                    box = fit(sourceBox, need, placement.box),
                    textSize = size,
                    truncated = placement.truncated,
                    shortText = placement.shortText,
                )
            }
            if (size <= floorSize) break
            size = max(size * SHRINK_STEP, floorSize)
        }
        return placement.copy(textSize = cappedSize)
    }

    private fun placeOne(
        box: Box,
        others: List<Box>,
        canvasWidth: Int,
        canvasHeight: Int,
        cellLeft: Int,
        cellRight: Int,
        preferredSize: Float,
        minSize: Float,
        maxSize: Float,
        titleTextRatio: Float,
        shortMeasure: ((Float, Int) -> Size?)?,
        measure: (Float, Int) -> Size,
    ): Placement {
        val (neighborLeft, neighborRight) = horizontalLimits(box, others, canvasWidth)
        val inCellLeft = max(neighborLeft, cellLeft).coerceAtMost(box.left)
        val inCellRight = min(neighborRight, cellRight).coerceAtLeast(box.right)
        val cellMinSize = max(minSize, preferredSize * CELL_MIN_TEXT_RATIO)

        val cellRegions = buildRegions(box, inCellLeft, inCellRight, cellLeft, others, canvasHeight)
        val fullRegions = buildRegions(box, neighborLeft, neighborRight, 0, others, canvasHeight)

        // (가) 칸 안에서 preferredSize부터 그 70%(단 minSize 이상)까지 줄이며 먼저 시도한다.
        val wholeWords: (Float, Int) -> Size = { s, w ->
            measure(s, w).let { if (it.splitsWord) Size(Int.MAX_VALUE, Int.MAX_VALUE) else it }
        }
        tryFit(box, cellRegions, preferredSize, cellMinSize, maxSize, titleTextRatio, shortText = false, wholeWords)
            ?.let { return it }

        val hasShortForm = shortMeasure != null && shortMeasure(preferredSize, box.width) != null
        if (hasShortForm && shortMeasure != null) {
            val nonNullShort: (Float, Int) -> Size = { s, w -> shortMeasure(s, w)!! }
            // 가격 전용 항목은 전체가 칸에 안 들어가면 원화만 써서 칸 안 → 이웃·장애물 범위 순서로 놓는다.
            tryFit(box, cellRegions, preferredSize, minSize, maxSize, titleTextRatio, shortText = true, nonNullShort)
                ?.let { return it }
            tryFit(box, fullRegions, preferredSize, minSize, maxSize, titleTextRatio, shortText = true, nonNullShort)
                ?.let { return it }
            return Placement(
                box = fullRegions.maxByOrNull { it.width.toLong() * it.height }!!,
                textSize = minSize,
                truncated = true,
                shortText = true,
            )
        }

        // 낱말이 끊기는 것보다는 빈 곳으로 조금 넓히는 편이 읽기 쉽다. 그래도 안 되면 칸 안에서 끊는다.
        tryFit(box, fullRegions, preferredSize, cellMinSize, maxSize, titleTextRatio, shortText = false, wholeWords)
            ?.let { return it }
        tryFit(box, cellRegions, preferredSize, cellMinSize, maxSize, titleTextRatio, shortText = false, measure)
            ?.let { return it }

        // (나) 칸 안에 안 들어가면 이웃 글자·장애물까지 넓혀 minSize까지 시도한다.
        tryFit(box, fullRegions, preferredSize, minSize, maxSize, titleTextRatio, shortText = false, measure)
            ?.let { return it }
        return Placement(
            box = fullRegions.maxByOrNull { it.width.toLong() * it.height }!!,
            textSize = minSize,
            truncated = true,
            shortText = false,
        )
    }

    private fun tryFit(
        box: Box,
        regions: List<Box>,
        preferredSize: Float,
        floorSize: Float,
        maxSize: Float,
        titleTextRatio: Float,
        shortText: Boolean,
        measure: (Float, Int) -> Size,
    ): Placement? {
        // 제목처럼 원문이 큰 자리는 넓히지 않고 더 큰 글자로 채운다.
        var size = min(box.height * titleTextRatio, maxSize)
        while (size > preferredSize) {
            val need = measure(size, box.width)
            if (need.width <= box.width && need.height <= box.height) {
                return Placement(box, size, truncated = false, shortText = shortText)
            }
            size *= SHRINK_STEP
        }
        size = preferredSize
        while (true) {
            for (region in regions) {
                val need = measure(size, region.width)
                if (need.width <= region.width && need.height <= region.height) {
                    return Placement(fit(box, need, region), size, truncated = false, shortText = shortText)
                }
            }
            if (size <= floorSize) break
            size = max(size * SHRINK_STEP, floorSize)
        }
        return null
    }

    private fun buildRegions(
        box: Box,
        left: Int,
        right: Int,
        minLeftBoundary: Int,
        others: List<Box>,
        canvasHeight: Int,
    ): List<Box> {
        // 왼쪽 이웃이 있으면 사이 여백은 그 이웃이 오른쪽으로 넓어지며 쓰게 두고, 없으면 양쪽을 다 쓴다.
        val rightOnly = box.left to right
        val bothSides = left to right
        val widths = if (left > minLeftBoundary) listOf(rightOnly, bothSides) else listOf(bothSides, rightOnly)
        return (widths + (box.left to box.right)).distinct()
            .map { (l, r) -> Box(l, box.top, r, bottomLimit(l, r, box, others, canvasHeight)) }
    }

    private fun overlapsAtLeastHalf(self: Box, obstacle: Box): Boolean {
        val iw = min(self.right, obstacle.right) - max(self.left, obstacle.left)
        val ih = min(self.bottom, obstacle.bottom) - max(self.top, obstacle.top)
        if (iw <= 0 || ih <= 0) return false
        val interArea = iw.toLong() * ih.toLong()
        val selfArea = self.width.toLong() * self.height.toLong()
        val obsArea = obstacle.width.toLong() * obstacle.height.toLong()
        val minArea = min(selfArea, obsArea)
        return minArea <= 0L || interArea * 2L >= minArea
    }

    private fun fit(box: Box, need: Size, region: Box): Box {
        val width = max(box.width, need.width)
        val left = box.left.coerceIn(region.left, region.right - width)
        return Box(left, box.top, left + width, box.top + max(box.height, need.height))
    }

    /** 같은 높이의 좌우 이웃을 덮지 않는 가로 범위. */
    private fun horizontalLimits(box: Box, others: List<Box>, canvasWidth: Int): Pair<Int, Int> {
        val centerX = (box.left + box.right) / 2
        var left = 0
        var right = canvasWidth
        for (other in others) {
            if (other.bottom <= box.top || other.top >= box.bottom) continue
            // OCR 박스끼리 조금 겹칠 수 있어, 겹친 이웃 쪽으로는 원래 크기를 유지한다.
            if (other.left >= centerX) right = min(right, max(other.left, box.right))
            if (other.right <= centerX) left = max(left, min(other.right, box.left))
            // 원문끼리 이미 겹쳐 있으면 더 넓혀 가리지 않는다. 위아래 줄이 살짝 물린 정도는 겹친 것으로 보지 않는다.
            val sharedHeight = min(other.bottom, box.bottom) - max(other.top, box.top)
            val straddles = other.left < centerX && other.right > centerX
            if (straddles && sharedHeight > min(other.height, box.height) * 0.3) return box.left to box.right
        }
        return left to right
    }

    private fun bottomLimit(left: Int, right: Int, box: Box, others: List<Box>, canvasHeight: Int): Int {
        val centerY = (box.top + box.bottom) / 2
        var bottom = canvasHeight
        for (other in others) {
            if (other.right <= left || other.left >= right || other.top < centerY) continue
            bottom = min(bottom, max(other.top, box.bottom))
        }
        return bottom
    }
}
