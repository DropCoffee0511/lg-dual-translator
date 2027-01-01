package com.dualtranslator.app.core

import kotlin.math.max
import kotlin.math.min

/** AI에 화면 맥락을 알려 주는 순수 계산. 좌표는 여기서만 쓰고 밖으로는 묶음 번호만 나간다. */
object ScreenContext {
    private const val SAME_SCREEN_RATIO = 0.3

    /** 상품 카드·문단·메뉴 줄마다 같은 번호를 준다. 돌려주는 값은 항목 id → 읽는 순서로 매긴 묶음 번호(1부터)다. */
    fun groupIds(items: List<TranslatedItem>): Map<Int, Int> {
        if (items.isEmpty()) return emptyMap()
        val sorted = items.sortedWith(READING_ORDER)
        val groups = Groups(sorted.size)
        val contentWidth = sorted.maxOf { it.box.right } - sorted.minOf { it.box.left }
        val (wide, narrow) = sorted.indices.partition { sorted[it].box.width > contentWidth * 0.6 }

        joinPairs(narrow, groups) { a, b -> isStacked(sorted[a], sorted[b]) || isInline(sorted[a], sorted[b]) }

        // 화면 폭을 채운 제목이 2열 목록의 양쪽 카드를 이어 버리지 않게, 맞닿은 열이 둘 이상이면 따로 둔다.
        val columnOf = narrow.associateWith { groups.find(it) }
        val columns = narrow.groupBy { columnOf.getValue(it) }.filterValues { members ->
            members.size > 1 || sorted[members.single()].box.width > contentWidth * 0.3
        }.keys
        joinPairs(wide, groups) { a, b -> isStacked(sorted[a], sorted[b]) }
        for (w in wide) {
            val near = narrow.filter { isStacked(sorted[w], sorted[it]) }
            val nearColumns = near.map { columnOf.getValue(it) }.distinct().count { it in columns }
            if (nearColumns < 2) near.forEach { groups.join(w, it) }
        }

        // 위아래로 이어지는 것이 없는 짧은 문구가 한 줄에 놓였으면 메뉴 줄로 본다.
        val singles = sorted.indices.groupBy { groups.find(it) }.values.mapNotNull { it.singleOrNull() }
        joinPairs(singles, groups) { a, b -> isMenuNeighbor(sorted[a], sorted[b]) }

        val numbers = LinkedHashMap<Int, Int>()
        return sorted.indices.associate { index ->
            sorted[index].id to numbers.getOrPut(groups.find(index)) { numbers.size + 1 }
        }
    }

    /** 지금 화면의 문구 가운데 30% 이상이 직전 화면에도 있었으면 같은 화면(스크롤·배너 변화)으로 본다. */
    fun isSameScreen(previous: Set<String>, current: Set<String>): Boolean =
        current.isNotEmpty() && current.count { it in previous } >= current.size * SAME_SCREEN_RATIO

    // 폭의 60%가 겹쳐야 하므로, 열 사이에 걸친 좁은 문구가 양쪽 열에 동시에 붙지 않는다.
    private fun isStacked(a: TranslatedItem, b: TranslatedItem): Boolean {
        val overlap = min(a.box.right, b.box.right) - max(a.box.left, b.box.left)
        val gap = max(a.box.top, b.box.top) - min(a.box.bottom, b.box.bottom)
        return overlap >= min(a.box.width, b.box.width) * 0.6 && gap <= max(lineHeight(a), lineHeight(b))
    }

    private fun isInline(a: TranslatedItem, b: TranslatedItem): Boolean =
        isSameRow(a, b) && horizontalGap(a, b) < max(lineHeight(a), lineHeight(b)) * 0.5

    private fun isMenuNeighbor(a: TranslatedItem, b: TranslatedItem): Boolean =
        isMenuLabel(a) && isMenuLabel(b) && isSameRow(a, b) &&
            horizontalGap(a, b) <= min(lineHeight(a), lineHeight(b)) * 3

    private fun isMenuLabel(item: TranslatedItem): Boolean =
        item.prices.isEmpty() && item.box.width <= lineHeight(item) * 6

    private fun isSameRow(a: TranslatedItem, b: TranslatedItem): Boolean =
        min(a.box.bottom, b.box.bottom) - max(a.box.top, b.box.top) >= min(a.box.height, b.box.height) * 0.5

    private fun horizontalGap(a: TranslatedItem, b: TranslatedItem): Int =
        max(a.box.left, b.box.left) - min(a.box.right, b.box.right)

    private fun lineHeight(item: TranslatedItem): Int = item.box.height / max(item.lineCount, 1)

    private inline fun joinPairs(indices: List<Int>, groups: Groups, related: (Int, Int) -> Boolean) {
        for (i in indices.indices) {
            for (j in i + 1 until indices.size) {
                if (related(indices[i], indices[j])) groups.join(indices[i], indices[j])
            }
        }
    }

    private class Groups(size: Int) {
        private val parent = IntArray(size) { it }

        fun find(index: Int): Int {
            var root = index
            while (parent[root] != root) root = parent[root]
            return root
        }

        fun join(a: Int, b: Int) {
            parent[find(b)] = find(a)
        }
    }
}

/** 위에서 아래로, 같은 높이면 왼쪽부터. */
internal val READING_ORDER: Comparator<TranslatedItem> =
    compareBy({ it.box.top }, { it.box.left }, { it.id })
