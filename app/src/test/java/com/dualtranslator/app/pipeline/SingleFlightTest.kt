package com.dualtranslator.app.pipeline

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SingleFlightTest {

    private fun scopeWith(scheduler: kotlinx.coroutines.test.TestCoroutineScheduler) =
        CoroutineScope(StandardTestDispatcher(scheduler))

    @Test
    fun manualTwiceBeforeLaunchRunsOnce() = runTest {
        val scope = scopeWith(testScheduler)
        var runs = 0
        val flight = SingleFlight(scope) { runs++ }

        assertTrue(flight.requestManual())
        assertFalse(flight.requestManual())

        advanceUntilIdle()
        assertEquals(1, runs)
        assertFalse(flight.busy.value)
    }

    @Test
    fun manualDuringRunIsIgnored() = runTest {
        val scope = scopeWith(testScheduler)
        val gate = CompletableDeferred<Unit>()
        var runs = 0
        val flight = SingleFlight(scope) {
            runs++
            gate.await()
        }

        assertTrue(flight.requestManual())
        advanceUntilIdle()
        assertEquals(1, runs)
        assertTrue(flight.busy.value)

        repeat(5) {
            assertFalse(flight.requestManual())
        }

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, runs)
        assertFalse(flight.busy.value)
    }

    @Test
    fun autoDuringRunRerunsOnceAfterFinish() = runTest {
        val scope = scopeWith(testScheduler)
        val gate = CompletableDeferred<Unit>()
        var runs = 0
        val flight = SingleFlight(scope) {
            runs++
            gate.await()
        }

        flight.requestAuto()
        advanceUntilIdle()
        assertEquals(1, runs)

        repeat(3) { flight.requestAuto() }

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, runs)
        assertFalse(flight.busy.value)
    }

    @Test
    fun busyReturnsToFalseWhenBlockThrows() = runTest {
        val scope = scopeWith(testScheduler)
        var runs = 0
        val flight = SingleFlight(scope) {
            runs++
            throw RuntimeException("실행 실패")
        }

        assertTrue(flight.requestManual())
        advanceUntilIdle()

        assertEquals(1, runs)
        assertFalse(flight.busy.value)
    }
}
