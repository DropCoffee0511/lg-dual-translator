package com.dualtranslator.app.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.dualtranslator.app.core.Box
import com.dualtranslator.app.core.OcrLine
import com.dualtranslator.app.core.OcrTextCleaner
import com.dualtranslator.app.core.PriceHints
import com.dualtranslator.app.core.YenGlyphClassifier
import java.math.BigDecimal
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

class PriceRecoveringOcrEngine(private val delegate: OcrEngine) : OcrEngine {

    override fun close() = delegate.close()

    override suspend fun recognize(bitmap: Bitmap): List<OcrLine> {
        val rawLines = delegate.recognize(bitmap)
        val normalizedTexts = PriceHints.normalizeAll(
            rawLines.map { OcrTextCleaner.clean(it.text) }
        )
        val cleaned = rawLines.mapIndexed { index, line ->
            val normalized = normalizedTexts[index]
            if (normalized == line.text) line else line.copy(text = normalized)
        }.filter { it.text.isNotEmpty() }
        // 후보가 없어 일찍 반환하는 경로에서도 같은 행의 가격 복원을 적용한다.
        // 같은 행 규칙으로 ¥가 붙은 줄도, 첫 글자가 ¥를 4로 읽은 것이면 바로잡는다.
        val pixelCorrected = mutableSetOf<Int>()
        // 4를 떼는 결정은 바로 적용하지 않고, ¥를 지운 확인 읽기를 거쳐 확정한다.
        val pendingStrips = mutableListOf<PendingStrip>()
        val originallyPriced = cleaned.indices
            .filter { isPricedLineText(cleaned[it].text) }
            .toSet()
        val rowRecovered = correctRowMisreadYen(
            bitmap,
            cleaned,
            PriceHints.recoverRowPrices(cleaned),
            pixelCorrected,
            pendingStrips,
        )
        if (rowRecovered.isEmpty()) return rowRecovered

        val result = rowRecovered.toMutableList()
        val medianHeight = medianHeight(rowRecovered)
        if (medianHeight > 0.0) {
            // 큰 글자만 있는 화면에서는 중앙값도 커지므로, 화면 폭 대비 충분히 큰 숫자도 후보로 받는다.
            val threshold = minOf(medianHeight * HEIGHT_RATIO, bitmap.width * LARGE_TEXT_WIDTH_RATIO)
            val candidates = rowRecovered.withIndex()
                .filter { (_, line) ->
                    PriceHints.isBareNumber(line.text) &&
                        line.text.count(Char::isDigit) >= 2 &&
                        line.box.height >= minOf(threshold, medianHeight * COLORED_HEIGHT_RATIO)
                }
                .sortedByDescending { it.value.box.height }
                .take(MAX_REOCR_CANDIDATES)
            val remaining = mutableListOf<IndexedValue<OcrLine>>()
            for (candidate in candidates) {
                val isLarge = candidate.value.box.height >= threshold
                if (hasColoredPriceGlyphs(bitmap, candidate.value.box, allowWhiteOnRed = isLarge)) {
                    val bareText = candidate.value.text.trim()
                    val fallback = candidate.value.copy(
                        text = "¥" + bareText,
                        box = PriceHints.includeMissedSymbol(candidate.value.box, rowRecovered.map { it.box }),
                    )
                    result[candidate.index] = applyPixelDecision(
                        bitmap,
                        candidate.value,
                        candidate.index,
                        fallback,
                        pixelCorrected,
                        pendingStrips,
                    )
                } else if (isLarge) {
                    remaining += candidate
                }
            }
            if (remaining.isNotEmpty()) {
                recoverByReOcr(bitmap, result, remaining, pixelCorrected, pendingStrips)
            }
        }
        // 보류된 떼기는 같은 행 복원 전에 먼저 확정한다. 확정된 줄만 근거(pixelCorrected)가 된다.
        confirmPendingStrips(bitmap, result, pendingStrips, pixelCorrected)
        // 색·재인식으로 바로잡은 뒤 같은 행 복원을 한 번 더 한다. 근거는 처음부터 ¥로
        // 읽힌 줄과 화소로 바로잡은 줄만으로 제한한다.
        return recoverRowPricesAgain(bitmap, result, pixelCorrected, originallyPriced)
    }

    private fun recoverRowPricesAgain(
        bitmap: Bitmap,
        result: List<OcrLine>,
        pixelCorrected: Set<Int>,
        originallyPriced: Set<Int>,
    ): List<OcrLine> {
        val eligible = originallyPriced + pixelCorrected
        val secondPass = PriceHints.recoverRowPrices(result, eligible)
        // 새로 같은 행 규칙으로 붙은 줄도 화소로 바로잡을 수 있으면 바로잡되,
        // 이 단계에서는 새로 "4를 떼라"가 나와도 떼지 않고 main 동작으로 둔다(확인 읽기 한 번 제한 유지).
        return correctRowMisreadYen(bitmap, result, secondPass, mutableSetOf(), mutableListOf(), confirmStrips = false)
    }

    private fun isPricedLineText(text: String): Boolean {
        val trimmed = text.trim()
        if (!trimmed.startsWith("¥") && !trimmed.startsWith("￥")) return false
        return PriceHints.isBareNumber(trimmed.substring(1))
    }

    private fun correctRowMisreadYen(
        bitmap: Bitmap,
        originals: List<OcrLine>,
        rowRecovered: List<OcrLine>,
        correctedIndices: MutableSet<Int>,
        pendingStrips: MutableList<PendingStrip>,
        confirmStrips: Boolean = true,
    ): List<OcrLine> = rowRecovered.mapIndexed { index, line ->
        val original = originals.getOrNull(index) ?: return@mapIndexed line
        val bareText = original.text.trim()
        // 처음부터 ¥로 읽힌 줄은 건드리지 않고, 같은 행 규칙으로 ¥가 붙은 줄만 바로잡는다.
        if (line.text.trim() != "¥" + bareText) {
            line
        } else {
            applyPixelDecision(
                bitmap, original, index, line, correctedIndices, pendingStrips,
                lineBox = original.box, confirmStrips = confirmStrips,
            )
        }
    }

    private sealed interface PixelYenDecision {
        /** 4를 떼는 결정. 확인 읽기를 거쳐야 확정된다. */
        data class Strip(val rest: String) : PixelYenDecision

        /** 숫자는 그대로 두고 ¥만 붙이는 결정. */
        data object Keep : PixelYenDecision
    }

    private data class PendingStrip(
        val index: Int,
        val bareText: String,
        val restText: String,
        val fallback: OcrLine,
        val tentative: OcrLine,
    )

    private fun pixelYenDecision(bitmap: Bitmap, line: OcrLine): PixelYenDecision? {
        val bareText = line.text.trim()
        val corrected = pixelYenCorrection(bitmap, line) ?: return null
        val stripped = PriceHints.recoverYenMisread(bareText)
        return if (stripped != null && corrected == stripped) {
            PixelYenDecision.Strip(stripped.removePrefix("¥"))
        } else {
            PixelYenDecision.Keep
        }
    }

    /**
     * 화소 결정을 적용한다. 떼는 결정은 보류 목록에 남기고 일단은 전체 값에 ¥만 붙인
     * 잠정 줄을 두며, 확정 결과(outcome FULL/미확정 fallback)는 확인 단계에서 정한다.
     */
    private fun applyPixelDecision(
        bitmap: Bitmap,
        line: OcrLine,
        index: Int,
        fallback: OcrLine,
        correctedIndices: MutableSet<Int>,
        pendingStrips: MutableList<PendingStrip>,
        lineBox: Box = line.box,
        confirmStrips: Boolean = true,
    ): OcrLine {
        val bareText = line.text.trim()
        return when (val decision = pixelYenDecision(bitmap, line.copy(box = lineBox))) {
            null -> fallback
            PixelYenDecision.Keep -> {
                correctedIndices += index
                // 박스가 이미 기호까지 감쌌으므로 왼쪽으로 넓히지 않는다.
                line.copy(text = "¥" + bareText, box = lineBox)
            }
            is PixelYenDecision.Strip -> {
                if (!confirmStrips) {
                    // 두 번째 같은 행 단계에서는 떼지 않고 main 동작으로 둔다.
                    fallback
                } else {
                    // 확정 전이므로 pixelCorrected에는 아직 넣지 않는다.
                    val tentative = line.copy(text = "¥" + bareText, box = lineBox)
                    pendingStrips += PendingStrip(index, bareText, decision.rest, fallback, tentative)
                    tentative
                }
            }
        }
    }

    /**
     * 첫 글자가 ¥ 모양인 맨숫자 줄에 화소 규칙을 적용해 바로잡은 가격을 돌려준다.
     * 덩어리 수가 자릿수와 같으면 앞의 4를 떼고, 자릿수보다 하나 많으면 숫자는
     * 그대로 두고 ¥만 붙인다. 어느 쪽도 아니면 지금 동작을 그대로 두기 위해 null이다.
     */
    private fun pixelYenCorrection(bitmap: Bitmap, line: OcrLine): String? {
        val mask = foregroundMask(bitmap, line.box) ?: return null
        return YenGlyphClassifier.correctedBarePriceText(mask.first, mask.second, mask.third, line.text)
    }

    private fun foregroundMask(bitmap: Bitmap, box: Box): Triple<BooleanArray, Int, Int>? {
        try {
            if (bitmap.width <= 0 || bitmap.height <= 0) return null
            val left = box.left.coerceIn(0, bitmap.width - 1)
            val top = box.top.coerceIn(0, bitmap.height - 1)
            val right = box.right.coerceIn(left + 1, bitmap.width)
            val bottom = box.bottom.coerceIn(top + 1, bitmap.height)
            val width = right - left
            val height = bottom - top
            if (width <= 0 || height <= 0) return null

            val step = max(1, max(width, height) / 60)
            val background = dominantColor(bitmap, left, top, right, bottom, step)
            val distances = IntArray(width * height)
            var maxDistance = 0
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val distance = colorDistance(bitmap.getPixel(left + x, top + y), background)
                    distances[x + y * width] = distance
                    if (distance > maxDistance) maxDistance = distance
                }
            }
            // 고정 거리가 아니라 배경과 가장 먼 색까지 거리의 비율로 기준을 잡는다.
            val threshold = maxDistance * FOREGROUND_RATIO
            val mask = BooleanArray(width * height) { i ->
                maxDistance > 0 && distances[i] >= threshold
            }
            return Triple(mask, width, height)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
    }

    private fun medianHeight(lines: List<OcrLine>): Double {
        if (lines.isEmpty()) return 0.0
        val heights = lines.map { it.box.height }.sorted()
        val middle = heights.size / 2
        return if (heights.size % 2 == 1) {
            heights[middle].toDouble()
        } else {
            (heights[middle - 1] + heights[middle]) / 2.0
        }
    }

    private suspend fun recoverByReOcr(
        bitmap: Bitmap,
        lines: MutableList<OcrLine>,
        candidates: List<IndexedValue<OcrLine>>,
        pixelCorrected: MutableSet<Int>,
        pendingStrips: MutableList<PendingStrip>,
    ) {
        val strips = mutableListOf<Bitmap>()
        try {
            val entryIndices = mutableListOf<Int>()
            for (candidate in candidates) {
                val strip = enlargedStrip(bitmap, candidate.value.box) ?: continue
                strips += strip
                entryIndices += candidate.index
            }
            if (strips.isEmpty()) return

            val (stacked, offsets) = stackedStrips(strips) ?: return

            val recognized = delegate.recognize(stacked)
            entryIndices.forEachIndexed { order, lineIndex ->
                val top = offsets[order]
                val inStrip = recognized
                    .filter { line ->
                        val centerY = (line.box.top + line.box.bottom) / 2
                        centerY in top until top + STRIP_HEIGHT_PX
                    }
                    .sortedBy { it.box.top }
                val recoveredSame = inStrip.firstNotNullOfOrNull { line ->
                    recoveredPriceText(line.text, lines[lineIndex].text)
                }
                val recoveredStrip = if (recoveredSame == null) {
                    inStrip.firstNotNullOfOrNull { line ->
                        yenMisreadReOcrText(line.text, bitmap, lines[lineIndex])
                    }
                } else {
                    null
                }
                val recovered = recoveredSame ?: recoveredStrip
                if (recovered != null) {
                    val fallback = if (recoveredSame != null) {
                        lines[lineIndex].copy(
                            text = recoveredSame,
                            box = PriceHints.includeMissedSymbol(lines[lineIndex].box, lines.map { it.box }),
                        )
                    } else {
                        // ¥+나머지 재인식만으로는 숫자를 확정하지 않으므로 원래 줄을 둔다.
                        lines[lineIndex]
                    }
                    lines[lineIndex] = applyPixelDecision(
                        bitmap,
                        lines[lineIndex],
                        lineIndex,
                        fallback,
                        pixelCorrected,
                        pendingStrips,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 추가 단계가 실패해도 원래 줄을 그대로 돌려준다.
        } finally {
            // stacked는 취소된 뒤에도 ML Kit이 읽고 있을 수 있어 직접 해제하지 않고 GC에 맡긴다.
            strips.forEach { it.recycle() }
        }
    }

    // 조각들을 한 이미지에 쌓고 각 조각의 시작 높이를 돌려준다.
    private fun stackedStrips(strips: List<Bitmap>): Pair<Bitmap, List<Int>>? {
        if (strips.isEmpty()) return null
        val offsets = mutableListOf<Int>()
        var nextTop = STRIP_PADDING_PX
        for (strip in strips) {
            offsets += nextTop
            nextTop += strip.height + STRIP_GAP_PX
        }
        // ML Kit은 가로·세로 32px 미만 이미지를 거부하므로 둘레에 여백을 둔다.
        val totalHeight = nextTop - STRIP_GAP_PX + STRIP_PADDING_PX
        val totalWidth = strips.maxOf { it.width } + STRIP_PADDING_PX * 2
        val stacked = Bitmap.createBitmap(totalWidth, totalHeight, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val canvas = Canvas(stacked)
        strips.forEachIndexed { order, strip ->
            canvas.drawBitmap(strip, STRIP_PADDING_PX.toFloat(), offsets[order].toFloat(), null)
        }
        return stacked to offsets
    }

    /**
     * 4를 떼기로 보류한 줄들을 ¥ 부분만 배경색으로 지운 조각으로 만들어 한 번만 다시 읽어 확정한다.
     * 다시 읽은 수가 나머지와 같으면 떼고, 원래 전체와 같으면 숫자를 그대로 두며,
     * 그 밖이면 보류 때 정해 둔 main 동작 줄로 되돌린다.
     */
    private suspend fun confirmPendingStrips(
        bitmap: Bitmap,
        result: MutableList<OcrLine>,
        pendingStrips: List<PendingStrip>,
        pixelCorrected: MutableSet<Int>,
    ) {
        if (pendingStrips.isEmpty()) return
        val strips = mutableListOf<Bitmap>()
        val entries = mutableListOf<PendingStrip>()
        try {
            for (pending in pendingStrips) {
                val strip = erasedYenStrip(bitmap, pending)
                if (strip == null) {
                    result[pending.index] = pending.fallback
                } else {
                    strips += strip
                    entries += pending
                }
            }
            if (strips.isEmpty()) return
            val (stacked, offsets) = stackedStrips(strips) ?: run {
                entries.forEach { result[it.index] = it.fallback }
                return
            }
            val recognized = try {
                delegate.recognize(stacked)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                entries.forEach { result[it.index] = it.fallback }
                return
            }
            entries.forEachIndexed { order, pending ->
                val top = offsets[order]
                val stripHeight = strips[order].height
                val inStrip = recognized
                    .filter { line ->
                        val centerY = (line.box.top + line.box.bottom) / 2
                        centerY in top until top + stripHeight
                    }
                    .sortedBy { it.box.top }
                // 한 조각에서 숫자 줄이 둘 이상 읽히면 어느 줄인지 확정할 수 없다.
                val numericLines = inStrip.filter { line ->
                    PriceHints.isConfirmNumberLine(OcrTextCleaner.clean(line.text))
                }
                val outcome = if (numericLines.size != 1) {
                    PriceHints.YenConfirmation.OTHER
                } else {
                    PriceHints.confirmYenStrip(
                        OcrTextCleaner.clean(numericLines.single().text),
                        pending.bareText,
                        pending.restText,
                    )
                }
                result[pending.index] = when (outcome) {
                    PriceHints.YenConfirmation.STRIP -> {
                        pixelCorrected += pending.index
                        pending.tentative.copy(text = "¥" + pending.restText)
                    }
                    PriceHints.YenConfirmation.FULL -> {
                        pixelCorrected += pending.index
                        pending.tentative
                    }
                    PriceHints.YenConfirmation.OTHER -> pending.fallback
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            entries.forEach { result[it.index] = it.fallback }
        } finally {
            strips.forEach { it.recycle() }
        }
    }

    // ¥ 부분이 배경색으로 지워진 조각을 만든다. 조각에는 그 줄 박스 안 픽셀만 넣고
    // 둘레 여백은 배경색으로 채우며, 박스 높이 기준으로 48px 이상이 되게 확대만 한다.
    private fun erasedYenStrip(bitmap: Bitmap, pending: PendingStrip): Bitmap? {
        var padded: Bitmap? = null
        try {
            if (bitmap.width <= 0 || bitmap.height <= 0) return null
            val box = pending.tentative.box
            val left = box.left.coerceIn(0, bitmap.width - 1)
            val top = box.top.coerceIn(0, bitmap.height - 1)
            val right = box.right.coerceIn(left + 1, bitmap.width)
            val bottom = box.bottom.coerceIn(top + 1, bitmap.height)
            val boxWidth = right - left
            val boxHeight = bottom - top
            if (boxWidth <= 0 || boxHeight <= 0) return null
            val mask = foregroundMask(bitmap, box) ?: return null
            // 판정과 같은 분할(起 제외 포함)로 ¥ 범위를 잡아 뒤 숫자까지 지우지 않는다.
            val range = YenGlyphClassifier.firstGlyphColumnRange(
                mask.first, mask.second, mask.third, pending.bareText,
            ) ?: return null
            val step = max(1, max(boxWidth, boxHeight) / 60)
            val background = dominantColor(bitmap, left, top, right, bottom, step)

            val crop = Bitmap.createBitmap(bitmap, left, top, boxWidth, boxHeight)
            padded = Bitmap.createBitmap(boxWidth + STRIP_PADDING_PX * 2, boxHeight + STRIP_PADDING_PX * 2, Bitmap.Config.ARGB_8888).apply {
                eraseColor(background)
            }
            val canvas = Canvas(padded)
            canvas.drawBitmap(crop, STRIP_PADDING_PX.toFloat(), STRIP_PADDING_PX.toFloat(), null)
            // 박스가 이미지 전체와 같으면 원본이 그대로 돌아오므로 해제하지 않는다.
            if (crop !== bitmap) crop.recycle()
            canvas.drawRect(
                RectF(
                    (STRIP_PADDING_PX + range.first).toFloat(),
                    STRIP_PADDING_PX.toFloat(),
                    (STRIP_PADDING_PX + range.second).toFloat(),
                    (STRIP_PADDING_PX + boxHeight).toFloat(),
                ),
                Paint().apply { color = background },
            )
            val scale = maxOf(1f, CONFIRM_STRIP_HEIGHT_PX.toFloat() / boxHeight)
            if (scale <= 1f) return padded
            val scaled = Bitmap.createScaledBitmap(
                padded,
                max(1, (padded.width * scale).roundToInt()),
                max(1, (padded.height * scale).roundToInt()),
                true,
            )
            if (scaled !== padded) padded.recycle()
            return scaled
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            padded?.recycle()
            return null
        }
    }

    private fun enlargedStrip(bitmap: Bitmap, box: Box): Bitmap? {
        var crop: Bitmap? = null
        try {
            val expand = box.height
            val left = max(0, box.left - expand)
            val top = box.top.coerceIn(0, bitmap.height - 1)
            val right = box.right.coerceIn(left + 1, bitmap.width)
            val bottom = box.bottom.coerceIn(top + 1, bitmap.height)
            val cropWidth = right - left
            val cropHeight = bottom - top
            if (cropWidth <= 0 || cropHeight <= 0) return null

            crop = Bitmap.createBitmap(bitmap, left, top, cropWidth, cropHeight)
            val scaledWidth = max(1, (cropWidth * STRIP_HEIGHT_PX.toFloat() / cropHeight).roundToInt())
            val strip = Bitmap.createScaledBitmap(crop, scaledWidth, STRIP_HEIGHT_PX, true)
            if (strip !== crop) crop.recycle()
            return strip
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            crop?.recycle()
            return null
        }
    }

    private fun recoveredPriceText(resultText: String, candidateText: String): String? {
        val match = RECOVERED_PRICE.matchEntire(resultText.trim()) ?: return null
        val resultNumber = match.groupValues[1].replace(",", "")
        val original = candidateText.trim()
        val candidateNumber = original.removeSuffix("起").replace(",", "")
        val sameNumber = try {
            BigDecimal(resultNumber).compareTo(BigDecimal(candidateNumber)) == 0
        } catch (e: Exception) {
            resultNumber == candidateNumber
        }
        return if (sameNumber) "¥" + original else null
    }

    // 재인식이 ¥+나머지를 읽고 원래 값이 4+같은 나머지인 경우. 화소 규칙까지 만족할 때만 바로잡는다.
    private fun yenMisreadReOcrText(reOcrText: String, bitmap: Bitmap, candidate: OcrLine): String? {
        val fromText = PriceHints.recoverYenFromReOcr(reOcrText, candidate.text) ?: return null
        val fromPixels = pixelYenCorrection(bitmap, candidate) ?: return null
        return if (fromPixels == fromText) fromText else null
    }

    private fun hasColoredPriceGlyphs(
        bitmap: Bitmap,
        box: Box,
        allowWhiteOnRed: Boolean,
    ): Boolean {
        try {
            if (bitmap.width <= 0 || bitmap.height <= 0) return false
            val left = box.left.coerceIn(0, bitmap.width - 1)
            val top = box.top.coerceIn(0, bitmap.height - 1)
            val right = box.right.coerceIn(left + 1, bitmap.width)
            val bottom = box.bottom.coerceIn(top + 1, bitmap.height)
            val width = right - left
            val height = bottom - top
            if (width <= 0 || height <= 0) return false

            val step = max(1, max(width, height) / 60)
            val colors = mutableListOf<Int>()
            var y = top
            while (y < bottom) {
                var x = left
                while (x < right) {
                    colors += bitmap.getPixel(x, y)
                    x += step
                }
                y += step
            }
            if (colors.isEmpty()) return false

            val background = averageBorderColor(bitmap, left, top, right, bottom, step)

            // 배경과 가장 다른 화소들이 글자색이다.
            val mostDifferent = colors
                .sortedByDescending { colorDistance(it, background) }
                .take(max(10, colors.size / 5).coerceAtMost(colors.size))
            val coloredCount = mostDifferent.count { isRedOrOrange(it) }
            if (coloredCount * 2 >= mostDifferent.size) return true

            // 빨강·주황 배경 위의 흰 글자도 가격으로 본다. 작은 것은 알림 개수 배지일 수 있어 큰 글자만 받는다.
            if (allowWhiteOnRed && isRedOrOrange(background)) {
                val whiteCount = colors.count { color ->
                    val hsv = hsvOf(color)
                    hsv[1] <= 0.25f && hsv[2] >= 0.85f
                }
                if (whiteCount * 100 >= colors.size * 5) return true
            }
            return false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return false
        }
    }

    // 박스 안팎에서 가장 흔한 양자화 색을 배경으로 본다. 전경 추출 전용이다.
    // 밀착 박스에서는 테두리 평균이 획에 오염되므로, 안팎 표본의 최빈값이 더 안정적이다.
    private fun dominantColor(
        bitmap: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        step: Int,
    ): Int {
        // 양자화 버킷별 [횟수, R합, G합, B합]
        val buckets = linkedMapOf<Int, IntArray>()
        fun sample(x: Int, y: Int) {
            if (x !in 0 until bitmap.width || y !in 0 until bitmap.height) return
            val color = bitmap.getPixel(x, y)
            val red = Color.red(color)
            val green = Color.green(color)
            val blue = Color.blue(color)
            val key = ((red shr 4) shl 8) or ((green shr 4) shl 4) or (blue shr 4)
            val bucket = buckets.getOrPut(key) { IntArray(4) }
            bucket[0]++
            bucket[1] += red
            bucket[2] += green
            bucket[3] += blue
        }

        var y = top
        while (y < bottom) {
            var x = left
            while (x < right) {
                sample(x, y)
                x += step
            }
            y += step
        }
        // 박스 바깥 테두리도 함께 보되 아주 가까이만 본다. 멀리 넓히면 박스 밖 카드 색이
        // 글자색과 겹쳐 배경이 뒤집힐 수 있다.
        val expand = max(2, minOf(6, (bottom - top) / 8))
        val exLeft = max(0, left - expand)
        val exTop = max(0, top - expand)
        val exRight = minOf(bitmap.width, right + expand)
        val exBottom = minOf(bitmap.height, bottom + expand)
        var bx = exLeft
        while (bx < exRight) {
            sample(bx, exTop)
            sample(bx, exBottom - 1)
            bx += step
        }
        var by = exTop
        while (by < exBottom) {
            sample(exLeft, by)
            sample(exRight - 1, by)
            by += step
        }

        if (buckets.isEmpty()) return Color.WHITE
        // 양자화 경계에 걸친 배경(예: 239/240 그라데이션)은 인접 버킷으로 쪼개지므로,
        // 버킷 하나가 아니라 이웃 버킷까지 합산해 가장 흔한 무리를 배경으로 본다.
        fun neighborBuckets(key: Int): List<IntArray> {
            val r = (key shr 8) and 0xF
            val g = (key shr 4) and 0xF
            val b = key and 0xF
            val result = mutableListOf<IntArray>()
            for (dr in -1..1) {
                for (dg in -1..1) {
                    for (db in -1..1) {
                        val nr = r + dr
                        val ng = g + dg
                        val nb = b + db
                        if (nr !in 0..15 || ng !in 0..15 || nb !in 0..15) continue
                        buckets[((nr shl 8) or (ng shl 4) or nb)]?.let { result += it }
                    }
                }
            }
            return result
        }
        val bestKey = buckets.keys.maxWithOrNull(
            compareBy<Int>(
                { key -> neighborBuckets(key).sumOf { it[0] } },
                { key -> buckets.getValue(key)[0] },
            ),
        ) ?: return Color.WHITE
        val neighborhood = neighborBuckets(bestKey)
        val count = neighborhood.sumOf { it[0] }.coerceAtLeast(1)
        return Color.rgb(
            neighborhood.sumOf { it[1] } / count,
            neighborhood.sumOf { it[2] } / count,
            neighborhood.sumOf { it[3] } / count,
        )
    }

    // 박스 테두리 색의 평균을 배경으로 본다. 기존 색 판정 전용이다.
    private fun averageBorderColor(
        bitmap: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        step: Int,
    ): Int {
        val borderColors = mutableListOf<Int>()
        var bx = left
        while (bx < right) {
            borderColors += bitmap.getPixel(bx, top)
            borderColors += bitmap.getPixel(bx, bottom - 1)
            bx += step
        }
        var by = top
        while (by < bottom) {
            borderColors += bitmap.getPixel(left, by)
            borderColors += bitmap.getPixel(right - 1, by)
            by += step
        }
        return averageColor(borderColors)
    }

    private fun averageColor(colors: List<Int>): Int {
        if (colors.isEmpty()) return Color.WHITE
        var red = 0L
        var green = 0L
        var blue = 0L
        for (color in colors) {
            red += Color.red(color)
            green += Color.green(color)
            blue += Color.blue(color)
        }
        val count = colors.size.toLong()
        return Color.rgb((red / count).toInt(), (green / count).toInt(), (blue / count).toInt())
    }

    private fun colorDistance(a: Int, b: Int): Int =
        abs(Color.red(a) - Color.red(b)) +
            abs(Color.green(a) - Color.green(b)) +
            abs(Color.blue(a) - Color.blue(b))

    private fun hsvOf(color: Int): FloatArray {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        return hsv
    }

    private fun isRedOrOrange(color: Int): Boolean {
        val hsv = hsvOf(color)
        val hue = hsv[0]
        return (hue >= 345f || hue <= 40f) && hsv[1] >= 0.5f && hsv[2] >= 0.5f
    }

    private companion object {
        const val HEIGHT_RATIO = 1.2
        const val COLORED_HEIGHT_RATIO = 0.9
        const val LARGE_TEXT_WIDTH_RATIO = 0.045
        const val MAX_REOCR_CANDIDATES = 8
        const val STRIP_HEIGHT_PX = 24
        const val STRIP_GAP_PX = 40
        const val STRIP_PADDING_PX = 20
        const val CONFIRM_STRIP_HEIGHT_PX = 48
        const val FOREGROUND_RATIO = 0.4
        val RECOVERED_PRICE = Regex("""^[¥￥YyVv*](\d[\d,]*(?:\.\d+)?)(起?)$""")
    }
}
