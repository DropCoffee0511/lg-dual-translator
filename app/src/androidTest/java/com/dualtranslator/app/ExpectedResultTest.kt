package com.dualtranslator.app

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dualtranslator.app.core.Glossary
import com.dualtranslator.app.ocr.MlKitOcrEngine
import com.dualtranslator.app.ocr.PriceRecoveringOcrEngine
import com.dualtranslator.app.ocr.QuantityUnitRecoveringOcrEngine
import com.dualtranslator.app.pipeline.TranslationPipeline
import com.dualtranslator.app.translate.GlossaryTranslator
import com.dualtranslator.app.translate.MlKitTranslatorEngine
import kotlin.math.roundToLong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** docs/testdata/EXPECTED.md의 용어·원화 가격·비표시 항목을 앱과 같은 파이프라인으로 확인한다. */
@RunWith(AndroidJUnit4::class)
class ExpectedResultTest {

    @Test
    fun detail() = check(
        "detail.png",
        terms = listOf(
            "무료배송", "7일무조건반품", "반품보험", "쿠폰적용가", "2,000개 이상 판매", "공식즉시할인",
            "금액대별할인", "사이즈", "프리사이즈", "즉시발송", "즉시구매",
        ),
        krw = setOf(24960, 19403),
        hidden = listOf("12:30", "88%"),
    )

    @Test
    fun search() = check(
        "search.png",
        terms = listOf("500개 이상 판매", "무료배송", "예약판매", "예약금", "플래그십 스토어", "정품"),
        krw = setOf(58305, 24960, 15581, 3900, 253305),
        hidden = listOf("09:41", "63%"),
    )

    @Test
    fun review() = check(
        "review.png",
        terms = listOf("호평", "색상 분류", "사이즈", "프리사이즈"),
        krw = setOf(19403),
        hidden = listOf("18:05", "41%"),
    )

    private fun check(file: String, terms: List<String>, krw: Set<Long>, hidden: List<String>) = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val bitmap = instrumentation.context.assets.open(file).use(BitmapFactory::decodeStream)
        val glossary = Glossary.fromJson(
            target.assets.open("taobao_glossary.json").bufferedReader().use { it.readText() },
        )
        val engine = MlKitTranslatorEngine(target)
        engine.ensureModel()
        val mlKit = MlKitOcrEngine()
        val pipeline = TranslationPipeline(
            QuantityUnitRecoveringOcrEngine(PriceRecoveringOcrEngine(mlKit), mlKit),
            GlossaryTranslator(engine, glossary),
        )
        val result = pipeline.run(bitmap)
        engine.close()

        assertEquals("$file 번역 실패", false, result.translationFailed)
        val shown = result.items.joinToString("\n") { it.translated }
        assertEquals("$file 빠진 용어\n$shown", emptyList<String>(), terms.filterNot(shown::contains))
        assertEquals("$file 표시되면 안 되는 블록\n$shown", emptyList<String>(), hidden.filter(shown::contains))
        val prices = result.items.flatMap { it.prices }.map { (it.cny.toDouble() * 195.0).roundToLong() }.toSet()
        assertEquals("$file 가격", krw, prices)
    }

    private fun setOf(vararg values: Int): Set<Long> = values.map(Int::toLong).toSet()
}
