package com.dualtranslator.app

import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dualtranslator.app.ocr.MlKitOcrEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 직접 만든 테스트 이미지의 OCR 원문을 출력한다. 실제 캡처 내용은 다루지 않는다. */
@RunWith(AndroidJUnit4::class)
class OcrProbeTest {
    @Test
    fun printRecognizedLines() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ocr = MlKitOcrEngine()
        for (name in listOf("detail.png", "search.png", "review.png", "prices.png")) {
            val bitmap = instrumentation.context.assets.open(name).use(BitmapFactory::decodeStream)
            val lines = ocr.recognize(bitmap)
            assertTrue("$name: 인식된 줄 없음", lines.isNotEmpty())
            val report = lines.joinToString("\n", prefix = "\n== $name\n") { "${it.box} ${it.text}" }
            instrumentation.sendStatus(0, Bundle().apply { putString("stream", report) })
        }
    }
}
