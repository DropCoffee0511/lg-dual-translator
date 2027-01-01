package com.dualtranslator.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameDiffMonitorTest {

    private fun frame(value: Int): ByteArray = ByteArray(4096) { value.toByte() }

    /** 450ms 간격으로 표본을 넣고 true가 반환된 시각 목록을 돌려준다. */
    private fun feed(monitor: FrameDiffMonitor, values: List<Int>, startMs: Long): List<Long> {
        val firedAt = mutableListOf<Long>()
        values.forEachIndexed { index, value ->
            val nowMs = startMs + index * STEP_MS
            if (monitor.onSample(frame(value), nowMs)) firedAt += nowMs
        }
        return firedAt
    }

    @Test
    fun madComputesMeanAbsoluteDifferenceOfUnsignedBytes() {
        assertEquals(255.0, FrameDiffMonitor.mad(frame(0), frame(255)), 0.0)
        assertEquals(0.0, FrameDiffMonitor.mad(frame(7), frame(7)), 0.0)
    }

    @Test
    fun sameFrameFiresExactlyOnceAt900() {
        val monitor = FrameDiffMonitor()
        val firedAt = feed(monitor, List(10) { 0 }, startMs = 0L)

        assertEquals(listOf(900L), firedAt)
        assertEquals(MonitorState.IDLE, monitor.state)
    }

    @Test
    fun scrollThenStopFiresOnceAfterStop() {
        val monitor = FrameDiffMonitor()
        // 스크롤 표본 5개(값이 계속 변함) 후 같은 화면을 세 번 더 넣는다.
        val firedAt = feed(monitor, listOf(0, 20, 40, 60, 80, 80, 80, 80), startMs = 0L)

        assertEquals(listOf(2700L), firedAt)
    }

    @Test
    fun movementDuringSettlingFiresAgainAfterStopping() {
        val monitor = FrameDiffMonitor()
        // 첫 화면 번역(900ms 발화) 후 새 화면으로 이동한다.
        val first = feed(monitor, listOf(0, 0, 0), startMs = 0L)
        assertEquals(listOf(900L), first)

        // 새 화면 진입 후 표본마다 값이 조금씩 변하며 SETTLING에 들어갔다가 다시 움직인다.
        val moved = armAndMove(monitor)
        assertEquals(listOf(3150L), moved)
    }

    /** 1350부터 새 화면(100)을 넣고 2250에 다시 움직이는 표본을 넣어 false를 확인한 뒤 멈춰 발화시킨다. */
    private fun armAndMove(monitor: FrameDiffMonitor): List<Long> {
        assertFalse(monitor.onSample(frame(100), 1350L))
        assertFalse(monitor.onSample(frame(100), 1800L))
        assertEquals(MonitorState.SETTLING, monitor.state)

        // SETTLING 중 다시 움직임: 이 표본에서는 발화하지 않아야 한다.
        assertFalse(monitor.onSample(frame(120), 2250L))
        assertEquals(MonitorState.MOVING, monitor.state)

        return feed(monitor, listOf(120, 120), startMs = 2700L)
    }

    @Test
    fun continuouslyMovingFramesNeverFire() {
        val monitor = FrameDiffMonitor()
        val firedAt = feed(monitor, List(20) { it * 10 }, startMs = 0L)

        assertTrue(firedAt.isEmpty())
        assertEquals(MonitorState.MOVING, monitor.state)
    }

    @Test
    fun slowScrollAfterTranslationFiresOnlyAfterStopping() {
        val monitor = FrameDiffMonitor()
        val first = feed(monitor, listOf(0, 0, 0), startMs = 0L)
        assertEquals(listOf(900L), first)

        // 표본마다 값이 1씩 20표본 변한다: 변하는 동안에는 발화하면 안 된다.
        val during = feed(monitor, (1..20).toList(), startMs = 1350L)
        assertTrue(during.isEmpty())

        // 멈춘 뒤 두 번째 표본에서 정확히 1번 발화한다.
        val afterStop = feed(monitor, listOf(20, 20), startMs = 1350L + 20 * STEP_MS)
        assertEquals(listOf(1350L + 20 * STEP_MS + STEP_MS), afterStop)
    }

    @Test
    fun markTranslatedSuppressesSameFrame() {
        val monitor = FrameDiffMonitor()
        feed(monitor, listOf(0, 50), startMs = 0L)
        monitor.markTranslated(frame(50))
        assertEquals(MonitorState.IDLE, monitor.state)

        val firedAt = feed(monitor, List(5) { 50 }, startMs = 900L)
        assertTrue(firedAt.isEmpty())
    }

    @Test
    fun resetMakesSameFrameFireAgain() {
        val monitor = FrameDiffMonitor()
        val first = feed(monitor, listOf(0, 0, 0), startMs = 0L)
        assertEquals(listOf(900L), first)

        monitor.reset()
        assertEquals(MonitorState.IDLE, monitor.state)

        val afterReset = feed(monitor, listOf(0, 0, 0, 0), startMs = 1350L)
        assertEquals(listOf(2250L), afterReset)
    }

    private companion object {
        const val STEP_MS = 450L
    }
}
