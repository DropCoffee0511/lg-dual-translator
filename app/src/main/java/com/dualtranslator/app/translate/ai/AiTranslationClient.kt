package com.dualtranslator.app.translate.ai

import com.dualtranslator.app.core.AiErrorCategory
import com.dualtranslator.app.core.AiProtocol
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong
import kotlinx.coroutines.delay

class AiTranslationClient(
    private val transport: AiHttpTransport,
    private val defaultRetryDelayMs: Long = 250L,
) {
    sealed interface Outcome {
        data class Success(
            val rawBody: String,
            val statusCode: Int,
        ) : Outcome

        data class Failure(
            val category: AiErrorCategory,
            val statusCode: Int,
        ) : Outcome

        data object Cancelled : Outcome
    }

    suspend fun send(
        batch: AiProtocol.PreparedBatch,
        handle: AiCallHandle,
        canSend: () -> Boolean = { true },
    ): Outcome {
        var attempt = 0
        var useMinimalBody = false
        while (true) {
            // 매 재시도 포함 모든 HTTP 호출 직전에 다시 확인한다. 꺼져 있으면 이후 호출을 하지 않는다.
            if (handle.isCancelled || !canSend()) return Outcome.Cancelled
            val request = AiHttpRequest(
                url = batch.url,
                headers = batch.headers,
                bodyUtf8 = if (useMinimalBody) batch.minimalBodyJson else batch.bodyJson,
            )
            val response = transport.execute(request, handle)
            if (handle.isCancelled || response is AiHttpResponse.Cancelled) {
                return Outcome.Cancelled
            }

            when (response) {
                is AiHttpResponse.HttpResult -> {
                    if (response.statusCode in 200..299) {
                        return Outcome.Success(response.body, response.statusCode)
                    }
                    if (attempt == 0 && response.statusCode in MINIMAL_RETRY_STATUS_CODES) {
                        // 모델이 추론·형식 필드를 거부하면 필드를 뺀 최소 본문으로 한 번만 다시 보낸다.
                        useMinimalBody = true
                        attempt++
                        continue
                    }
                    if (attempt == 0 && response.statusCode in RETRYABLE_STATUS_CODES) {
                        val waitMs = resolveRetryWaitMs(response.retryAfterHeader)
                        if (waitMs != null) {
                            attempt++
                            if (waitMs > 0L) {
                                delay(waitMs)
                            }
                            continue
                        }
                    }
                    return Outcome.Failure(
                        category = AiProtocol.classifyHttpError(response.statusCode),
                        statusCode = response.statusCode,
                    )
                }

                is AiHttpResponse.NetworkError -> {
                    // 읽기 시간 초과는 이미 요금이 나갔을 수 있어 재시도하지 않고, 연결 실패만 한 번 재시도한다.
                    if (attempt == 0 && response.kind == NetworkFailureKind.CONNECT_FAILURE) {
                        attempt++
                        if (defaultRetryDelayMs > 0L) {
                            delay(defaultRetryDelayMs)
                        }
                        continue
                    }
                    return Outcome.Failure(
                        category = AiErrorCategory.NETWORK_OR_TIMEOUT,
                        statusCode = -1,
                    )
                }

                is AiHttpResponse.ResponseTooLarge -> {
                    return Outcome.Failure(
                        category = AiErrorCategory.OTHER,
                        statusCode = -2,
                    )
                }

                is AiHttpResponse.Cancelled -> return Outcome.Cancelled
            }
        }
    }

    /**
     * Retry-After가 없으면 짧은 기본 대기 후 1회 재시도하고,
     * 3초 이하면 그만큼 기다리며, 3초보다 길면 null을 돌려주어 재시도하지 않는다.
     */
    private fun resolveRetryWaitMs(retryAfterHeader: String?): Long? {
        val raw = retryAfterHeader?.trim().orEmpty()
        if (raw.isEmpty()) return defaultRetryDelayMs
        val seconds = raw.toDoubleOrNull()
        if (seconds != null) {
            if (!seconds.isFinite() || seconds > MAX_RETRY_AFTER_SECONDS) return null
            return (seconds.coerceAtLeast(0.0) * 1000.0).roundToLong()
        }
        return try {
            val target = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
            val diffMs = ChronoUnit.MILLIS.between(ZonedDateTime.now(), target)
            if (diffMs > (MAX_RETRY_AFTER_SECONDS * 1000.0).roundToLong()) {
                null
            } else {
                diffMs.coerceAtLeast(0L)
            }
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val MAX_RETRY_AFTER_SECONDS = 3.0
        val RETRYABLE_STATUS_CODES = setOf(429, 500, 502, 503, 504, 529)
        val MINIMAL_RETRY_STATUS_CODES = setOf(400, 422)
    }
}
