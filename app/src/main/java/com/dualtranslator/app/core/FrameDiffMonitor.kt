package com.dualtranslator.app.core

import kotlin.math.abs
import kotlin.math.min

enum class MonitorState { IDLE, MOVING, SETTLING }

class FrameDiffMonitor(
    val settleMs: Long = 600,
    val moveThreshold: Double = 3.0,
    val stillThreshold: Double = 1.0,
) {
    private var internalState: MonitorState = MonitorState.IDLE

    val state: MonitorState
        get() = internalState

    private var previousFrame: ByteArray? = null
    private var lastTranslatedFrame: ByteArray? = null
    private var lastMoveMs: Long = 0L

    fun onSample(gray: ByteArray, nowMs: Long): Boolean {
        val previous = previousFrame
        if (previous == null) {
            // 첫 표본은 움직임으로 본다. 프레임은 호출자가 재사용할 수 있어 복사해 보관한다.
            previousFrame = gray.copyOf()
            lastMoveMs = nowMs
            internalState = MonitorState.MOVING
            return false
        }

        val prevMad = mad(gray, previous)
        return when (internalState) {
            MonitorState.IDLE -> {
                val translatedMad = lastTranslatedFrame?.let { mad(gray, it) } ?: prevMad
                if (prevMad >= moveThreshold || translatedMad >= moveThreshold) {
                    internalState = MonitorState.MOVING
                    lastMoveMs = nowMs
                }
                previousFrame = gray.copyOf()
                false
            }

            MonitorState.MOVING, MonitorState.SETTLING -> {
                if (prevMad >= stillThreshold) {
                    // 시작보다 엄격한 기준을 써야 느린 스크롤 도중에 번역하지 않는다.
                    internalState = MonitorState.MOVING
                    lastMoveMs = nowMs
                    previousFrame = gray.copyOf()
                    false
                } else {
                    internalState = MonitorState.SETTLING
                    previousFrame = gray.copyOf()
                    if (nowMs - lastMoveMs >= settleMs) {
                        lastTranslatedFrame = gray.copyOf()
                        internalState = MonitorState.IDLE
                        true
                    } else {
                        false
                    }
                }
            }
        }
    }

    fun markTranslated(gray: ByteArray) {
        previousFrame = gray.copyOf()
        lastTranslatedFrame = gray.copyOf()
        lastMoveMs = 0L
        internalState = MonitorState.IDLE
    }

    fun reset() {
        previousFrame = null
        lastTranslatedFrame = null
        lastMoveMs = 0L
        internalState = MonitorState.IDLE
    }

    companion object {
        fun mad(a: ByteArray, b: ByteArray): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val size = min(a.size, b.size)
            var sum = 0L
            for (i in 0 until size) {
                // 바이트를 부호 있는 값으로 읽으면 255가 -1이 되므로 0..255로 풀어 계산한다.
                val diff = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
                sum += abs(diff).toLong()
            }
            return sum.toDouble() / size
        }
    }
}
