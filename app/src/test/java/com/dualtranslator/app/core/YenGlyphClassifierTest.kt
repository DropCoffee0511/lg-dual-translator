package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class YenGlyphClassifierTest {

    private data class Fixture(val name: String, val split: String, val mask: BooleanArray, val width: Int, val height: Int)

    private fun fixtures(): List<Fixture> {
        val dir = File("src/test/resources/yen_glyphs").takeIf { it.isDirectory }
            ?: File(javaClass.getResource("/yen_glyphs")!!.toURI())
        val files = dir.listFiles { f -> f.name.endsWith(".txt") }?.sortedBy { it.name }.orEmpty()
        assertTrue("픽스처가 있어야 한다: $dir", files.size >= 140)
        return files.map { file ->
            val lines = file.readLines().filter { it.isNotEmpty() }
            val width = lines.maxOf { it.length }
            val mask = BooleanArray(width * lines.size) { i ->
                val x = i % width
                val y = i / width
                lines.getOrNull(y)?.getOrNull(x) == '#'
            }
            Fixture(file.name, file.name.substringBefore("__"), mask, width, lines.size)
        }
    }

    private fun expectedYen(name: String): Boolean =
        name.contains("__yen.txt") || name.contains("__yen_blur.txt")

    @Test
    fun digitGlyphsAreNeverClassifiedAsYen() {
        val fixtures = fixtures().filter { !expectedYen(it.name) }
        assertTrue("4 픽스처가 있어야 한다", fixtures.isNotEmpty())
        val failures = fixtures
            .filter { YenGlyphClassifier.classify(it.mask, it.width, it.height) == YenGlyphClassifier.Result.YEN }
            .map { it.name }
        assertEquals("4를 YEN으로 판정한 픽스처: $failures", emptyList<String>(), failures)
    }

    @Test
    fun holdoutYenGlyphsAreMostlyClassifiedAsYen() {
        val fixtures = fixtures().filter { expectedYen(it.name) && it.split == "holdout" }
        assertTrue("확인용 ¥ 픽스처가 있어야 한다", fixtures.isNotEmpty())
        val yen = fixtures.count { YenGlyphClassifier.classify(it.mask, it.width, it.height) == YenGlyphClassifier.Result.YEN }
        val ratio = yen.toDouble() / fixtures.size
        println("holdout ¥ YEN 비율: $yen/${fixtures.size} = $ratio")
        assertTrue("holdout ¥ YEN 비율이 낮다: $yen/${fixtures.size}", ratio >= 0.8)
    }

    @Test
    fun firstGlyphSeparatesYenAtLineStart() {
        val yen = fixtures().first { it.name == "tune__notosanscjk__bold__24__yen.txt" }
        val digit = fixtures().first { it.name == "tune__notosanscjk__bold__24__digit.txt" }
        val line = joinSideBySide(listOf(yen, digit, digit))
        assertEquals(
            YenGlyphClassifier.Result.YEN,
            YenGlyphClassifier.classifyFirstGlyph(line.first, line.second, line.third),
        )
    }

    @Test
    fun firstGlyphSeparatesDigitAtLineStart() {
        val yen = fixtures().first { it.name == "tune__notosanscjk__bold__24__yen.txt" }
        val digit = fixtures().first { it.name == "tune__notosanscjk__bold__24__digit.txt" }
        val line = joinSideBySide(listOf(digit, yen, digit))
        assertNotEquals(
            YenGlyphClassifier.Result.YEN,
            YenGlyphClassifier.classifyFirstGlyph(line.first, line.second, line.third),
        )
    }

    @Test
    fun firstGlyphWithoutGapIsUnknown() {
        val yen = fixtures().first { it.name == "tune__notosanscjk__bold__24__yen.txt" }
        val digit = fixtures().first { it.name == "tune__notosanscjk__bold__24__digit.txt" }
        // 빈 열 없이 붙이면 첫 글자를 분리할 수 없다.
        val line = joinSideBySide(listOf(yen, digit), gap = 0)
        assertEquals(
            YenGlyphClassifier.Result.UNKNOWN,
            YenGlyphClassifier.classifyFirstGlyph(line.first, line.second, line.third),
        )
    }

    @Test
    fun tinyOrBlankMasksAreUnknown() {
        assertEquals(
            YenGlyphClassifier.Result.UNKNOWN,
            YenGlyphClassifier.classify(BooleanArray(0), 0, 0),
        )
        assertEquals(
            YenGlyphClassifier.Result.UNKNOWN,
            YenGlyphClassifier.classify(BooleanArray(10 * 10), 10, 10),
        )
        assertEquals(
            YenGlyphClassifier.Result.UNKNOWN,
            YenGlyphClassifier.classifyFirstGlyph(BooleanArray(0), 0, 0),
        )
    }

    @Test
    fun blobCountExcludesLowMarksAndLeadingNarrowFragment() {
        val yen = fixtures().first { it.name == "tune__notosanscjk__bold__24__yen.txt" }
        val digit = fixtures().first { it.name == "tune__notosanscjk__bold__24__digit.txt" }
        val dot = Fixture("dot", "test", BooleanArray(4 * 24) { i -> i / 4 >= 20 }, 4, 24)
        val fragment = Fixture("fragment", "test", BooleanArray(24) { true }, 1, 24)

        val plain = joinSideBySide(listOf(yen, digit, digit))
        assertEquals(3, YenGlyphClassifier.countGlyphBlobs(plain.first, plain.second, plain.third))

        val withDot = joinSideBySide(listOf(yen, digit, dot, digit))
        assertEquals(3, YenGlyphClassifier.countGlyphBlobs(withDot.first, withDot.second, withDot.third))

        val withFragment = joinSideBySide(listOf(fragment, yen, digit), gap = 2)
        assertEquals(2, YenGlyphClassifier.countGlyphBlobs(withFragment.first, withFragment.second, withFragment.third))
    }

    @Test
    fun leadingNarrowFragmentIsSkippedButRealOneIsNot() {
        val yen = fixtures().first { it.name == "tune__notosanscjk__bold__24__yen.txt" }
        val digit = fixtures().first { it.name == "tune__notosanscjk__bold__24__digit.txt" }
        val fragment = Fixture("fragment", "test", BooleanArray(24) { true }, 1, 24)

        val withFragment = joinSideBySide(listOf(fragment, yen, digit), gap = 2)
        assertEquals(
            YenGlyphClassifier.Result.YEN,
            YenGlyphClassifier.classifyFirstGlyph(withFragment.first, withFragment.second, withFragment.third),
        )
        val withoutFragment = joinSideBySide(listOf(yen, digit))
        assertEquals(
            YenGlyphClassifier.extractFirstGlyph(withoutFragment.first, withoutFragment.second, withoutFragment.third)?.width,
            YenGlyphClassifier.extractFirstGlyph(withFragment.first, withFragment.second, withFragment.third)?.width,
        )

        // 진짜 1(높이 24에서 폭 3 = 12.5%)은 건너뛰지 않는다.
        val oneWide = Fixture("one", "test", BooleanArray(3 * 24) { true }, 3, 24)
        val withOne = joinSideBySide(listOf(oneWide, digit))
        assertEquals(
            3,
            YenGlyphClassifier.extractFirstGlyph(withOne.first, withOne.second, withOne.third)?.width,
        )

        // 경계: 높이 20에서 폭 2는 정확히 10%라 건너뛰지 않는다.
        val oneExact = Fixture("one", "test", BooleanArray(2 * 20) { true }, 2, 20)
        val digit20 = Fixture("digit", "test", BooleanArray(10 * 20) { true }, 10, 20)
        val exactLine = joinSideBySide(listOf(oneExact, digit20))
        assertEquals(
            2,
            YenGlyphClassifier.extractFirstGlyph(exactLine.first, exactLine.second, exactLine.third)?.width,
        )
    }

    @Test
    fun correctedBarePriceTextUsesGlyphBlobCountAgainstDigitCount() {
        val yen = fixtures().first { it.name == "tune__notosanscjk__bold__24__yen.txt" }
        val digit = fixtures().first { it.name == "tune__notosanscjk__bold__24__digit.txt" }
        val dot = Fixture("dot", "test", BooleanArray(4 * 24) { i -> i / 4 >= 20 }, 4, 24)

        fun corrected(parts: List<Fixture>, text: String, gap: Int = 3): String? {
            val line = joinSideBySide(parts, gap = gap)
            return YenGlyphClassifier.correctedBarePriceText(line.first, line.second, line.third, text)
        }

        // 덩어리 수 == 읽은 자릿수: ¥를 4로 읽은 것이라 4를 떼고 ¥를 붙인다.
        assertEquals("¥299", corrected(listOf(yen, digit, digit, digit), "4299"))
        assertEquals("¥39.9", corrected(listOf(yen, digit, digit, dot, digit), "439.9"))
        // 덩어리 수 == 자릿수 + 1: ¥가 빠진 것이므로 숫자는 그대로 두고 ¥만 붙인다.
        assertEquals("¥4299", corrected(listOf(yen, digit, digit, digit, digit), "4299"))
        assertEquals("¥400", corrected(listOf(yen, digit, digit, digit), "400"))
        // 첫 글자가 진짜 숫자이면 화소 규칙을 적용하지 않는다.
        assertEquals(null, corrected(listOf(digit, digit, digit, digit), "4299"))
        // 글자가 붙어 셀 수 없거나 起가 붙으면 기존 동작을 그대로 둔다.
        assertEquals(null, corrected(listOf(yen, digit, digit, digit), "4299", gap = 0))
        assertEquals(null, corrected(listOf(yen, digit, digit, digit), "4299起"))
    }

    private fun loadMask(file: File): Triple<BooleanArray, Int, Int> {
        val lines = file.readLines().filter { it.isNotEmpty() }
        val width = lines.maxOf { it.length }
        val mask = BooleanArray(width * lines.size) { i ->
            val x = i % width
            val y = i / width
            lines.getOrNull(y)?.getOrNull(x) == '#'
        }
        return Triple(mask, width, lines.size)
    }

    private fun pngMask(name: String): Triple<BooleanArray, Int, Int> {
        val dir = File("src/test/resources/yen_glyphs/png").takeIf { it.isDirectory }
            ?: File(javaClass.getResource("/yen_glyphs/png")!!.toURI())
        return loadMask(File(dir, "$name.txt"))
    }

    private fun priceFixtures(): List<Pair<File, String>> {
        val dir = File("src/test/resources/yen_glyphs/prices").takeIf { it.isDirectory }
            ?: File(javaClass.getResource("/yen_glyphs/prices")!!.toURI())
        val files = dir.listFiles { f -> f.name.endsWith(".txt") }?.sortedBy { it.name }.orEmpty()
        assertTrue("가격 문자열 픽스처가 있어야 한다: $dir", files.size >= 336)
        return files.map { file ->
            var drawn = file.name.removeSuffix(".txt").substringAfterLast("__")
            if (drawn.startsWith("yen")) drawn = "¥" + drawn.removePrefix("yen")
            drawn = drawn.replace("_", ".")
            if (drawn.endsWith("qi")) drawn = drawn.dropLast(2) + "起"
            file to drawn
        }
    }

    @Test
    fun pngFixturesWithTouchingYenAndFourAreRecoveredExactly() {
        val yen459 = pngMask("yen459")
        assertEquals(
            "¥459",
            YenGlyphClassifier.correctedBarePriceText(yen459.first, yen459.second, yen459.third, "4459"),
        )
        assertEquals(
            "¥459",
            YenGlyphClassifier.correctedBarePriceText(yen459.first, yen459.second, yen459.third, "459"),
        )

        val yen299 = pngMask("yen299")
        assertEquals(
            "¥299",
            YenGlyphClassifier.correctedBarePriceText(yen299.first, yen299.second, yen299.third, "4299"),
        )

        val yen39_9 = pngMask("yen39_9")
        assertEquals(
            "¥39.9",
            YenGlyphClassifier.correctedBarePriceText(yen39_9.first, yen39_9.second, yen39_9.third, "39.9"),
        )
    }

    @Test
    fun priceMatrixNeverShrinksAmountInEitherReading() {
        var exact = 0
        var total = 0
        val failures = mutableListOf<String>()
        for ((file, drawn) in priceFixtures()) {
            val mask = loadMask(file)
            val amount = drawn.removePrefix("¥").removeSuffix("起")
            val suffix = if (drawn.endsWith("起")) "起" else ""
            val readings = if (drawn.startsWith("¥")) {
                listOf("4$amount$suffix", "$amount$suffix")
            } else {
                listOf(drawn, "4$drawn")
            }
            for (reading in readings) {
                val result = YenGlyphClassifier.correctedBarePriceText(
                    mask.first, mask.second, mask.third, reading,
                )
                if (drawn.startsWith("¥")) {
                    total++
                    if (result == drawn) exact++
                } else if (result != null) {
                    // 기호 없는 진짜 가격은 화소 교정을 타지 않아야 금액이 줄지 않는다.
                    failures += "${file.name} drawn=$drawn reading=$reading result=$result"
                }
                val resultAmount = result?.removePrefix("¥")?.removeSuffix("起")
                if (result != null && resultAmount != amount) {
                    failures += "${file.name} drawn=$drawn reading=$reading result=$result"
                }
            }
        }
        val ratio = exact.toDouble() / total
        println("가격 행렬 정확히 교정: $exact/$total = $ratio")
        assertEquals("금액이 줄어든(또는 달라진) 읽기: $failures", emptyList<String>(), failures)
        assertTrue("정확히 교정되는 비율이 낮다: $exact/$total", ratio >= 0.7)
    }

    @Test
    fun correctedBarePriceTextHandlesQiSuffixAndTrailingFragment() {
        val yen = fixtures().first { it.name == "tune__notosanscjk__bold__24__yen.txt" }
        val digit = fixtures().first { it.name == "tune__notosanscjk__bold__24__digit.txt" }
        val fragment = Fixture("fragment", "test", BooleanArray(24) { true }, 1, 24)

        // 오른쪽 끝 1px 조각은 글자로 세지 않는다.
        val trailing = joinSideBySide(listOf(yen, digit, digit, digit, fragment), gap = 2)
        assertEquals(
            4,
            YenGlyphClassifier.countGlyphBlobs(trailing.first, trailing.second, trailing.third),
        )
        assertEquals(
            "¥299",
            YenGlyphClassifier.correctedBarePriceText(trailing.first, trailing.second, trailing.third, "4299"),
        )

        // 起를 포함한 가격도 두 읽기 모두 금액이 그대로 복원된다.
        val dir = File("src/test/resources/yen_glyphs/prices").takeIf { it.isDirectory }
            ?: File(javaClass.getResource("/yen_glyphs/prices")!!.toURI())
        val qi299 = loadMask(File(dir, "notosanscjk__bold__24__yen299qi.txt"))
        assertEquals(
            "¥299起",
            YenGlyphClassifier.correctedBarePriceText(qi299.first, qi299.second, qi299.third, "4299起"),
        )
        assertEquals(
            "¥299起",
            YenGlyphClassifier.correctedBarePriceText(qi299.first, qi299.second, qi299.third, "299起"),
        )
    }

    @Test
    fun firstGlyphColumnRangeCoversSplitYenInPngAndPlainFirstGlyph() {
        val yen = fixtures().first { it.name == "tune__notosanscjk__bold__24__yen.txt" }
        val digit = fixtures().first { it.name == "tune__notosanscjk__bold__24__digit.txt" }
        val plain = joinSideBySide(listOf(yen, digit, digit))
        val plainRange = YenGlyphClassifier.firstGlyphColumnRange(plain.first, plain.second, plain.third)
        assertEquals(1, plainRange?.first)
        assertEquals(18, plainRange?.second)

        // PNG ¥459는 ¥와 4가 붙어 있어 골짜기에서 나눈 ¥ 부분만 범위로 잡는다.
        val png = pngMask("yen459")
        val pngRange = YenGlyphClassifier.firstGlyphColumnRange(png.first, png.second, png.third)
        assertEquals(1, pngRange?.first)
        val pngWidth = (pngRange?.second ?: 0) - (pngRange?.first ?: 0)
        assertTrue("나눈 ¥ 폭이 글자 하나 수준이어야 함: $pngWidth", pngWidth in 28..44)
    }

    @Test
    fun textAwareFirstGlyphRangeUsesSameSegmentationAsDecisionForQiPrices() {
        val dir = File("src/test/resources/yen_glyphs/qi").takeIf { it.isDirectory }
            ?: File(javaClass.getResource("/yen_glyphs/qi")!!.toURI())

        // ¥4519起: 지우는 범위는 ¥만이어야 하고(합친 ¥4 전체가 아님), 금액이 줄면 안 된다.
        val ls24 = loadMask(File(dir, "liberationsans__bold__24__yen4519qi.txt"))
        val range = YenGlyphClassifier.firstGlyphColumnRange(ls24.first, ls24.second, ls24.third, "4519起")
        assertEquals(1, range?.first)
        assertEquals(18, range?.second)

        val misread = YenGlyphClassifier.correctedBarePriceText(
            ls24.first, ls24.second, ls24.third, "44519起",
        )
        assertTrue(
            "미스리드 읽기에서 금액이 줄면 안 됨: $misread",
            misread == null || misread.removePrefix("¥").removeSuffix("起") == "4519",
        )

        // ¥4129起: ¥와 4가 붙은 첫 덩어리(폭 24) 중 ¥ 부분만 범위로 잡는다.
        val ns16 = loadMask(File(dir, "notosans__bold__16__yen4129qi.txt"))
        val mergedRange = YenGlyphClassifier.firstGlyphColumnRange(ns16.first, ns16.second, ns16.third, "4129起")
        assertTrue("합친 ¥4 전체를 지우면 안 됨: $mergedRange", mergedRange != null && mergedRange.second - mergedRange.first < 24)
        assertTrue("¥ 부분은 잡아야 함: $mergedRange", mergedRange != null && mergedRange.second - mergedRange.first >= 4)
    }

    private fun joinSideBySide(parts: List<Fixture>, gap: Int = 3): Triple<BooleanArray, Int, Int> {
        val height = parts.maxOf { it.height }
        val width = parts.sumOf { it.width } + gap * (parts.size - 1)
        val mask = BooleanArray(width * height)
        var offsetX = 0
        for (part in parts) {
            for (y in 0 until part.height) {
                for (x in 0 until part.width) {
                    if (part.mask[x + y * part.width]) {
                        mask[(offsetX + x) + y * width] = true
                    }
                }
            }
            offsetX += part.width + gap
        }
        return Triple(mask, width, height)
    }
}
