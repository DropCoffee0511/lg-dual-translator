package com.dualtranslator.app

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * docs/testdata/quality/phrases.json의 구조와 ref가 뜻(must)을 지키고 금지 오역(mustNot)에
 * 걸리지 않는지 JVM에서 확인한다. 실제 번역은 기기 테스트 TranslationQualityTest가 맡는다.
 */
class QualityPhrasesTest {

    @Test
    fun phrasesFileIsCompleteAndRefSatisfiesMust() {
        val array = JSONArray(phrasesJson())
        assertEquals("문구 수가 60이 아님", 60, array.length())

        val ids = mutableSetOf<String>()
        val counts = mutableMapOf<String, Int>()
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val id = item.getString("id")
            val type = item.getString("type")
            val zh = item.getString("zh")
            val ref = item.getString("ref")
            val must = item.getJSONArray("must")
            val mustNot = item.getJSONArray("mustNot")

            assertTrue("id 중복: $id", ids.add(id))
            counts[type] = (counts[type] ?: 0) + 1
            assertTrue("문구가 비었음: $id", zh.isNotBlank() && ref.isNotBlank())
            assertTrue("must 항목 수가 1~4가 아님: $id", must.length() in 1..4)

            for (i in 0 until must.length()) {
                val pattern = must.getString(i)
                val alternatives = pattern.split("|")
                assertTrue(
                    "$id: ref에 must 없음: $pattern",
                    alternatives.any { it.isNotEmpty() && ref.contains(it) },
                )
            }
            for (i in 0 until mustNot.length()) {
                val forbidden = mustNot.getString(i)
                assertFalse("$id: ref에 금지어 있음: $forbidden", ref.contains(forbidden))
            }

            when (type) {
                "review" -> {
                    val han = zh.count { it in '\u4e00'..'\u9fff' }
                    assertTrue("$id: 후기 한자 수가 25~90이 아님: $han", han in 25..90)
                    // 중국어 문장은 '。'로 끝나므로 그 기준으로 문장 수를 센다.
                    val sentences = zh.split("。").count { it.isNotBlank() }
                    assertTrue("$id: 후기 문장 수가 2~5가 아님: $sentences", sentences in 2..5)
                }
                "notice" -> {
                    val sentences = zh.split("。").count { it.isNotBlank() }
                    assertTrue("$id: 안내 문구가 2문장 미만임: $sentences", sentences >= 2)
                }
            }
        }

        assertEquals(
            "유형별 개수가 명세와 다름",
            mapOf("review" to 18, "title" to 14, "option" to 10, "badge" to 10, "notice" to 8),
            counts,
        )
    }

    private fun phrasesJson(): String {
        val candidates = listOf(
            File("../docs/testdata/quality/phrases.json"),
            File("docs/testdata/quality/phrases.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("phrases.json을 찾지 못함: ${candidates.joinToString(", ")}")
        return file.readText()
    }
}