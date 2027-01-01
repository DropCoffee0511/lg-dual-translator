package com.dualtranslator.app.translate.ai

import com.dualtranslator.app.core.AiProvider
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

class AiCallHandle {
    private val lock = Any()
    private var cancelAction: (() -> Unit)? = null

    @Volatile
    var isCancelled: Boolean = false
        private set

    fun attachCancelAction(action: () -> Unit) {
        val invokeNow = synchronized(lock) {
            if (isCancelled) {
                true
            } else {
                cancelAction = action
                false
            }
        }
        if (invokeNow) {
            runOnBackgroundThread(action)
        }
    }

    fun cancel() {
        val action = synchronized(lock) {
            isCancelled = true
            val current = cancelAction
            cancelAction = null
            current
        }
        if (action != null) {
            runOnBackgroundThread(action)
        }
    }

    private fun runOnBackgroundThread(action: () -> Unit) {
        // disconnect()는 메인 스레드에서 예외가 날 수 있어 백그라운드 스레드에서 실행한다.
        Thread { runCatching { action() } }
            .apply {
                name = "AiCallCancel"
                isDaemon = true
            }
            .start()
    }
}

data class AiHttpRequest(
    val url: String,
    val headers: Map<String, String>,
    val bodyUtf8: String,
)

enum class NetworkFailureKind {
    CONNECT_FAILURE,
    READ_TIMEOUT,
    READ_ERROR,
}

sealed interface AiHttpResponse {
    data class HttpResult(
        val statusCode: Int,
        val body: String,
        val retryAfterHeader: String? = null,
    ) : AiHttpResponse

    data class NetworkError(
        val timedOut: Boolean = false,
        val kind: NetworkFailureKind = if (timedOut) NetworkFailureKind.READ_TIMEOUT else NetworkFailureKind.CONNECT_FAILURE,
    ) : AiHttpResponse
    data object ResponseTooLarge : AiHttpResponse
    data object Cancelled : AiHttpResponse
}

fun interface AiHttpTransport {
    fun execute(request: AiHttpRequest, handle: AiCallHandle): AiHttpResponse
}

class HttpsUrlConnectionTransport : AiHttpTransport {

    override fun execute(request: AiHttpRequest, handle: AiCallHandle): AiHttpResponse {
        if (handle.isCancelled) return AiHttpResponse.Cancelled
        // API 키가 정해진 3개 서비스 주소 밖으로 절대 나가지 않도록 고정 허용 목록을 강제한다.
        if (request.url !in ALLOWED_URLS) {
            return AiHttpResponse.HttpResult(statusCode = 400, body = "")
        }

        val parsedUrl = URL(request.url)
        if (!parsedUrl.protocol.equals("https", ignoreCase = true)) {
            return AiHttpResponse.HttpResult(statusCode = 400, body = "")
        }

        val conn = (parsedUrl.openConnection() as? HttpsURLConnection)
            ?: return AiHttpResponse.NetworkError(timedOut = false)

        handle.attachCancelAction {
            conn.disconnect()
        }
        if (handle.isCancelled) {
            conn.disconnect()
            return AiHttpResponse.Cancelled
        }

        var readingResponse = false
        return try {
            conn.requestMethod = "POST"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.doInput = true
            conn.doOutput = true

            for ((headerName, headerValue) in request.headers) {
                conn.setRequestProperty(headerName, headerValue)
            }

            val payloadBytes = request.bodyUtf8.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(payloadBytes.size)
            conn.outputStream.use { out ->
                out.write(payloadBytes)
                out.flush()
            }

            readingResponse = true
            val status = conn.responseCode
            val retryAfter = conn.getHeaderField("Retry-After")

            // 리디렉션(3xx)은 따르지 않고 실패로 처리하며, 오류 응답 원문은 읽거나 저장하지 않는다.
            if (status !in 200..299) {
                runCatching { conn.errorStream?.close() }
                return if (handle.isCancelled) {
                    AiHttpResponse.Cancelled
                } else {
                    AiHttpResponse.HttpResult(
                        statusCode = status,
                        body = "",
                        retryAfterHeader = retryAfter,
                    )
                }
            }

            val declaredLen = conn.contentLengthLong
            if (declaredLen > MAX_RESPONSE_BYTES) {
                return AiHttpResponse.ResponseTooLarge
            }

            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(4096)
            var totalRead = 0
            conn.inputStream.use { input ->
                while (true) {
                    if (handle.isCancelled) return AiHttpResponse.Cancelled
                    val read = input.read(chunk)
                    if (read < 0) break
                    totalRead += read
                    if (totalRead > MAX_RESPONSE_BYTES) {
                        return AiHttpResponse.ResponseTooLarge
                    }
                    buffer.write(chunk, 0, read)
                }
            }
            if (handle.isCancelled) {
                AiHttpResponse.Cancelled
            } else {
                AiHttpResponse.HttpResult(
                    statusCode = status,
                    body = buffer.toString(Charsets.UTF_8.name()),
                    retryAfterHeader = retryAfter,
                )
            }
        } catch (_: SocketTimeoutException) {
            if (handle.isCancelled) {
                AiHttpResponse.Cancelled
            } else {
                AiHttpResponse.NetworkError(
                    timedOut = true,
                    kind = if (readingResponse) {
                        NetworkFailureKind.READ_TIMEOUT
                    } else {
                        NetworkFailureKind.CONNECT_FAILURE
                    },
                )
            }
        } catch (_: IOException) {
            if (handle.isCancelled) {
                AiHttpResponse.Cancelled
            } else {
                AiHttpResponse.NetworkError(
                    timedOut = false,
                    kind = if (readingResponse) NetworkFailureKind.READ_ERROR else NetworkFailureKind.CONNECT_FAILURE,
                )
            }
        } catch (_: Exception) {
            if (handle.isCancelled) {
                AiHttpResponse.Cancelled
            } else {
                AiHttpResponse.NetworkError(
                    timedOut = false,
                    kind = if (readingResponse) NetworkFailureKind.READ_ERROR else NetworkFailureKind.CONNECT_FAILURE,
                )
            }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 5_000
        const val READ_TIMEOUT_MS = 20_000
        const val MAX_RESPONSE_BYTES = 256 * 1024
        val ALLOWED_URLS: Set<String> = AiProvider.entries.map { it.endpointUrl }.toSet()
    }
}
