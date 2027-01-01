package com.dualtranslator.app.pipeline

import com.dualtranslator.app.core.Box
import com.dualtranslator.app.core.Glossary
import com.dualtranslator.app.core.GlossaryTerm
import com.dualtranslator.app.core.OcrLine
import com.dualtranslator.app.core.TranslationResult
import com.dualtranslator.app.ocr.OcrEngine
import com.dualtranslator.app.translate.GlossaryTranslator
import com.dualtranslator.app.translate.TranslatorEngine
import java.io.File
import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationPipelineTest {

    private class RecordingTranslator(
        private val error: Throwable? = null,
    ) : TranslatorEngine {
        val received = mutableListOf<String>()

        override suspend fun translateBatch(texts: List<String>): List<String> {
            received += texts
            error?.let { throw it }
            return texts.map { "[번역]$it" }
        }
    }

    private class FixedTranslator(private val output: String) : TranslatorEngine {
        val received = mutableListOf<String>()
        override suspend fun translateBatch(texts: List<String>): List<String> {
            received += texts
            return texts.map { output }
        }
    }

    private object NoOcr : OcrEngine {
        override suspend fun recognize(bitmap: android.graphics.Bitmap): List<OcrLine> = emptyList()
    }

    private fun line(text: String, top: Int): OcrLine =
        OcrLine(text, Box(0, top, 200, top + 40))

    private fun pricesOf(result: TranslationResult, index: Int): List<BigDecimal> =
        result.items[index].prices.map { it.cny }

    @Test
    fun processKeepsPriceOnlyAndFiltersTimeBlocks() = runBlocking {
        val translator = RecordingTranslator()
        val pipeline = TranslationPipeline(NoOcr, translator)

        val result = pipeline.process(
            listOf(
                line("包邮", top = 0),
                line("¥128", top = 200),
                line("12:30", top = 400),
            ),
            width = 1080,
            height = 2340,
        )

        assertEquals(2, result.items.size)
        assertEquals(listOf("包邮"), translator.received)
        assertEquals("包邮", result.items[0].source)
        assertEquals("[번역]包邮", result.items[0].translated)
        assertEquals("¥128", result.items[1].source)
        assertEquals("¥128", result.items[1].translated)
        assertEquals(1, pricesOf(result, 1).size)
        assertEquals(0, BigDecimal("128").compareTo(pricesOf(result, 1)[0]))
        assertFalse(result.translationFailed)
        assertEquals(1080, result.frameWidth)
        assertEquals(2340, result.frameHeight)
    }

    @Test
    fun processDoesNotTranslateYuanOnlyPriceLine() = runBlocking {
        val translator = RecordingTranslator()
        val pipeline = TranslationPipeline(NoOcr, translator)

        val result = pipeline.process(listOf(line("128元", top = 0)), width = 1080, height = 2340)

        assertEquals(1, result.items.size)
        assertEquals("128元", result.items[0].translated)
        assertTrue(translator.received.isEmpty())
        assertEquals(0, BigDecimal("128").compareTo(pricesOf(result, 0)[0]))
        assertFalse(result.translationFailed)
    }

    @Test
    fun processFallsBackToSourceWhenTranslatorThrows() = runBlocking {
        val translator = RecordingTranslator(error = RuntimeException("번역 실패"))
        val pipeline = TranslationPipeline(NoOcr, translator)

        val result = pipeline.process(
            listOf(
                line("包邮", top = 0),
                line("¥128", top = 200),
            ),
            width = 1080,
            height = 2340,
        )

        assertTrue(result.translationFailed)
        assertEquals(2, result.items.size)
        result.items.forEach { item ->
            assertEquals(item.source, item.translated)
        }
        assertEquals(0, BigDecimal("128").compareTo(pricesOf(result, 1)[0]))
    }

    @Test
    fun processRethrowsCancellationException() {
        val translator = RecordingTranslator(error = CancellationException("취소"))
        val pipeline = TranslationPipeline(NoOcr, translator)

        var thrown: Throwable? = null
        try {
            runBlocking {
                pipeline.process(listOf(line("包邮", top = 0)), width = 1080, height = 2340)
            }
        } catch (e: CancellationException) {
            thrown = e
        }
        assertNotNull(thrown)
    }

    @Test
    fun processEmptyLinesReturnsEmptyResult() = runBlocking {
        val translator = RecordingTranslator()
        val pipeline = TranslationPipeline(NoOcr, translator)

        val result = pipeline.process(emptyList(), width = 1080, height = 2340)

        assertTrue(result.items.isEmpty())
        assertFalse(result.translationFailed)
        assertTrue(translator.received.isEmpty())
    }

    private fun lowConfidenceLine(text: String, box: Box): OcrLine =
        OcrLine(text, box, confidence = 0.3f)

    private fun glossaryWithFreeShipping(): Glossary =
        Glossary(listOf(GlossaryTerm("包邮", "무료배송", emptyList())))

    @Test
    fun lowConfidenceWithoutTermOrPriceBecomesUntranslated() = runBlocking {
        val translator = RecordingTranslator()
        val pipeline = TranslationPipeline(NoOcr, translator, glossary = glossaryWithFreeShipping())
        val box = Box(0, 0, 200, 40)

        val result = pipeline.process(
            listOf(lowConfidenceLine("这是一个中文块", box)),
            width = 1080,
            height = 2340,
        )

        assertTrue(result.items.isEmpty())
        assertEquals(listOf(box), result.untranslatedBoxes)
        assertTrue(translator.received.isEmpty())
    }

    @Test
    fun lowConfidenceWithGlossaryTermIsTranslated() = runBlocking {
        val translator = RecordingTranslator()
        val pipeline = TranslationPipeline(NoOcr, translator, glossary = glossaryWithFreeShipping())

        val result = pipeline.process(
            listOf(lowConfidenceLine("包邮这是一个块", Box(0, 0, 200, 40))),
            width = 1080,
            height = 2340,
        )

        assertEquals(1, result.items.size)
        assertEquals("[번역]包邮这是一个块", result.items[0].translated)
        assertTrue(result.untranslatedBoxes.isEmpty())
    }

    @Test
    fun lowConfidenceWithPriceIsTranslated() = runBlocking {
        val translator = RecordingTranslator()
        val pipeline = TranslationPipeline(NoOcr, translator, glossary = glossaryWithFreeShipping())

        val result = pipeline.process(
            listOf(lowConfidenceLine("特价商品¥128", Box(0, 0, 200, 40))),
            width = 1080,
            height = 2340,
        )

        assertEquals(1, result.items.size)
        assertTrue(result.untranslatedBoxes.isEmpty())
    }

    @Test
    fun invalidTranslationResultsBecomeUntranslated() = runBlocking {
        val box = Box(0, 0, 200, 40)
        listOf("", "뒤로 뒤로 뒤로", "这是中文结果").forEach { badOutput ->
            val pipeline = TranslationPipeline(NoOcr, FixedTranslator(badOutput))
            val result = pipeline.process(listOf(line("包邮", top = 0)), width = 1080, height = 2340)
            assertTrue("출력='$badOutput'", result.items.isEmpty())
            assertEquals(listOf(box), result.untranslatedBoxes)
        }
    }

    @Test
    fun processDropsLinesInsideStatusBarOnly() = runBlocking {
        val pipeline = TranslationPipeline(NoOcr, RecordingTranslator(), statusBarHeight = 83)
        val result = pipeline.process(
            listOf(
                OcrLine("约", Box(900, 20, 960, 70)),
                OcrLine("包邮", Box(0, 60, 200, 110)),
            ),
            width = 1080,
            height = 2280,
        )
        assertEquals(listOf("包邮"), result.items.map { it.source })
    }

    @Test
    fun processCollectsUntranslatedNonStatusBarBoxesAsObstacles() = runBlocking {
        val pipeline = TranslationPipeline(NoOcr, RecordingTranslator(), statusBarHeight = 80)
        val statusNoise = OcrLine("5G", Box(900, 15, 960, 65))
        val translatedLeft = OcrLine("包邮", Box(40, 200, 140, 240))
        val droppedNumberRight = OcrLine("35", Box(220, 200, 280, 240))
        val droppedBrand = OcrLine("NIKE", Box(40, 320, 180, 360))

        val result = pipeline.process(
            listOf(statusNoise, translatedLeft, droppedNumberRight, droppedBrand),
            width = 1080,
            height = 2340,
        )

        assertEquals(listOf("包邮"), result.items.map { it.source })
        assertEquals(
            listOf(Box(220, 200, 280, 240), Box(40, 320, 180, 360)),
            result.untranslatedBoxes,
        )
    }

    @Test
    fun salesPhrasesUseKoreanRulesAndOtherPartsGoThroughTranslator() = runBlocking {
        val mapTranslator = object : TranslatorEngine {
            override suspend fun translateBatch(texts: List<String>): List<String> =
                texts.map { text ->
                    when (text) {
                        "包邮" -> "무료배송"
                        "次日达" -> "익일 도착"
                        else -> "[번역]$text"
                    }
                }
        }
        val pipeline = TranslationPipeline(NoOcr, mapTranslator)

        val result = pipeline.process(
            listOf(
                line("2000+人付款 包邮", top = 0),
                line("500+人付款 包邮", top = 200),
                line("1万+人付款 包邮", top = 400),
                line("800+人付款 次日达", top = 600),
            ),
            width = 1080,
            height = 2340,
        )

        assertEquals(
            listOf(
                "2,000명 이상 구매 무료배송",
                "500명 이상 구매 무료배송",
                "1만 명 이상 구매 무료배송",
                "800명 이상 구매 익일 도착",
            ),
            result.items.map { it.translated },
        )
    }

    @Test
    fun keepsPriceWhenTheTranslationIsRejected() = runBlocking {
        val pipeline = TranslationPipeline(NoOcr, FixedTranslator("뒤로 뒤로 뒤로"))
        val result = pipeline.process(listOf(line("¥154补贴后", top = 200)), width = 1080, height = 2340)
        assertEquals(listOf(BigDecimal("154")), pricesOf(result, 0))
        assertEquals("¥154补贴后", result.items.single().translated)
    }

    @Test
    fun rejectsMixedSalesLineWhenRawChunkRemainsUntranslatedHan() = runBlocking {
        val box = Box(0, 0, 200, 40)
        val echoTranslator = object : TranslatorEngine {
            override suspend fun translateBatch(texts: List<String>): List<String> = texts
        }
        val pipeline = TranslationPipeline(NoOcr, echoTranslator)

        val result = pipeline.process(
            listOf(OcrLine("学生双肩包大容量防水 500+人付款", box)),
            width = 1080,
            height = 2340,
        )

        assertTrue(result.items.isEmpty())
        assertEquals(listOf(box), result.untranslatedBoxes)
    }

    @Test
    fun keepsOriginalSourceOnPricedMixedSalesLineWhenRawChunkFails() = runBlocking {
        val echoTranslator = object : TranslatorEngine {
            override suspend fun translateBatch(texts: List<String>): List<String> = texts
        }
        val pipeline = TranslationPipeline(NoOcr, echoTranslator)

        val result = pipeline.process(
            listOf(line("¥154补贴后 500+人付款", top = 200)),
            width = 1080,
            height = 2340,
        )

        assertEquals(listOf(BigDecimal("154")), pricesOf(result, 0))
        assertEquals("¥154补贴后 500+人付款", result.items.single().translated)
    }

    @Test
    fun doesNotCutAcrossGlossaryTermsOrProtectedTokensAndKeepsExactFallbackInput() = runBlocking {
        val glossaryFile = sequenceOf(
            File("src/main/assets/taobao_glossary.json"),
            File("app/src/main/assets/taobao_glossary.json"),
        ).first { it.exists() }
        val taobaoGlossary = Glossary.fromJson(glossaryFile.readText(Charsets.UTF_8))
        val recordingEngine = RecordingTranslator()
        val glossaryTranslator = GlossaryTranslator(recordingEngine, taobaoGlossary)
        val pipeline = TranslationPipeline(NoOcr, glossaryTranslator, glossary = taobaoGlossary)

        val result = pipeline.process(
            listOf(
                line("享2折扣券", top = 0),
                line("Model 500人付款", top = 200),
                line("24小时内发货地", top = 400),
                line("官方旗舰店正品保障支持七天无理由 48小时内发货", top = 600),
            ),
            width = 1080,
            height = 2340,
        )

        assertEquals(4, result.items.size)
        // "折扣"가 "2折"에 잘리지 않고 용어집의 "할인율"을 그대로 탄다.
        assertTrue("실제=${result.items[0].translated}", result.items[0].translated.contains("할인율"))
        assertFalse("실제=${result.items[0].translated}", result.items[0].translated.contains("80% 할인"))
        // "Model 500" 보호 토큰이 잘리지 않고 보존된다.
        assertTrue("실제=${result.items[1].translated}", result.items[1].translated.contains("Model 500"))
        assertFalse("실제=${result.items[1].translated}", result.items[1].translated.contains("500명 구매"))
        // "发货地"(발송지) 용어집 경계를 가로질러 자르지 않는다.
        assertTrue("실제=${result.items[2].translated}", result.items[2].translated.contains("발송지"))
        assertFalse("실제=${result.items[2].translated}", result.items[2].translated.contains("24시간 이내 발송"))
        // 한자 21자 복합 줄에서도 용어집 용어와 정형 발송 문구가 함께 정상 동작한다.
        assertEquals(
            "공식 플래그십 스토어 정품 보장 [번역]支持 7일무조건반품 48시간 이내 발송",
            result.items[3].translated,
        )
    }

    @Test
    fun sendsAmbiguousOrUnmatchedLinesVerbatimToTranslator() = runBlocking {
        val translator = RecordingTranslator()
        val pipeline = TranslationPipeline(NoOcr, translator)

        pipeline.process(
            listOf(
                line("  已售1亿+  ", top = 0),
                line("2000+人付款 包邮", top = 200),
            ),
            width = 1080,
            height = 2340,
        )

        assertEquals(listOf("  已售1亿+  ", "包邮"), translator.received)
    }

    @Test
    fun keepsBatchCursorAlignedWhenFirstRawChunkOfMultiRawSalesLineFails() = runBlocking {
        val partialFailTranslator = object : TranslatorEngine {
            override suspend fun translateBatch(texts: List<String>): List<String> =
                texts.map { text ->
                    when (text) {
                        "学生双肩包" -> "学生双肩包"
                        "大容量防水" -> "대용량 방수"
                        "包邮" -> "무료배송"
                        else -> "[번역]$text"
                    }
                }
        }
        val failedBox = Box(0, 0, 200, 40)
        val pipeline = TranslationPipeline(NoOcr, partialFailTranslator)

        val result = pipeline.process(
            listOf(
                OcrLine("学生双肩包 500+人付款 大容量防水", failedBox),
                line("包邮", top = 200),
            ),
            width = 1080,
            height = 2340,
        )

        assertEquals(1, result.items.size)
        assertEquals("무료배송", result.items.single().translated)
        assertEquals(listOf(failedBox), result.untranslatedBoxes)
    }
}
