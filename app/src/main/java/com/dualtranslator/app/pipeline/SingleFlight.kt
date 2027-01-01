package com.dualtranslator.app.pipeline

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class SingleFlight(
    private val scope: CoroutineScope,
    private val block: suspend () -> Unit,
) {
    private val lock = Any()
    private val mutableBusy = MutableStateFlow(false)

    val busy: StateFlow<Boolean> = mutableBusy.asStateFlow()

    private var pendingAuto: Boolean = false

    fun requestManual(): Boolean {
        synchronized(lock) {
            if (mutableBusy.value) return false
            // launch 전에 busy를 세워야 화면에 남아 있는 동안의 연속 탭을 막을 수 있다.
            mutableBusy.value = true
            scope.launch { runOnce() }
            return true
        }
    }

    fun requestAuto() {
        synchronized(lock) {
            if (mutableBusy.value) {
                pendingAuto = true
                return
            }
            mutableBusy.value = true
            scope.launch { runOnce() }
        }
    }

    private suspend fun runOnce() {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // block의 예외가 busy를 영원히 true에 묶어두지 않도록 여기서 흡수한다.
        } finally {
            finish()
        }
    }

    private fun finish() {
        synchronized(lock) {
            if (pendingAuto && scope.isActive) {
                pendingAuto = false
                scope.launch { runOnce() }
            } else {
                pendingAuto = false
                mutableBusy.value = false
            }
        }
    }
}
