package com.dualtranslator.app.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import com.dualtranslator.app.core.Box
import com.dualtranslator.app.core.OcrLine
import com.dualtranslator.app.core.OcrLineSplitter
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.tasks.await

class MlKitOcrEngine : OcrEngine {
    private val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())

    override fun close() = recognizer.close()

    override suspend fun recognize(bitmap: Bitmap): List<OcrLine> {
        val text = recognizer.process(InputImage.fromBitmap(bitmap, 0)).await()
        // 블록 텍스트가 아니라 줄 단위로 넘겨야 ParagraphMerger가 문단을 다시 묶을 수 있다.
        return text.textBlocks.flatMap { block ->
            block.lines.flatMap lines@{ line ->
                val rect = line.boundingBox ?: return@lines emptyList()
                val symbols = line.elements.flatMap { it.symbols }.mapNotNull { symbol ->
                    symbol.boundingBox?.let { OcrLine(symbol.text, it.toBox()) }
                }
                OcrLineSplitter.split(
                    OcrLine(line.text, rect.toBox(), line.confidence),
                    symbols,
                )
            }
        }
    }

    private fun Rect.toBox() = Box(left, top, right, bottom)
}
