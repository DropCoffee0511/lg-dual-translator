package com.dualtranslator.app

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dualtranslator.app.core.PriceParser
import com.dualtranslator.app.ocr.MlKitOcrEngine
import com.dualtranslator.app.ocr.PriceRecoveringOcrEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** 복원 엔진이 테스트 이미지의 가격을 정답 집합과 같게 복원하는지 확인한다. */
@RunWith(AndroidJUnit4::class)
class TestDataOcrTest {

    private suspend fun recoveredPrices(fileName: String): List<String> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.context.assets.open(fileName).use(BitmapFactory::decodeStream)
        assertNotNull("$fileName 비트맵 디코드 실패", bitmap)
        try {
            val lines = PriceRecoveringOcrEngine(MlKitOcrEngine()).recognize(bitmap)
            return lines.flatMap { line ->
                PriceParser.extract(line.text).map { it.cny.stripTrailingZeros().toPlainString() }
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun detailPricesMatch() = runBlocking {
        assertEquals(setOf("128", "99.5"), recoveredPrices("detail.png").toSet())
    }

    @Test
    fun searchPricesMatch() = runBlocking {
        assertEquals(
            setOf("299", "128", "79.9", "20", "1299"),
            recoveredPrices("search.png").toSet(),
        )
    }

    /** 갤러리 앱으로 축소해 띄운 search.png의 화면. 가격 글자가 주변 글자와 거의 같은 크기다. */
    @Test
    fun scaledSearchPricesMatch() = runBlocking {
        assertEquals(
            setOf("299", "128", "79.9", "20", "1299"),
            recoveredPrices("search_scaled.png").toSet(),
        )
    }

    @Test
    fun reviewPricesMatch() = runBlocking {
        assertEquals(setOf("99.5"), recoveredPrices("review.png").toSet())
    }

    @Test
    fun pricesPricesMatchAndBlackNumbersAreNotPrices() = runBlocking {
        val prices = recoveredPrices("prices.png")
        // 알려진 한계: 취소선이 그어진 원가 ¥1599는 ML Kit이 줄 자체를 출력하지 않아 복원할 수 없다.
        assertEquals(
            setOf("128", "256", "89", "59.9", "1299", "39.9", "45.8", "168"),
            prices.toSet(),
        )
        assertEquals(1, prices.count { it == "128" })
    }
}
