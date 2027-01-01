package com.dualtranslator.app.core

import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayLayoutTest {

    /** 글자 하나가 크기×크기인 가짜 글꼴. 폭에 맞춰 줄바꿈한 크기를 돌려준다. */
    private fun measurer(vararg lengths: Int) = { index: Int, size: Float, maxWidth: Int ->
        val perLine = (maxWidth / size).toInt().coerceAtLeast(1)
        val lines = ceil(lengths[index] / perLine.toFloat()).toInt()
        OverlayLayout.Size(ceil(minOf(lengths[index], perLine) * size).toInt(), ceil(lines * size).toInt())
    }

    private fun place(boxes: List<Box>, vararg lengths: Int) = OverlayLayout.place(
        boxes, 1000, 2000, preferredSize = 40f, minSize = 20f, maxSize = 80f, measure = measurer(*lengths),
    )

    private fun overlaps(a: Box, b: Box) =
        a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    @Test
    fun keepsBoxWhenTextAlreadyFits() {
        val box = Box(100, 100, 400, 140)
        val placed = place(listOf(box), 5).single()
        assertEquals(box, placed.box)
        assertEquals(40f, placed.textSize)
        assertFalse(placed.truncated)
    }

    @Test
    fun usesLargerTextInsideLargeTitleBox() {
        val box = Box(100, 100, 700, 200)
        val placed = place(listOf(box), 4).single()
        assertEquals(box, placed.box)
        assertTrue("제목 글자가 커지지 않음: $placed", placed.textSize > 60f)
    }

    @Test
    fun growsIntoEmptySpaceOnTheRight() {
        val placed = place(listOf(Box(100, 100, 200, 140)), 10).single()
        assertEquals(Box(100, 100, 500, 140), placed.box)
        assertEquals(40f, placed.textSize)
    }

    @Test
    fun growsLeftAtRightEdge() {
        val placed = place(listOf(Box(920, 100, 1000, 140)), 10).single()
        assertEquals(Box(600, 100, 1000, 140), placed.box)
    }

    @Test
    fun shrinksTextInsteadOfCoveringTheBoxBelow() {
        // 옆과 아래가 막힌 칸: 40이면 두 줄이라 아래를 덮는다.
        val boxes = listOf(Box(0, 100, 200, 140), Box(200, 100, 1000, 140), Box(0, 150, 1000, 190))
        val placed = place(boxes, 8, 3, 3)
        assertTrue("글자가 줄지 않음: ${placed[0]}", placed[0].textSize < 40f)
        assertFalse(placed[0].truncated)
        assertTrue(placed[0].box.bottom <= 150)
    }

    @Test
    fun truncatesAtMinimumSizeWhenNoRoomIsLeft() {
        val boxes = listOf(Box(0, 100, 200, 140), Box(200, 100, 1000, 140), Box(0, 150, 1000, 190))
        val placed = place(boxes, 200, 3, 3)
        assertTrue(placed[0].truncated)
        assertEquals(20f, placed[0].textSize)
        assertTrue(placed[0].box.bottom <= 150)
    }

    @Test
    fun denseGridNeverOverlaps() {
        val boxes = (0 until 12).flatMap { row ->
            (0 until 4).map { col -> Box(col * 250 + 20, row * 90 + 10, col * 250 + 120, row * 90 + 45) }
        }
        val lengths = IntArray(boxes.size) { 3 + (it * 7) % 23 }
        val placed = place(boxes, *lengths)
        for (i in placed.indices) {
            assertTrue("원문을 다 가리지 못함: $i", placed[i].box.let { it.left <= boxes[i].left && it.right >= boxes[i].right })
            assertTrue(placed[i].box.right <= 1000 && placed[i].box.bottom <= 2000)
            for (j in 0 until i) assertFalse("$i 와 $j 겹침", overlaps(placed[i].box, placed[j].box))
        }
    }

    @Test
    fun slightlyOverlappingOcrLinesDoNotGrowIntoEachOther() {
        val boxes = listOf(Box(0, 100, 300, 142), Box(0, 138, 300, 180))
        val placed = place(boxes, 40, 4)
        assertEquals(142, placed[0].box.bottom)
    }

    @Test
    fun doesNotGrowOverNeighborThatAlreadyOverlaps() {
        val boxes = listOf(Box(100, 100, 300, 140), Box(150, 110, 700, 150))
        val placed = place(boxes, 30, 3)
        assertEquals(100 to 300, placed[0].box.left to placed[0].box.right)
    }

    @Test
    fun textDoesNotExceedSourceTextSize() {
        val boxes = listOf(Box(0, 100, 300, 130), Box(0, 400, 600, 500))
        val placed = OverlayLayout.place(
            boxes, 1000, 2000, preferredSize = 40f, minSize = 20f, maxSize = 80f,
            sourceLineHeight = { boxes[it].height }, measure = measurer(4, 4),
        )
        assertTrue("작은 원문보다 큼: ${placed[0]}", placed[0].textSize <= 30f)
        assertTrue("큰 제목이 작아짐: ${placed[1]}", placed[1].textSize > 60f)
    }

    @Test
    fun leftTranslationDoesNotCoverRightUntranslatedObstacleButIgnoresSelfDuplicate() {
        // 오른쪽 가격 자리(240..320)가 untranslatedBoxes에만 있을 때 왼쪽 번역 상자가 덮지 않는다.
        val leftBox = Box(40, 100, 140, 140)
        val rightUntranslatedPrice = Box(240, 100, 320, 140)
        // 왼쪽 박스 자신과 절반 이상 겹치는 OCR 중복 장애물(60..135)은 무시해야 240까지 넓힐 수 있다.
        val selfDuplicate = Box(60, 102, 135, 138)
        val bottomStop = Box(0, 145, 1000, 185)

        val placed = OverlayLayout.place(
            boxes = listOf(leftBox),
            canvasWidth = 1000,
            canvasHeight = 2000,
            preferredSize = 40f,
            minSize = 20f,
            maxSize = 80f,
            obstacles = listOf(rightUntranslatedPrice, selfDuplicate, bottomStop),
            measure = measurer(6),
        ).single()

        assertFalse("오른쪽 미번역 가격 자리를 덮음: ${placed.box}", overlaps(placed.box, rightUntranslatedPrice))
        assertTrue("자기 중복 장애물을 무시하고 빈 공간으로 넓혀야 함: ${placed.box}", placed.box.right in 141..240)
        assertFalse(placed.truncated)
    }

    @Test
    fun staysInsideCellWhenShrinkingTo70PercentFitsAndExpandsBeyondWhenItCannot() {
        // 칸 [100, 330) (폭 230), 아래(145)는 막혀 한 줄만 가능.
        // 7글자는 size=40이면 280px(>230)이라 안 들어가지만, 70%(28px)까지 줄이면 7*32.8=230px 이하로 칸 안에 들어간다.
        val box = Box(100, 100, 180, 140)
        val bottomStop = Box(0, 145, 1000, 185)
        val inCell = OverlayLayout.place(
            boxes = listOf(box),
            canvasWidth = 1000,
            canvasHeight = 2000,
            preferredSize = 40f,
            minSize = 20f,
            maxSize = 80f,
            obstacles = listOf(bottomStop),
            cellBounds = { 100 to 330 },
            measure = measurer(7),
        ).single()
        assertTrue("칸 경계(330)를 넘으면 안 됨: ${inCell.box}", inCell.box.left >= 100 && inCell.box.right <= 330)
        assertTrue("preferredSize의 70% 이상이어야 함: ${inCell.textSize}", inCell.textSize >= 28f)
        assertFalse(inCell.truncated)

        // 12글자는 70%(28px -> 336px > 230px)로도 한 줄 칸에 안 들어가므로 이웃/장애물 범위로 넓힌다.
        val expanded = OverlayLayout.place(
            boxes = listOf(box),
            canvasWidth = 1000,
            canvasHeight = 2000,
            preferredSize = 40f,
            minSize = 20f,
            maxSize = 80f,
            obstacles = listOf(bottomStop),
            cellBounds = { 100 to 330 },
            measure = measurer(12),
        ).single()
        assertTrue("칸에 안 들어가면 밖으로 넓혀야 함: ${expanded.box}", expanded.box.right > 330)
        assertFalse(expanded.truncated)
    }

    @Test
    fun threeNarrow138pxCouponsWith17pxGapUseShortPriceWithoutOverlapping() {
        // 좁은 쿠폰 3칸(각 138px, 간격 17px): [40, 178), [195, 333), [350, 488)
        val cells = listOf(40 to 178, 195 to 333, 350 to 488)
        val boxes = cells.map { (l, r) -> Box(l + 30, 300, r - 30, 340) }
        val bottomStop = Box(0, 346, 1080, 390)
        val fullLengths = intArrayOf(15, 16, 16) // "¥464 (약 90,480원)" 전체 표기
        val shortLengths = intArrayOf(6, 7, 7) // "6,825원", "24,960원", "90,480원" 원화 단독 표기

        val placed = OverlayLayout.place(
            boxes = boxes,
            canvasWidth = 1080,
            canvasHeight = 2340,
            preferredSize = 36f,
            minSize = 18f,
            maxSize = 54f,
            obstacles = listOf(bottomStop),
            cellBounds = { cells[it] },
            shortMeasure = { idx, size, maxW -> measurer(*shortLengths)(idx, size, maxW) },
            measure = measurer(*fullLengths),
        )

        assertEquals(3, placed.size)
        for (i in placed.indices) {
            assertTrue("쿠폰 $i 가 원화 단독 표기로 전환되어야 함", placed[i].shortText)
            assertFalse("쿠폰 $i 가 잘리면 안 됨", placed[i].truncated)
            for (j in 0 until i) {
                assertFalse("쿠폰 $i 와 $j 상자가 겹침: ${placed[i].box} vs ${placed[j].box}", overlaps(placed[i].box, placed[j].box))
            }
        }
    }

    @Test
    fun prefersSpillingOverSplittingWordsButSplitsWhenThereIsNoRoom() {
        // 한 줄이면 160px, 그보다 좁으면 낱말 중간에서 두 줄이 되는 글.
        val measure = { _: Int, _: Float, maxWidth: Int ->
            if (maxWidth >= 160) OverlayLayout.Size(160, 30) else OverlayLayout.Size(maxWidth, 60, splitsWord = true)
        }
        val box = Box(100, 100, 200, 140)
        fun place(vararg obstacles: Box) = OverlayLayout.place(
            listOf(box), 1000, 1000, 30f, 20f, 40f,
            obstacles = obstacles.toList(),
            cellBounds = { 100 to 210 },
            measure = measure,
        ).single()

        val roomy = place()
        assertEquals(160, roomy.box.width)
        assertEquals(40, roomy.box.height)

        val tight = place(Box(0, 100, 95, 140), Box(215, 100, 400, 140))
        assertTrue(!tight.truncated && tight.box.left >= 100 && tight.box.right <= 210)
        assertEquals(60, tight.box.height)
    }

    @Test
    fun textScaleAppliesMultipliersAndRelaxesSourceRatioForLargeWithoutOverlapping() {
        assertEquals(OverlayLayout.TextScale.SMALL, OverlayLayout.TextScale.fromId("small"))
        assertEquals(OverlayLayout.TextScale.NORMAL, OverlayLayout.TextScale.fromId("normal"))
        assertEquals(OverlayLayout.TextScale.LARGE, OverlayLayout.TextScale.fromId("large"))
        assertEquals(OverlayLayout.TextScale.NORMAL, OverlayLayout.TextScale.fromId(null))
        assertEquals(OverlayLayout.TextScale.NORMAL, OverlayLayout.TextScale.fromId("unknown"))

        val roomyBox = Box(100, 100, 500, 150)
        fun placedAt(scale: OverlayLayout.TextScale, lineHeight: Int? = null) = OverlayLayout.place(
            boxes = listOf(roomyBox),
            canvasWidth = 1000,
            canvasHeight = 2000,
            preferredSize = 40f,
            minSize = 20f,
            maxSize = 80f,
            sourceLineHeight = lineHeight?.let { h -> { h } },
            textScale = scale,
            measure = measurer(4),
        ).single()

        assertEquals(34f, placedAt(OverlayLayout.TextScale.SMALL).textSize, 0.01f)
        assertEquals(40f, placedAt(OverlayLayout.TextScale.NORMAL).textSize, 0.01f)
        assertEquals(48f, placedAt(OverlayLayout.TextScale.LARGE).textSize, 0.01f)

        // 크게(1.2배)에서는 SOURCE_TEXT_RATIO 상한을 0.82 -> 1.0까지 풀어 원문 줄 높이만큼 커질 수 있다.
        val normalCapped = placedAt(OverlayLayout.TextScale.NORMAL, lineHeight = 40)
        val largeRelaxed = placedAt(OverlayLayout.TextScale.LARGE, lineHeight = 40)
        assertEquals(32.8f, normalCapped.textSize, 0.05f)
        assertEquals(40f, largeRelaxed.textSize, 0.05f)

        // 최소 크기(말줄임)에도 0.85 / 1.0 / 1.2 배율이 적용된다.
        val cramped = listOf(Box(0, 100, 160, 140), Box(160, 100, 1000, 140), Box(0, 145, 1000, 190))
        fun minPlacedAt(scale: OverlayLayout.TextScale) = OverlayLayout.place(
            boxes = cramped,
            canvasWidth = 1000,
            canvasHeight = 2000,
            preferredSize = 40f,
            minSize = 20f,
            maxSize = 80f,
            textScale = scale,
            measure = measurer(200, 3, 3),
        )[0]
        assertEquals(17f, minPlacedAt(OverlayLayout.TextScale.SMALL).textSize, 0.01f)
        assertEquals(20f, minPlacedAt(OverlayLayout.TextScale.NORMAL).textSize, 0.01f)
        assertEquals(24f, minPlacedAt(OverlayLayout.TextScale.LARGE).textSize, 0.01f)

        // 크게에서도 밀집 격자 항목끼리 절대 겹치지 않아야 한다.
        val gridBoxes = (0 until 10).flatMap { row ->
            (0 until 4).map { col -> Box(col * 250 + 20, row * 80 + 10, col * 250 + 120, row * 80 + 46) }
        }
        val lengths = IntArray(gridBoxes.size) { 4 + (it * 7) % 21 }
        val gridPlaced = OverlayLayout.place(
            boxes = gridBoxes,
            canvasWidth = 1000,
            canvasHeight = 2000,
            preferredSize = 40f,
            minSize = 20f,
            maxSize = 80f,
            sourceLineHeight = { gridBoxes[it].height },
            textScale = OverlayLayout.TextScale.LARGE,
            measure = measurer(*lengths),
        )
        for (i in gridPlaced.indices) {
            for (j in 0 until i) {
                assertFalse("크게에서 $i 와 $j 겹침", overlaps(gridPlaced[i].box, gridPlaced[j].box))
            }
        }
    }

    @Test
    fun capsOutlierTextSizeAbove115PercentOfSimilarHeightClusterMedianWithoutGrowingSmallerItems() {
        // 원문 줄 높이가 비슷한(±12%: 38, 40, 42, 40) 일반 항목 4개 + 큰 제목(90) 1개.
        // 앞 3개는 옆·아래가 좁아 줄어들고, 4번째는 자리가 넓어 원래 큰 글자가 나오지만 중앙값의 1.15배로 낮춰진다.
        val boxes = listOf(
            Box(0, 100, 180, 138),
            Box(0, 200, 180, 240),
            Box(0, 300, 180, 342),
            Box(0, 400, 500, 440),
            Box(0, 600, 700, 690),
        )
        val stops = listOf(
            Box(180, 100, 1000, 138), Box(0, 142, 1000, 170),
            Box(180, 200, 1000, 240), Box(0, 244, 1000, 270),
            Box(180, 300, 1000, 342), Box(0, 346, 1000, 370),
        )
        val lineHeights = intArrayOf(38, 40, 42, 40, 90)
        val placed = OverlayLayout.place(
            boxes = boxes,
            canvasWidth = 1000,
            canvasHeight = 2000,
            preferredSize = 40f,
            minSize = 20f,
            maxSize = 80f,
            obstacles = stops,
            sourceLineHeight = { lineHeights[it] },
            measure = measurer(8, 8, 8, 3, 4),
        )

        val smallSizes = listOf(placed[0].textSize, placed[1].textSize, placed[2].textSize).sorted()
        assertTrue("좁은 항목들은 25px 안팎으로 줄어야 함: $smallSizes", smallSizes.last() < 26f)
        // 4개 무리의 배치 직후 중앙값은 (smallSizes[1] + smallSizes[2]) / 2 이므로 4번째 항목은 그 1.15배로 낮아져야 한다.
        val expectedMedian = (smallSizes[1] + smallSizes[2]) / 2f
        assertEquals(expectedMedian * 1.15f, placed[3].textSize, 0.05f)
        // 작은 항목들은 키우지 않는다.
        assertTrue(placed[0].textSize < expectedMedian * 1.05f)
        // 줄 높이가 90인 제목은 ±12% 밖이므로 낮아지지 않는다.
        assertTrue("큰 제목이 본문 무리에 끌려 작아지면 안 됨: ${placed[4]}", placed[4].textSize > 60f)
    }

    @Test
    fun harmonizesPriceOnlyItemsInSeparateClusterFromRegularText() {
        // 일반 문구 3개는 좁아서 약 22px로 줄어들고, 같은 줄 높이(40)의 가격 전용 항목 1개는 여유가 있다.
        // 가격 전용 항목은 따로 묶이므로 일반 문구 중앙값 때문에 줄어들지 않아야 한다.
        val boxes = listOf(
            Box(0, 100, 180, 140),
            Box(0, 200, 180, 240),
            Box(0, 300, 180, 340),
            Box(0, 400, 400, 440),
        )
        val stops = listOf(
            Box(180, 100, 1000, 140), Box(0, 144, 1000, 170),
            Box(180, 200, 1000, 240), Box(0, 244, 1000, 270),
            Box(180, 300, 1000, 340), Box(0, 344, 1000, 370),
        )
        val placed = OverlayLayout.place(
            boxes = boxes,
            canvasWidth = 1000,
            canvasHeight = 2000,
            preferredSize = 40f,
            minSize = 20f,
            maxSize = 80f,
            obstacles = stops,
            sourceLineHeight = { 40 },
            isPriceOnly = { it == 3 },
            measure = measurer(8, 8, 8, 4),
        )
        assertEquals(32.8f, placed[3].textSize, 0.05f)

        // 반대로 가격 전용 항목끼리 여러 개일 때는 가격 전용 무리 안에서 1.15배 상한이 적용된다.
        val pricePlaced = OverlayLayout.place(
            boxes = boxes,
            canvasWidth = 1000,
            canvasHeight = 2000,
            preferredSize = 40f,
            minSize = 20f,
            maxSize = 80f,
            obstacles = stops,
            sourceLineHeight = { 40 },
            isPriceOnly = { true },
            measure = measurer(8, 8, 8, 4),
        )
        val priceSmall = listOf(pricePlaced[0].textSize, pricePlaced[1].textSize, pricePlaced[2].textSize).sorted()
        val priceMedian = (priceSmall[1] + priceSmall[2]) / 2f
        assertEquals(priceMedian * 1.15f, pricePlaced[3].textSize, 0.05f)
    }

    @Test
    fun eraseBoxesScalesWithSourceLineHeightAndRespectsNeighborsUntranslatedAndPriceHintsClearance() {
        // 1) 고립된 작은 줄(높이 20 -> 12%=2.4 -> 최소 3px)과 큰 줄(높이 60 -> 12%=7px)
        val small = Box(100, 100, 200, 120)
        val large = Box(100, 300, 300, 360)
        val isolated = OverlayLayout.eraseBoxes(
            boxes = listOf(small, large),
            canvasWidth = 1000,
            canvasHeight = 2000,
            sourceLineHeight = { if (it == 0) 20 else 60 },
        )
        assertEquals(Box(97, 97, 203, 123), isolated[0])
        assertEquals(Box(93, 293, 307, 367), isolated[1])

        // 2) 이웃 원문 박스와 untranslatedBoxes(가로·세로·대각선)는 침범하지 않고 자기 중복 장애물은 무시한다.
        val target = Box(100, 200, 200, 260) // 줄 높이 60 -> 기본 여백 7px
        val rightNeighbor = Box(204, 200, 300, 260) // 오른쪽 4px 간격
        val bottomUntranslated = Box(120, 262, 180, 290) // 아래 2px 간격
        val diagUntranslated = Box(94, 194, 98, 198) // 왼쪽 위 모서리 대각선 장애물
        val selfDuplicate = Box(105, 205, 195, 255) // 절반 이상 겹치는 자기 중복
        val clamped = OverlayLayout.eraseBoxes(
            boxes = listOf(target, rightNeighbor),
            canvasWidth = 1000,
            canvasHeight = 2000,
            obstacles = listOf(bottomUntranslated, diagUntranslated, selfDuplicate),
            sourceLineHeight = { 60 },
        )
        val targetErase = clamped[0]
        assertTrue("원문 박스를 다 덮어야 함: $targetErase", targetErase.left <= target.left && targetErase.right >= target.right && targetErase.top <= target.top && targetErase.bottom >= target.bottom)
        assertFalse("오른쪽 이웃 원문 박스를 침범함: $targetErase", overlaps(targetErase, rightNeighbor))
        assertFalse("아래 미번역 박스를 침범함: $targetErase", overlaps(targetErase, bottomUntranslated))
        assertFalse("대각선 미번역 박스를 침범함: $targetErase", overlaps(targetErase, diagUntranslated))
        assertEquals(204, targetErase.right)
        assertEquals(262, targetErase.bottom)

        // 3) PriceHints의 NEIGHBOR_CLEARANCE_PX(3px) 가정과 어긋나지 않는지 확인
        val leftWord = Box(60, 486, 100, 536)
        val digits = Box(125, 486, 175, 536) // 줄 높이 50 -> 여백 6px
        val widenedPrice = PriceHints.includeMissedSymbol(digits, listOf(leftWord, digits))
        assertEquals(103, widenedPrice.left) // PriceHints는 leftWord.right(100) + 3 = 103까지만 넓힘
        val priceErases = OverlayLayout.eraseBoxes(
            boxes = listOf(widenedPrice),
            canvasWidth = 1000,
            canvasHeight = 2000,
            obstacles = listOf(leftWord),
            sourceLineHeight = { 50 },
        )
        // 지우기 영역은 100..103의 3px 틈(빠진 ¥ 자리)은 지우되 leftWord(60..100)는 1px도 침범하지 않는다.
        assertEquals(100, priceErases[0].left)
        assertFalse(overlaps(priceErases[0], leftWord))
    }

    @Test
    fun eraseBoxesDoesNotExpandMarginIntoHalfOverlappingUntranslatedBoxes() {
        // 번역 (0,0,200,40), 미번역 (150,30,190,50): 미번역 면적 800 중 400(50%)이 번역 박스와 겹친다.
        // 원래 박스 영역(0..200, 0..40)은 지우되, 늘린 여백이 y=40 아래 미번역 영역으로 새로 들어가면 안 된다.
        val translated = Box(0, 0, 200, 40)
        val halfOverlappingBelow = Box(150, 30, 190, 50)
        val erased = OverlayLayout.eraseBoxes(
            boxes = listOf(translated),
            canvasWidth = 1000,
            canvasHeight = 2000,
            obstacles = listOf(halfOverlappingBelow),
            sourceLineHeight = { 40 },
        ).single()

        assertTrue(
            "원래 박스 영역은 그대로 지워야 함: $erased",
            erased.left <= 0 && erased.top <= 0 && erased.right >= 200 && erased.bottom >= 40,
        )
        assertEquals("y=40 아래 미번역 영역으로 넓히면 안 됨: $erased", 40, erased.bottom)
        assertEquals("미번역이 없는 오른쪽(200..205)은 여백을 유지해야 함: $erased", 205, erased.right)

        // 오른쪽으로 삐져나온 절반 겹침 미번역 박스도 x=200 오른쪽으로 새로 침범하면 안 된다.
        val halfOverlappingRight = Box(190, 10, 210, 30)
        val erasedRight = OverlayLayout.eraseBoxes(
            boxes = listOf(translated),
            canvasWidth = 1000,
            canvasHeight = 2000,
            obstacles = listOf(halfOverlappingRight),
            sourceLineHeight = { 40 },
        ).single()
        assertEquals(200, erasedRight.right)
        assertEquals(45, erasedRight.bottom)
    }

    @Test
    fun smallScaleAlsoShrinksItemsCappedBySourceLineHeightWhileKeepingMinFloorAndNormalIdentical() {
        // preferredSize=40, minSize=20, 원문 줄 높이=40:
        // 보통은 40 * 0.82 = 32.8로 상한에 걸리고, 작게는 상한에도 0.85를 곱해 27.88로 실제로 작아져야 한다.
        val box = Box(100, 100, 500, 150)
        fun placedAt(scale: OverlayLayout.TextScale, lineH: Int) = OverlayLayout.place(
            boxes = listOf(box),
            canvasWidth = 1000,
            canvasHeight = 2000,
            preferredSize = 40f,
            minSize = 20f,
            maxSize = 80f,
            sourceLineHeight = { lineH },
            textScale = scale,
            measure = measurer(4),
        ).single()

        val normal = placedAt(OverlayLayout.TextScale.NORMAL, lineH = 40)
        val small = placedAt(OverlayLayout.TextScale.SMALL, lineH = 40)
        assertEquals(32.8f, normal.textSize, 0.05f)
        assertEquals(32.8f * 0.85f, small.textSize, 0.05f)
        assertTrue("작게가 보통보다 작아야 함", small.textSize < normal.textSize)

        // 줄 높이가 아주 작아도 최소 글자 크기(minSize * 배율) 하한은 그대로 유지된다.
        val tinyNormal = placedAt(OverlayLayout.TextScale.NORMAL, lineH = 20)
        val tinySmall = placedAt(OverlayLayout.TextScale.SMALL, lineH = 20)
        assertEquals(20f, tinyNormal.textSize, 0.05f)
        assertEquals(17f, tinySmall.textSize, 0.05f)
    }
}
