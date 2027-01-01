package com.dualtranslator.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.AttributeSet
import android.util.Log
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.dualtranslator.app.core.BlockFilter
import com.dualtranslator.app.core.Box
import com.dualtranslator.app.core.KrwFormatter
import com.dualtranslator.app.core.OverlayColors
import com.dualtranslator.app.core.OverlayLayout
import com.dualtranslator.app.core.TranslatedItem
import com.dualtranslator.app.core.TranslationResult
import com.dualtranslator.app.core.ZoomTransform
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class ZoomableOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var onItemClick: ((TranslatedItem) -> Unit)? = null

    private val zoomTransform = ZoomTransform(minScale = 1f, maxScale = 4f)

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val bitmapDstRect = RectF()
    private val tempBoxRect = RectF()
    private val tempSrcRect = RectF()
    private val sampleBuffer = IntArray(OverlayColors.MAX_SAMPLES_PER_ITEM)

    private var currentBitmap: Bitmap? = null
    private var currentResult: TranslationResult? = null
    private var currentRate: Double = DEFAULT_CNY_RATE
    private var currentTextScale: OverlayLayout.TextScale = OverlayLayout.TextScale.NORMAL

    private var sampledBitmap: Bitmap? = null
    private var sampledResult: TranslationResult? = null
    private var sampledVisuals: List<SampledVisual> = emptyList()

    private var frameWidth: Int = 1
    private var frameHeight: Int = 1
    private var fitScale: Float = 1f
    private var cornerRadiusInFrame: Float = 0f
    private var pendingZoomReset: Boolean = true

    private var preparedItems: List<PreparedItem> = emptyList()
    private var preparedBoxes: List<Box> = emptyList()

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomTransform.zoomBy(detector.scaleFactor, detector.focusX, detector.focusY)
                invalidate()
                return true
            }
        },
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float,
            ): Boolean {
                if (!scaleDetector.isInProgress) {
                    zoomTransform.panBy(-distanceX, -distanceY)
                    invalidate()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                zoomTransform.reset()
                invalidate()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val hit = findItemAt(e.x, e.y)
                if (hit != null) {
                    performClick()
                    onItemClick?.invoke(hit)
                    return true
                }
                return false
            }
        },
    )

    fun show(
        bitmap: Bitmap,
        result: TranslationResult,
        rate: Double,
        textScale: OverlayLayout.TextScale = OverlayLayout.TextScale.NORMAL,
    ) {
        val sameBitmap = currentBitmap === bitmap
        currentBitmap = bitmap
        currentResult = result
        currentRate = rate
        currentTextScale = textScale
        // 배경색과 카드·쿠폰 칸 가로 경계는 show에서 새 프레임·결과가 들어올 때 한 번만 구한다.
        if (sampledBitmap !== bitmap || sampledResult !== result) {
            sampledBitmap = bitmap
            sampledResult = result
            sampledVisuals = computeItemVisuals(bitmap, result)
        }
        if (!sameBitmap) {
            pendingZoomReset = true
        }
        if (width > 0 && height > 0) {
            rebuildPreparedItems(prevViewW = 0, prevViewH = 0)
        }
        invalidate()
    }

    fun clear() {
        currentBitmap = null
        currentResult = null
        sampledBitmap = null
        sampledResult = null
        sampledVisuals = emptyList()
        preparedItems = emptyList()
        preparedBoxes = emptyList()
        pendingZoomReset = true
        zoomTransform.reset()
        invalidate()
    }

    internal fun debugPreparedItemsForTest(): List<Pair<Box, String>> =
        preparedItems.map { it.box to it.layout.text.toString() }

    internal fun debugPreparedTextSizesForTest(): List<Pair<Int, Float>> =
        preparedItems.map { it.item.id to it.layout.paint.textSize }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && currentBitmap != null && currentResult != null) {
            rebuildPreparedItems(prevViewW = oldw, prevViewH = oldh)
            invalidate()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (currentBitmap == null) return super.onTouchEvent(event)
        val scaleHandled = scaleDetector.onTouchEvent(event)
        val gestureHandled = gestureDetector.onTouchEvent(event)
        if (zoomTransform.scale > 1.01f || scaleDetector.isInProgress) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return scaleHandled || gestureHandled || super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = currentBitmap
        if (bmp == null || bmp.isRecycled || fitScale <= 0f) return

        canvas.save()
        canvas.translate(zoomTransform.tx, zoomTransform.ty)
        val totalScale = zoomTransform.scale * fitScale
        canvas.scale(totalScale, totalScale)

        bitmapDstRect.set(0f, 0f, frameWidth.toFloat(), frameHeight.toFloat())
        canvas.drawBitmap(bmp, null, bitmapDstRect, bitmapPaint)

        val items = preparedItems
        for (i in items.indices) {
            val prepared = items[i]
            val b = prepared.box
            val src = prepared.sourceBox
            val erase = prepared.eraseBox
            tempBoxRect.set(
                b.left.toFloat(),
                b.top.toFloat(),
                b.right.toFloat(),
                b.bottom.toFloat(),
            )
            if (b != src) {
                boxFillPaint.color = prepared.expandedBgColor
                canvas.drawRoundRect(
                    tempBoxRect,
                    cornerRadiusInFrame,
                    cornerRadiusInFrame,
                    boxFillPaint,
                )
            }
            boxFillPaint.color = prepared.opaqueBgColor
            // 원문 줄 높이에 비례해 획 끝 찌꺼기까지 지우되 이웃 원문·미번역 영역은 침범하지 않는다.
            tempSrcRect.set(
                erase.left.toFloat(),
                erase.top.toFloat(),
                erase.right.toFloat(),
                erase.bottom.toFloat(),
            )
            canvas.drawRect(tempSrcRect, boxFillPaint)
        }
        // 지우기 여유가 이웃 글자를 깎지 않도록 배경을 모두 칠한 뒤 글자를 그린다.
        for (i in items.indices) {
            val prepared = items[i]
            val b = prepared.box
            tempBoxRect.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
            canvas.save()
            canvas.clipRect(tempBoxRect)
            canvas.translate(prepared.textOffsetX, prepared.textOffsetY)
            prepared.layout.draw(canvas)
            canvas.restore()
        }

        canvas.restore()
    }

    private fun computeItemVisuals(
        bitmap: Bitmap,
        result: TranslationResult,
    ): List<SampledVisual> {
        if (result.items.isEmpty()) return emptyList()
        val targetFrameW = (if (result.frameWidth > 0) result.frameWidth else bitmap.width).coerceAtLeast(1)
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            val fallback = SampledVisual(OverlayColors.resolveStyle(Color.WHITE), 0 to targetFrameW)
            return List(result.items.size) { fallback }
        }
        val copied = bitmap.config == Bitmap.Config.HARDWARE
        val readable = if (copied) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
        if (readable == null) {
            val fallback = SampledVisual(OverlayColors.resolveStyle(Color.WHITE), 0 to targetFrameW)
            return List(result.items.size) { fallback }
        }
        try {
            val bmpW = readable.width
            val bmpH = readable.height
            val scaleX = if (targetFrameW == bmpW) 1f else targetFrameW.toFloat() / bmpW.toFloat()
            return result.items.map { item ->
                val bg = OverlayColors.sampleBackgroundColor(
                    box = item.box,
                    frameWidth = bmpW,
                    frameHeight = bmpH,
                    maxSamples = OverlayColors.MAX_SAMPLES_PER_ITEM,
                    buffer = sampleBuffer,
                ) { x, y -> readable.getPixel(x, y) }
                val rawBounds = OverlayColors.findCellHorizontalBounds(
                    box = item.box,
                    bgColor = bg,
                    frameWidth = bmpW,
                    frameHeight = bmpH,
                    maxReads = OverlayColors.MAX_CELL_BOUND_READS,
                ) { x, y -> readable.getPixel(x, y) }
                val scaledBounds = if (scaleX == 1f) {
                    rawBounds
                } else {
                    (rawBounds.first * scaleX).roundToInt().coerceIn(0, targetFrameW) to
                        (rawBounds.second * scaleX).roundToInt().coerceIn(0, targetFrameW)
                }
                SampledVisual(OverlayColors.resolveStyle(bg), scaledBounds)
            }
        } finally {
            if (copied) {
                readable.recycle()
            }
        }
    }

    private fun rebuildPreparedItems(prevViewW: Int, prevViewH: Int) {
        val bmp = currentBitmap ?: return
        val res = currentResult ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return

        val oldFitScale = fitScale
        val preserveZoomCenter =
            !pendingZoomReset &&
                prevViewW > 0 &&
                prevViewH > 0 &&
                oldFitScale > 0f &&
                zoomTransform.scale > 1.001f
        val anchorFx = if (preserveZoomCenter) {
            (prevViewW / 2f - zoomTransform.tx) / (zoomTransform.scale * oldFitScale)
        } else {
            0f
        }
        val anchorFy = if (preserveZoomCenter) {
            (prevViewH / 2f - zoomTransform.ty) / (zoomTransform.scale * oldFitScale)
        } else {
            0f
        }

        frameWidth = (if (res.frameWidth > 0) res.frameWidth else bmp.width).coerceAtLeast(1)
        frameHeight = (if (res.frameHeight > 0) res.frameHeight else bmp.height).coerceAtLeast(1)
        val nextFitScale = min(vw / frameWidth.toFloat(), vh / frameHeight.toFloat())
        if (nextFitScale <= 0f || !nextFitScale.isFinite()) return
        fitScale = nextFitScale

        val fittedW = frameWidth * fitScale
        val fittedH = frameHeight * fitScale
        zoomTransform.setBounds(vw, vh, fittedW, fittedH)
        if (pendingZoomReset) {
            zoomTransform.reset()
            pendingZoomReset = false
        } else if (preserveZoomCenter) {
            val desiredTx = vw / 2f - anchorFx * zoomTransform.scale * fitScale
            val desiredTy = vh / 2f - anchorFy * zoomTransform.scale * fitScale
            zoomTransform.panBy(desiredTx - zoomTransform.tx, desiredTy - zoomTransform.ty)
        }

        val dm = resources.displayMetrics
        // 화면에서 보일 크기를 맞춤 축소 배율(fitScale)로 나누어 프레임 좌표계 크기로 환산한다.
        val preferredTextSize =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, PREFERRED_TEXT_SP, dm) / fitScale
        val minTextSize = min(
            preferredTextSize,
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, MIN_TEXT_SP, dm) / fitScale,
        )
        val padX = ceil(
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, BOX_PAD_X_DP, dm) / fitScale,
        ).toInt().coerceAtLeast(2)
        val padY = ceil(
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, BOX_PAD_Y_DP, dm) / fitScale,
        ).toInt().coerceAtLeast(2)
        cornerRadiusInFrame =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, BOX_CORNER_DP, dm) / fitScale
        val shadowRadiusInFrame =
            (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, TEXT_SHADOW_DP, dm) / fitScale)
                .coerceAtLeast(1.2f)

        val startedAt = SystemClock.elapsedRealtime()
        val fallbackVisual = SampledVisual(OverlayColors.resolveStyle(Color.WHITE), 0 to frameWidth)
        val visuals = if (sampledVisuals.size == res.items.size) {
            sampledVisuals
        } else {
            List(res.items.size) { fallbackVisual }
        }
        val sourceBoxes = res.items.map { clampToFrame(it.box) }
        val obstacles = res.untranslatedBoxes.map { clampToFrame(it) }
        val priceOnlyFlags = BooleanArray(res.items.size) { isPriceOnlyItem(res.items[it]) }
        val fullTexts = res.items.mapIndexed { idx, item ->
            buildDisplaySpannable(item, currentRate, visuals[idx].style, Mode.FULL)
        }
        val shortPriceTexts = res.items.mapIndexed { idx, item ->
            if (priceOnlyFlags[idx]) {
                buildDisplaySpannable(item, currentRate, visuals[idx].style, Mode.KRW_ONLY)
            } else {
                null
            }
        }

        fun measureCandidate(
            text: CharSequence,
            style: OverlayColors.Style,
            textSize: Float,
            maxWidth: Int,
        ): OverlayLayout.Size {
            val innerWidth = maxWidth - 2 * padX
            val paint = createTextPaint(textSize, style, shadowRadiusInFrame)
            val layout = buildStaticLayout(text, paint, innerWidth)
            // 안쪽 폭이 글자 크기의 2.4배보다 좁은데 3줄 이상이면 한 글자 세로 기둥을 막기 위해 안 들어감으로 처리한다.
            val pillar = innerWidth < textSize * MIN_PILLAR_WIDTH_RATIO && layout.lineCount >= 3
            // 금액 숫자 중간에서 줄이 바뀌면 다른 금액으로 읽힌다.
            return if (pillar || breaksInsideAmount(text, layout)) {
                OverlayLayout.Size(maxWidth + 1, frameHeight + 1)
            } else {
                OverlayLayout.Size(
                    maxRenderedLineWidth(layout) + 2 * padX,
                    layout.height + 2 * padY,
                    splitsWord = splitsWord(text, layout),
                )
            }
        }

        val lineHeights = IntArray(res.items.size) {
            (sourceBoxes[it].height / res.items[it].lineCount.coerceAtLeast(1)).coerceAtLeast(1)
        }
        val placements = OverlayLayout.place(
            boxes = sourceBoxes,
            canvasWidth = frameWidth,
            canvasHeight = frameHeight,
            preferredSize = preferredTextSize,
            minSize = minTextSize,
            maxSize = preferredTextSize * MAX_TEXT_RATIO,
            obstacles = obstacles,
            cellBounds = { visuals[it].cellBounds },
            sourceLineHeight = { lineHeights[it] },
            shortMeasure = { index, textSize, maxWidth ->
                val shortText = shortPriceTexts[index]
                if (shortText == null) {
                    null
                } else {
                    measureCandidate(shortText, visuals[index].style, textSize, maxWidth)
                }
            },
            textScale = currentTextScale,
            isPriceOnly = { priceOnlyFlags[it] },
        ) { index, textSize, maxWidth ->
            measureCandidate(fullTexts[index], visuals[index].style, textSize, maxWidth)
        }
        val eraseBoxes = OverlayLayout.eraseBoxes(
            boxes = sourceBoxes,
            canvasWidth = frameWidth,
            canvasHeight = frameHeight,
            obstacles = obstacles,
            sourceLineHeight = { lineHeights[it] },
        )
        val built = res.items.mapIndexed { index, item ->
            val placement = placements[index]
            val style = visuals[index].style
            val sourceBox = sourceBoxes[index]
            val eraseBox = eraseBoxes[index]
            val paint = createTextPaint(placement.textSize, style, shadowRadiusInFrame)
            val innerWidth = placement.box.width - 2 * padX
            if (placement.truncated) {
                // 낮은 칸은 위아래 여백까지 글자에 내준다. 여백을 지키면 글자가 점처럼 작아진다.
                val lineHeight = ceil(paint.fontMetrics.let { it.descent - it.ascent }).toInt()
                val innerHeight = max(
                    placement.box.height - 2 * padY,
                    min(placement.box.height, lineHeight),
                )
                val layout = buildTruncatedLayout(
                    item = item,
                    style = style,
                    paint = paint,
                    innerWidth = innerWidth,
                    innerHeight = innerHeight,
                    priceOnly = priceOnlyFlags[index],
                )
                // 빈 영역 전체를 칠하지 않고 글자만큼만, 원문에서 가장 가까운 자리에 둔다.
                // 영역 전체에 두면 금액이 아래쪽 다른 상품 자리에 나타난다.
                val region = placement.box
                val width = max(maxRenderedLineWidth(layout) + 2 * padX, sourceBox.width)
                    .coerceAtMost(region.width)
                val height = max(layout.height + 2 * padY, sourceBox.height).coerceAtMost(region.height)
                val left = sourceBox.left.coerceIn(region.left, region.right - width)
                val top = sourceBox.top.coerceIn(region.top, region.bottom - height)
                val finalBox = Box(left, top, left + width, top + height)
                createPreparedItem(item, sourceBox, eraseBox, finalBox, style, layout, padX)
            } else {
                val chosenText = if (placement.shortText) {
                    shortPriceTexts[index] ?: fullTexts[index]
                } else {
                    fullTexts[index]
                }
                createPreparedItem(
                    item,
                    sourceBox,
                    eraseBox,
                    placement.box,
                    style,
                    buildStaticLayout(chosenText, paint, innerWidth),
                    padX,
                )
            }
        }
        // 큰 박스를 먼저 그려 작은 박스가 그 위에 보이게 한다.
        val sorted = built.sortedByDescending { it.area }
        preparedItems = sorted
        preparedBoxes = sorted.map { it.box }
        Log.w(TAG, "layout items=${built.size} tookMs=${SystemClock.elapsedRealtime() - startedAt}")
    }

    private fun clampToFrame(box: Box): Box {
        val left = box.left.coerceIn(0, (frameWidth - 1).coerceAtLeast(0))
        val top = box.top.coerceIn(0, (frameHeight - 1).coerceAtLeast(0))
        return Box(
            left,
            top,
            box.right.coerceIn(left + 1, frameWidth),
            box.bottom.coerceIn(top + 1, frameHeight),
        )
    }

    private fun createPreparedItem(
        item: TranslatedItem,
        sourceBox: Box,
        eraseBox: Box,
        box: Box,
        style: OverlayColors.Style,
        layout: StaticLayout,
        padX: Int,
    ): PreparedItem {
        val textOffsetX = box.left + padX.toFloat()
        val extraY = ((box.height - layout.height) / 2f).coerceAtLeast(0f)
        val textOffsetY = box.top + extraY
        val area = box.width.toLong() * box.height.toLong()
        return PreparedItem(
            item = item,
            sourceBox = sourceBox,
            eraseBox = eraseBox,
            box = box,
            opaqueBgColor = style.opaqueBgColor,
            expandedBgColor = style.expandedBgColor,
            area = area,
            layout = layout,
            textOffsetX = textOffsetX,
            textOffsetY = textOffsetY,
        )
    }

    private fun createTextPaint(
        textSizePx: Float,
        style: OverlayColors.Style,
        shadowRadiusPx: Float,
    ): TextPaint {
        return TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.textColor
            textSize = textSizePx
            setShadowLayer(shadowRadiusPx, 0f, 0f, style.opaqueBgColor)
        }
    }

    private fun isPriceOnlyItem(item: TranslatedItem): Boolean {
        if (item.prices.isEmpty()) return false
        val stripped = item.source.replace("元", "").replace("万", "")
        if (BlockFilter.hasHan(stripped)) return false
        return item.translated.none { it in '\uAC00'..'\uD7A3' }
    }

    private enum class Mode { FULL, KRW_ONLY, COMPACT_SENTENCE }

    private fun buildDisplaySpannable(
        item: TranslatedItem,
        rate: Double,
        style: OverlayColors.Style,
        mode: Mode,
    ): CharSequence {
        val sb = SpannableStringBuilder()
        val priceOnly = isPriceOnlyItem(item)
        if (mode == Mode.FULL) {
            sb.append(item.translated)
            if (priceOnly && sb.isNotEmpty()) {
                sb.setSpan(
                    ForegroundColorSpan(style.sourceColor),
                    0,
                    sb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        for (price in item.prices) {
            if (sb.isNotEmpty()) sb.append(' ')
            val start = sb.length
            sb.append(
                if (mode == Mode.FULL) KrwFormatter.badge(price.cny, rate)
                else KrwFormatter.amount(price.cny, rate),
            )
            sb.setSpan(
                ForegroundColorSpan(style.krwColor),
                start,
                sb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            sb.setSpan(
                StyleSpan(Typeface.BOLD),
                start,
                sb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        if (mode == Mode.COMPACT_SENTENCE && !priceOnly) {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(item.translated)
        }
        return sb
    }

    /** 자리가 모자란 번역문을 말줄임한다. 전체 내용은 탭하면 나온다. */
    private fun buildTruncatedLayout(
        item: TranslatedItem,
        style: OverlayColors.Style,
        paint: TextPaint,
        innerWidth: Int,
        innerHeight: Int,
        priceOnly: Boolean,
    ): StaticLayout {
        // 한 줄도 안 들어가는 높이면 글자가 반만 보이므로 높이에 맞춰 줄인다. 확대하면 읽을 수 있다.
        val oneLineHeight = paint.fontMetrics.let { it.descent - it.ascent }
        if (oneLineHeight > innerHeight) paint.textSize *= innerHeight.coerceAtLeast(1) / oneLineHeight
        val lineHeight = paint.fontMetricsInt.let { it.descent - it.ascent }.coerceAtLeast(1)
        val rawMaxLines = (innerHeight / lineHeight).coerceAtLeast(1)
        val maxLines = if (innerWidth < paint.textSize * MIN_PILLAR_WIDTH_RATIO) {
            min(MAX_NARROW_LINES, rawMaxLines)
        } else {
            rawMaxLines
        }

        if (priceOnly) {
            val krwOnly = buildDisplaySpannable(item, currentRate, style, Mode.KRW_ONLY)
            return fitAmountLayoutWithoutClipping(krwOnly, paint, innerWidth, maxLines)
        }

        // 가격이 섞인 문장은 원화 금액이 잘리지 않게 앞에 두고 남는 폭에만 문장을 붙인다.
        val text = buildDisplaySpannable(item, currentRate, style, Mode.COMPACT_SENTENCE)
        val amounts = text.subSequence(0, amountLength(item))
        val amountWidth = Layout.getDesiredWidth(amounts, paint)
        if (amounts.isEmpty() || amountWidth + paint.measureText(" 가…") <= innerWidth) {
            val candidate = buildStaticLayout(text, paint, innerWidth, maxLines)
            if (amounts.isEmpty() || !breaksInsideAmount(text, candidate)) {
                return candidate
            }
        }
        return fitAmountLayoutWithoutClipping(amounts, paint, innerWidth, maxLines)
    }

    private fun fitAmountLayoutWithoutClipping(
        amounts: CharSequence,
        paint: TextPaint,
        innerWidth: Int,
        maxLines: Int,
    ): StaticLayout {
        val safeWidth = innerWidth.coerceAtLeast(1)
        repeat(5) {
            val desired = Layout.getDesiredWidth(amounts, paint)
            if (ceil(desired).toInt() <= safeWidth) {
                val layout = buildStaticLayout(amounts, paint, safeWidth, maxLines, ellipsize = null)
                if (!breaksInsideAmount(amounts, layout)) {
                    return layout
                }
            }
            val scale = if (desired > safeWidth) safeWidth / (desired + 1f) else 0.9f
            paint.textSize = (paint.textSize * scale).coerceAtLeast(1f)
        }
        return buildStaticLayout(amounts, paint, safeWidth, maxLines, ellipsize = null)
    }

    private fun amountLength(item: TranslatedItem): Int =
        item.prices.joinToString(" ") { KrwFormatter.amount(it.cny, currentRate) }.length

    private fun buildStaticLayout(
        text: CharSequence,
        paint: TextPaint,
        widthPx: Int,
        maxLines: Int = Int.MAX_VALUE,
        ellipsize: TextUtils.TruncateAt? = TextUtils.TruncateAt.END,
    ): StaticLayout {
        val safeWidth = widthPx.coerceAtLeast(1)
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, safeWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setMaxLines(maxLines)
            .setEllipsize(ellipsize)
            .build()
    }

    /** 한글은 글자마다 줄바꿈될 수 있어 "가이/드"처럼 끊긴다. */
    private fun splitsWord(text: CharSequence, layout: StaticLayout): Boolean =
        (0 until layout.lineCount - 1).any { line ->
            val end = layout.getLineEnd(line)
            end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()
        }

    private fun breaksInsideAmount(text: CharSequence, layout: StaticLayout): Boolean {
        val spanned = text as? Spanned ?: return false
        return spanned.getSpans(0, spanned.length, StyleSpan::class.java).any { span ->
            val start = spanned.getSpanStart(span)
            val end = (spanned.getSpanEnd(span) - 1).coerceAtLeast(start)
            layout.getLineForOffset(start) != layout.getLineForOffset(end)
        }
    }

    private fun maxRenderedLineWidth(layout: StaticLayout): Int {
        var maxW = 1
        for (line in 0 until layout.lineCount) {
            val lineW = ceil(layout.getLineWidth(line)).toInt()
            if (lineW > maxW) maxW = lineW
        }
        return maxW
    }

    private fun findItemAt(viewX: Float, viewY: Float): TranslatedItem? {
        val totalScale = zoomTransform.scale * fitScale
        if (totalScale <= 0f) return null
        val fx = (viewX - zoomTransform.tx) / totalScale
        val fy = (viewY - zoomTransform.ty) / totalScale
        val slopPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            HIT_SLOP_DP,
            resources.displayMetrics,
        )
        val index = findTargetItemIndex(preparedBoxes, fx, fy, slopPx / totalScale)
        val items = preparedItems
        return if (index in items.indices) items[index].item else null
    }

    private data class SampledVisual(
        val style: OverlayColors.Style,
        val cellBounds: Pair<Int, Int>,
    )

    private class PreparedItem(
        val item: TranslatedItem,
        val sourceBox: Box,
        val eraseBox: Box,
        val box: Box,
        val opaqueBgColor: Int,
        val expandedBgColor: Int,
        val area: Long,
        val layout: StaticLayout,
        val textOffsetX: Float,
        val textOffsetY: Float,
    )

    companion object {
        private const val TAG = "DualTranslator"
        private const val PREFERRED_TEXT_SP = 12f
        private const val MIN_TEXT_SP = 8f
        private const val MAX_TEXT_RATIO = 1.6f
        private const val MIN_PILLAR_WIDTH_RATIO = 2.4f
        private const val MAX_NARROW_LINES = 2
        private const val HIT_SLOP_DP = 8f
        private const val BOX_PAD_X_DP = 2f
        private const val BOX_PAD_Y_DP = 0.5f
        private const val BOX_CORNER_DP = 3f
        private const val TEXT_SHADOW_DP = 1.6f
        private const val DEFAULT_CNY_RATE = 195.0

        internal fun findTargetItemIndex(
            boxes: List<Box>,
            fx: Float,
            fy: Float,
            maxDistance: Float,
        ): Int {
            // 박스 내부 탭은 큰 박스가 먼저 그려지므로 역순으로 검사해 위에 보이는 작은 박스를 우선한다.
            for (i in boxes.indices.reversed()) {
                val b = boxes[i]
                if (fx >= b.left && fx <= b.right && fy >= b.top && fy <= b.bottom) {
                    return i
                }
            }
            if (maxDistance <= 0f) return -1
            val maxDistSq = maxDistance * maxDistance
            var bestIndex = -1
            var bestDistSq = Float.POSITIVE_INFINITY
            for (i in boxes.indices.reversed()) {
                val b = boxes[i]
                val dx = max(0f, max(b.left - fx, fx - b.right))
                val dy = max(0f, max(b.top - fy, fy - b.bottom))
                val distSq = dx * dx + dy * dy
                if (distSq <= maxDistSq && distSq < bestDistSq) {
                    bestDistSq = distSq
                    bestIndex = i
                }
            }
            return bestIndex
        }
    }
}
