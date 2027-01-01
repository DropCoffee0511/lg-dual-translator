package com.dualtranslator.app.ocr

import android.graphics.Bitmap
import com.dualtranslator.app.core.OcrLine
import java.io.Closeable

interface OcrEngine : Closeable {
    suspend fun recognize(bitmap: Bitmap): List<OcrLine>

    override fun close() = Unit
}
