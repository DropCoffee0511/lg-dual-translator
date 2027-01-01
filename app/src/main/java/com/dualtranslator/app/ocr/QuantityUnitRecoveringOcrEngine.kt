package com.dualtranslator.app.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import com.dualtranslator.app.core.Box
import com.dualtranslator.app.core.OcrLine
import com.dualtranslator.app.core.QuantityUnitRecovery
import kotlin.math.max
import kotlinx.coroutines.CancellationException

/**
 * 1차 OCR(및 가격 복원) 결과에서 수량의 W·w·万이 빠진 것으로 의심되는 줄만 최대 4개까지 골라
 * 원본 화면에서 1배·2배(두 결과 중 하나만 단위가 나온 경우 3배까지)로 다시 읽어 일치할 때만 되살린다.
 */
class QuantityUnitRecoveringOcrEngine internal constructor(
    private val delegate: OcrEngine,
    private val reReader: OcrEngine,
    private val cropper: StripCropper,
) : OcrEngine {

    constructor(
        delegate: OcrEngine,
        reReader: OcrEngine = delegate,
    ) : this(delegate, reReader, AndroidStripCropper)

    internal data class CroppedStrips(
        val bitmap1x: Bitmap,
        val bitmap2x: Bitmap,
        val padLeft1x: Int,
        val padTop1x: Int,
    )

    internal interface StripCropper {
        fun imageSize(bitmap: Bitmap): Pair<Int, Int>
        fun crop1xAnd2x(bitmap: Bitmap, cropBox: Box): CroppedStrips?
        fun scale3x(strips: CroppedStrips): Bitmap?
        fun release(strips: CroppedStrips, bitmap3x: Bitmap?, original: Bitmap)
    }

    private data class SuspiciousTarget(
        val index: Int,
        val line: OcrLine,
        val slots: List<Int>,
    )

    override fun close() {
        try {
            delegate.close()
        } finally {
            if (reReader !== delegate) {
                reReader.close()
            }
        }
    }

    override suspend fun recognize(bitmap: Bitmap): List<OcrLine> {
        val firstLines = delegate.recognize(bitmap)
        if (firstLines.isEmpty()) return firstLines

        val targets = firstLines.mapIndexedNotNull { index, line ->
            val slots = QuantityUnitRecovery.suspiciousUnitSlots(line)
            if (slots.isEmpty()) null else SuspiciousTarget(index, line, slots)
        }.take(MAX_REOCR_LINES)
        if (targets.isEmpty()) return firstLines

        val (imageWidth, imageHeight) = cropper.imageSize(bitmap)
        if (imageWidth <= 0 || imageHeight <= 0) return firstLines

        val updated = firstLines.toMutableList()
        for (target in targets) {
            val cropBox = QuantityUnitRecovery.cropBox(target.line.box, imageWidth, imageHeight) ?: continue
            var strips: CroppedStrips? = null
            var bitmap3x: Bitmap? = null
            try {
                strips = cropper.crop1xAnd2x(bitmap, cropBox) ?: continue
                val lines1x = reReader.recognize(strips.bitmap1x)
                val lines2x = reReader.recognize(strips.bitmap2x)
                val text1x = selectOverlappingText(
                    lines1x, target.line.box, cropBox, strips.padLeft1x, strips.padTop1x, scale = 1,
                )
                val text2x = selectOverlappingText(
                    lines2x, target.line.box, cropBox, strips.padLeft1x * 2, strips.padTop1x * 2, scale = 2,
                )
                val text3x = if (QuantityUnitRecovery.needsThirdRead(target.line.text, target.slots, text1x, text2x)) {
                    val scaled3x = cropper.scale3x(strips)
                    bitmap3x = scaled3x
                    if (scaled3x != null) {
                        selectOverlappingText(
                            reReader.recognize(scaled3x),
                            target.line.box, cropBox, strips.padLeft1x * 3, strips.padTop1x * 3, scale = 3,
                        )
                    } else {
                        null
                    }
                } else {
                    null
                }
                val recovered = QuantityUnitRecovery.resolveConfirmedText(
                    firstReadText = target.line.text,
                    suspiciousSlots = target.slots,
                    reRead1x = text1x,
                    reRead2x = text2x,
                    reRead3x = text3x,
                )
                if (recovered != target.line.text) {
                    updated[target.index] = target.line.copy(text = recovered)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 다시 읽기에 실패해도 OCR 글자는 로그에 남기지 않고 첫 읽기를 그대로 쓴다.
            } finally {
                strips?.let { cropper.release(it, bitmap3x, original = bitmap) }
            }
        }
        return updated
    }

    private fun selectOverlappingText(
        reReadLines: List<OcrLine>,
        originalLineBox: Box,
        cropBox: Box,
        padLeftPx: Int,
        padTopPx: Int,
        scale: Int,
    ): String {
        if (reReadLines.isEmpty()) return ""
        if (reReadLines.size == 1) return reReadLines.single().text
        val targetLeft = padLeftPx + (originalLineBox.left - cropBox.left) * scale
        val targetRight = padLeftPx + (originalLineBox.right - cropBox.left) * scale
        val targetTop = padTopPx + (originalLineBox.top - cropBox.top) * scale
        val targetBottom = padTopPx + (originalLineBox.bottom - cropBox.top) * scale
        val overlapping = reReadLines.filter { candidate ->
            candidate.box.right > targetLeft &&
                candidate.box.left < targetRight &&
                candidate.box.bottom > targetTop &&
                candidate.box.top < targetBottom
        }
        val chosen = overlapping.ifEmpty { reReadLines }
        return chosen.sortedBy { it.box.left }.joinToString(" ") { it.text }
    }

    internal object AndroidStripCropper : StripCropper {
        override fun imageSize(bitmap: Bitmap): Pair<Int, Int> =
            if (bitmap.isRecycled) 0 to 0 else bitmap.width to bitmap.height

        override fun crop1xAnd2x(bitmap: Bitmap, cropBox: Box): CroppedStrips? {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
            var rawCrop: Bitmap? = null
            var bitmap1x: Bitmap? = null
            try {
                val left = cropBox.left.coerceIn(0, bitmap.width - 1)
                val top = cropBox.top.coerceIn(0, bitmap.height - 1)
                val right = cropBox.right.coerceIn(left + 1, bitmap.width)
                val bottom = cropBox.bottom.coerceIn(top + 1, bitmap.height)
                val width = right - left
                val height = bottom - top
                if (width <= 0 || height <= 0) return null

                rawCrop = Bitmap.createBitmap(bitmap, left, top, width, height)
                val padLeft: Int
                val padTop: Int
                if (width < MIN_MLKIT_PX || height < MIN_MLKIT_PX) {
                    val paddedWidth = max(MIN_MLKIT_PX, width)
                    val paddedHeight = max(MIN_MLKIT_PX, height)
                    padLeft = (paddedWidth - width) / 2
                    padTop = (paddedHeight - height) / 2
                    val background = bitmap.getPixel(left, top)
                    val padded = Bitmap.createBitmap(paddedWidth, paddedHeight, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(background)
                    }
                    Canvas(padded).drawBitmap(rawCrop, padLeft.toFloat(), padTop.toFloat(), null)
                    if (rawCrop !== bitmap && !rawCrop.isRecycled) rawCrop.recycle()
                    bitmap1x = padded
                } else {
                    padLeft = 0
                    padTop = 0
                    bitmap1x = rawCrop
                }

                val bitmap2x = Bitmap.createScaledBitmap(
                    bitmap1x,
                    max(MIN_MLKIT_PX, bitmap1x.width * 2),
                    max(MIN_MLKIT_PX, bitmap1x.height * 2),
                    true,
                )
                return CroppedStrips(
                    bitmap1x = bitmap1x,
                    bitmap2x = bitmap2x,
                    padLeft1x = padLeft,
                    padTop1x = padTop,
                )
            } catch (e: Exception) {
                if (bitmap1x != null && bitmap1x !== bitmap && !bitmap1x.isRecycled) {
                    bitmap1x.recycle()
                } else if (rawCrop != null && rawCrop !== bitmap && !rawCrop.isRecycled) {
                    rawCrop.recycle()
                }
                return null
            }
        }

        override fun scale3x(strips: CroppedStrips): Bitmap? {
            if (strips.bitmap1x.isRecycled) return null
            return try {
                Bitmap.createScaledBitmap(
                    strips.bitmap1x,
                    max(MIN_MLKIT_PX, strips.bitmap1x.width * 3),
                    max(MIN_MLKIT_PX, strips.bitmap1x.height * 3),
                    true,
                )
            } catch (_: Exception) {
                null
            }
        }

        override fun release(strips: CroppedStrips, bitmap3x: Bitmap?, original: Bitmap) {
            if (bitmap3x != null &&
                bitmap3x !== original &&
                bitmap3x !== strips.bitmap1x &&
                bitmap3x !== strips.bitmap2x &&
                !bitmap3x.isRecycled
            ) {
                bitmap3x.recycle()
            }
            if (strips.bitmap2x !== original && strips.bitmap2x !== strips.bitmap1x && !strips.bitmap2x.isRecycled) {
                strips.bitmap2x.recycle()
            }
            if (strips.bitmap1x !== original && !strips.bitmap1x.isRecycled) {
                strips.bitmap1x.recycle()
            }
        }
    }

    companion object {
        const val MAX_REOCR_LINES = 4
        private const val MIN_MLKIT_PX = 32
    }
}
