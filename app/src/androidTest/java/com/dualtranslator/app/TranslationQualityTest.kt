package com.dualtranslator.app

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dualtranslator.app.core.Box
import com.dualtranslator.app.core.Glossary
import com.dualtranslator.app.core.OcrLine
import com.dualtranslator.app.ocr.OcrEngine
import com.dualtranslator.app.pipeline.TranslationPipeline
import com.dualtranslator.app.translate.GlossaryTranslator
import com.dualtranslator.app.translate.MlKitTranslatorEngine
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * docs/testdata/quality/phrases.json의 60개 문구를 앱과 같은 경로로 번역해 quality.tsv에 남긴다.
 * 배지 문구만 실제 앱처럼 OcrEngine 한 줄 → TranslationPipeline으로 통과시킨다.
 */
@RunWith(AndroidJUnit4::class)
class TranslationQualityTest {

    private data class TypeStats(var passed: Int = 0, var total: Int = 0, var mustNot: Int = 0)

    @Test
    fun evaluateAllPhrases() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        // phrases.json은 androidTest assets(빌드 설정에서 docs/testdata를 연결)에 있다.
        val json = instrumentation.context.assets.open("quality/phrases.json").bufferedReader().use { it.readText() }
        val array = JSONArray(json)

        val glossary = Glossary.fromJson(
            target.assets.open("taobao_glossary.json").bufferedReader().use { it.readText() },
        )
        val engine = MlKitTranslatorEngine(target)
        val lines = mutableListOf<String>()
        val stats = linkedMapOf<String, TypeStats>()
        var emptyResults = 0
        var mustNotTotal = 0

        try {
            runCatching { engine.ensureModel() }
            val translator = GlossaryTranslator(engine, glossary)
            val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            val fakeOcr = object : OcrEngine {
                var current: OcrLine? = null
                override suspend fun recognize(bitmap: Bitmap): List<OcrLine> = listOfNotNull(current)
            }
            val pipeline = TranslationPipeline(fakeOcr, translator, glossary = glossary)

            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                val id = item.getString("id")
                val type = item.getString("type")
                val zh = item.getString("zh")
                val must = item.getJSONArray("must")
                val mustNot = item.getJSONArray("mustNot")

                val translated = if (type == "badge") {
                    fakeOcr.current = OcrLine(zh, Box(0, 0, 100, 100))
                    val result = pipeline.run(bitmap)
                    result.items.firstOrNull { it.source == zh }?.translated.orEmpty()
                } else {
                    runCatching { translator.translateBatch(listOf(zh)).firstOrNull().orEmpty() }
                        .getOrElse { "" }
                }.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ')

                var passed = 0
                for (i in 0 until must.length()) {
                    val pattern = must.getString(i)
                    val alternatives = pattern.split("|")
                    if (alternatives.any { it.isNotEmpty() && translated.contains(it) }) passed += 1
                }
                var hits = 0
                for (i in 0 until mustNot.length()) {
                    if (translated.contains(mustNot.getString(i))) hits += 1
                }
                if (translated.isEmpty()) emptyResults += 1
                mustNotTotal += hits

                val typeStats = stats.getOrPut(type) { TypeStats() }
                typeStats.passed += passed
                typeStats.total += must.length()
                typeStats.mustNot += hits

                lines += listOf(id, type, "$passed/${must.length()}", hits.toString(), zh, translated)
                    .joinToString("\t")
            }
        } finally {
            engine.close()
        }

        val summary = listOf("review", "title", "option", "badge", "notice").joinToString("\t") { type ->
            val s = stats[type] ?: TypeStats()
            val rate = if (s.total == 0) 0.0 else s.passed * 100.0 / s.total
            "$type=${s.passed}/${s.total} (${String.format("%.1f", rate)}%),mustNot=${s.mustNot}"
        }
        lines += "SUMMARY\t$summary\tmustNotTotal=$mustNotTotal"

        File(target.filesDir, "quality.tsv").writeText(lines.joinToString("\n") + "\n")

        assertEquals("번역이 빈 결과인 항목이 있음", 0, emptyResults)
        assertEquals("문구 수가 60이 아님", 60, array.length())
    }
}