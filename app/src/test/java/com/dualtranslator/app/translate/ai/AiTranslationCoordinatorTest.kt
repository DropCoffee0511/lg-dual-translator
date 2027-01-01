package com.dualtranslator.app.translate.ai

import com.dualtranslator.app.core.AiErrorCategory
import com.dualtranslator.app.core.AiProvider
import com.dualtranslator.app.core.Box
import com.dualtranslator.app.core.Glossary
import com.dualtranslator.app.core.TranslatedItem
import com.dualtranslator.app.core.TranslationResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AiTranslationCoordinatorTest {

    private fun screenResult(vararg sources: String): TranslationResult = TranslationResult(
        items = sources.mapIndexed { idx, s ->
            TranslatedItem(idx, s, "폰:$s", Box(0, idx * 40, 200, idx * 40 + 35), emptyList())
        },
        frameWidth = 1080,
        frameHeight = 2340,
        translationFailed = false,
    )

    private fun openAiItemsJson(vararg pairs: Pair<Int, String>): String = JSONObject().put(
        "choices",
        JSONArray().put(
            JSONObject()
                .put("finish_reason", "stop")
                .put(
                    "message",
                    JSONObject().put(
                        "content",
                        JSONObject().put(
                            "items",
                            JSONArray().apply {
                                for ((id, ko) in pairs) {
                                    put(JSONObject().put("id", id).put("ko", ko))
                                }
                            },
                        ).toString(),
                    ),
                ),
        ),
    ).toString()

    @Test
    fun makesZeroRequestsWhenDisabledOrUnconsentedOrMissingKeyOrAutoWithoutOptIn() = runTest {
        val calls = AtomicInteger(0)
        val transport = AiHttpTransport { _, _ ->
            calls.incrementAndGet()
            AiHttpResponse.HttpResult(200, openAiItemsJson(0 to "AI 번역"))
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        var config = AiTranslationCoordinator.Config(
            aiEnabled = false,
            aiAutoTranslate = false,
            provider = AiProvider.OPENAI,
            consentedProvider = AiProvider.OPENAI,
            apiKey = "secret",
            customModel = null,
        )
        var current: TranslationResult? = screenResult("包邮")
        val coordinator = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = dispatcher,
            client = AiTranslationClient(transport, defaultRetryDelayMs = 0L),
            glossary = Glossary(emptyList()),
            configProvider = { config },
            currentResultProvider = { current },
            onLoadingChanged = {},
            onResultApplied = { base, updated ->
                if (current === base) {
                    current = updated
                    true
                } else {
                    false
                }
            },
            onError = {},
        )

        // 1) AI 꺼짐 -> 0회
        coordinator.onOnDeviceTranslationReady(current!!, isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals(0, calls.get())

        // 2) AI 켜짐 + 동의 서비스 불일치(또는 미동의 null) -> 0회
        config = config.copy(aiEnabled = true, consentedProvider = null)
        coordinator.onOnDeviceTranslationReady(current!!, isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals(0, calls.get())

        config = config.copy(aiEnabled = true, provider = AiProvider.OPENAI, consentedProvider = AiProvider.GEMINI)
        coordinator.onOnDeviceTranslationReady(current!!, isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals(0, calls.get())

        // 3) 동의 일치 + 자동 번역 스위치 꺼짐 + 자동 번역 호출 -> 0회
        config = config.copy(consentedProvider = AiProvider.OPENAI, aiAutoTranslate = false)
        coordinator.onOnDeviceTranslationReady(current!!, isManual = false)
        testScheduler.advanceUntilIdle()
        assertEquals(0, calls.get())

        // 4) API 키 없음 -> 0회
        config = config.copy(apiKey = "")
        coordinator.onOnDeviceTranslationReady(current!!, isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals(0, calls.get())
    }

    @Test
    fun retriesMinimalBodyOn400Or422CapsAt2CallsAndSkipsRetryOnReadTimeout() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)

        // 1) 400 수신 시 추론·형식 필드를 뺀 최소 본문으로 1회 재전송해 성공
        val seenBodies = mutableListOf<JSONObject>()
        val client400 = AiTranslationClient(
            AiHttpTransport { req, _ ->
                val obj = JSONObject(req.bodyUtf8)
                seenBodies += obj
                if (seenBodies.size == 1) {
                    AiHttpResponse.HttpResult(400, "")
                } else {
                    AiHttpResponse.HttpResult(200, openAiItemsJson(0 to "안녕"))
                }
            },
            defaultRetryDelayMs = 0L,
        )
        val coord400 = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = dispatcher,
            client = client400,
            configProvider = {
                AiTranslationCoordinator.Config(true, false, AiProvider.GROQ, AiProvider.GROQ, "k", "custom-model")
            },
            currentResultProvider = { null },
            onLoadingChanged = {},
            onResultApplied = { _, _ -> false },
            onError = {},
        )
        assertNull(coord400.testConnection(AiProvider.GROQ, "k", "custom-model"))
        assertEquals(2, seenBodies.size)
        assertTrue(seenBodies[0].has("reasoning_effort"))
        assertTrue(seenBodies[0].has("include_reasoning"))
        assertTrue(seenBodies[0].has("response_format"))
        assertFalse(seenBodies[1].has("reasoning_effort"))
        assertFalse(seenBodies[1].has("include_reasoning"))
        assertFalse(seenBodies[1].has("response_format"))

        // 2) 422 뒤 500이 와도 총 HTTP 호출은 2회 상한에서 멈춘다.
        val capCalls = AtomicInteger(0)
        val clientCap = AiTranslationClient(
            AiHttpTransport { _, _ ->
                val n = capCalls.incrementAndGet()
                if (n == 1) AiHttpResponse.HttpResult(422, "") else AiHttpResponse.HttpResult(500, "")
            },
            defaultRetryDelayMs = 0L,
        )
        val coordCap = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = dispatcher,
            client = clientCap,
            configProvider = {
                AiTranslationCoordinator.Config(true, false, AiProvider.OPENAI, AiProvider.OPENAI, "k", null)
            },
            currentResultProvider = { null },
            onLoadingChanged = {},
            onResultApplied = { _, _ -> false },
            onError = {},
        )
        assertEquals(AiErrorCategory.OTHER, coordCap.testConnection(AiProvider.OPENAI, "k", null))
        assertEquals("총 HTTP 호출은 2회를 넘으면 안 됨", 2, capCalls.get())

        // 3) 읽기 시간 초과(READ_TIMEOUT)는 재시도하지 않고 1회로 끝나며, 연결 실패(CONNECT_FAILURE)만 1회 재시도한다.
        val readTimeoutCalls = AtomicInteger(0)
        val clientReadTimeout = AiTranslationClient(
            AiHttpTransport { _, _ ->
                readTimeoutCalls.incrementAndGet()
                AiHttpResponse.NetworkError(timedOut = true, kind = NetworkFailureKind.READ_TIMEOUT)
            },
            defaultRetryDelayMs = 0L,
        )
        val coordReadTimeout = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = dispatcher,
            client = clientReadTimeout,
            configProvider = {
                AiTranslationCoordinator.Config(true, false, AiProvider.OPENAI, AiProvider.OPENAI, "k", null)
            },
            currentResultProvider = { null },
            onLoadingChanged = {},
            onResultApplied = { _, _ -> false },
            onError = {},
        )
        assertEquals(AiErrorCategory.NETWORK_OR_TIMEOUT, coordReadTimeout.testConnection(AiProvider.OPENAI, "k", null))
        assertEquals("읽기 시간 초과는 재시도하면 안 됨", 1, readTimeoutCalls.get())

        val connectFailCalls = AtomicInteger(0)
        val clientConnectFail = AiTranslationClient(
            AiHttpTransport { _, _ ->
                if (connectFailCalls.incrementAndGet() == 1) {
                    AiHttpResponse.NetworkError(timedOut = false, kind = NetworkFailureKind.CONNECT_FAILURE)
                } else {
                    AiHttpResponse.HttpResult(200, openAiItemsJson(0 to "연결 복구"))
                }
            },
            defaultRetryDelayMs = 0L,
        )
        val coordConnectFail = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = dispatcher,
            client = clientConnectFail,
            configProvider = {
                AiTranslationCoordinator.Config(true, false, AiProvider.OPENAI, AiProvider.OPENAI, "k", null)
            },
            currentResultProvider = { null },
            onLoadingChanged = {},
            onResultApplied = { _, _ -> false },
            onError = {},
        )
        assertNull(coordConnectFail.testConnection(AiProvider.OPENAI, "k", null))
        assertEquals(2, connectFailCalls.get())
    }

    @Test
    fun autoTranslateDoesNotEraseAiResultsOrCancelManualRequestAndSendsOnlyUncachedPhrases() = runTest {
        // 전송은 실제 IO 스레드에서 블로킹되므로 게이트도 래치로 열고, 완료는 조건을 기다려 확인한다.
        val gate = CountDownLatch(1)
        val requestStarted = CountDownLatch(1)
        val requestPayloads = mutableListOf<JSONObject>()
        val manualCancelled = AtomicBoolean(false)

        fun awaitCondition(condition: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline) {
                if (condition()) return
                Thread.sleep(10)
            }
            assertTrue(condition())
        }

        val transport = AiHttpTransport { req, handle ->
            handle.attachCancelAction { manualCancelled.set(true) }
            val body = JSONObject(req.bodyUtf8)
            val userContent = JSONObject(
                body.getJSONArray("messages").getJSONObject(1).getString("content"),
            )
            synchronized(requestPayloads) {
                requestPayloads += userContent
            }
            requestStarted.countDown()
            gate.await(10, TimeUnit.SECONDS)
            val items = userContent.getJSONArray("items")
            val pairs = (0 until items.length()).map { i ->
                val obj = items.getJSONObject(i)
                obj.getInt("id") to "AI번역:${obj.getString("zh")}"
            }.toTypedArray()
            AiHttpResponse.HttpResult(200, openAiItemsJson(*pairs))
        }

        var current: TranslationResult? = screenResult("官方正品保障", "限时活动横幅一")
        val coordinator = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = Dispatchers.IO,
            client = AiTranslationClient(transport, defaultRetryDelayMs = 0L),
            cache = AiMemoryCache(maxEntries = 1_000),
            glossary = Glossary(emptyList()),
            configProvider = {
                AiTranslationCoordinator.Config(
                    aiEnabled = true,
                    aiAutoTranslate = false,
                    provider = AiProvider.OPENAI,
                    consentedProvider = AiProvider.OPENAI,
                    apiKey = "secret",
                    customModel = null,
                )
            },
            currentResultProvider = { current },
            onLoadingChanged = {},
            onResultApplied = { base, updated ->
                if (current === base) {
                    current = updated
                    true
                } else {
                    false
                }
            },
            onError = {},
        )

        // 1) 수동 번역 요청 시작 (아직 응답 대기 중)
        coordinator.onOnDeviceTranslationReady(current!!, isManual = true)
        assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
        assertEquals(1, requestPayloads.size)

        // 2) 배너가 움직여 자동 번역(aiAutoTranslate=false)이 새 TranslationResult를 만듦 -> 진행 중 요청을 취소하지 않음!
        val afterBannerTick = screenResult("官方正品保障", "限时活动横幅二")
        current = afterBannerTick
        coordinator.onOnDeviceTranslationReady(afterBannerTick, isManual = false)
        assertFalse("자동 번역이 수동 AI 요청을 취소하면 안 됨", manualCancelled.get())
        assertEquals(1, requestPayloads.size)

        // 3) 첫 수동 요청의 답이 도착하면 현재 화면에서 원문이 같은 항목("官方正品保障")에 반영된다!
        gate.countDown()
        awaitCondition { current!!.items[0].translated == "AI번역:官方正品保障" }
        assertEquals("AI번역:官方正品保障", current!!.items[0].translated)
        assertEquals("폰:限时活动横幅二", current!!.items[1].translated)

        // 4) 또 배너가 바뀌어 자동 번역이 돌아도 캐시에 있는 문구("官方正品保障")는 AI 번역을 유지한다(새 요청 0회).
        val afterSecondTick = screenResult("官方正品保障", "限时活动横幅三")
        current = afterSecondTick
        coordinator.onOnDeviceTranslationReady(afterSecondTick, isManual = false)
        assertEquals(1, requestPayloads.size)
        assertEquals("AI번역:官方正品保障", current!!.items[0].translated)
        assertEquals("폰:限时活动横幅三", current!!.items[1].translated)

        // 5) 다시 수동 번역을 누르면 이미 캐시에 있는 "官方正品保障"은 빼고 새 문구("限时活动横幅三")만 전송한다.
        coordinator.onOnDeviceTranslationReady(current!!, isManual = true)
        awaitCondition { current!!.items[1].translated == "AI번역:限时活动横幅三" }
        assertEquals(2, requestPayloads.size)
        val secondItems = requestPayloads[1].getJSONArray("items")
        assertEquals(1, secondItems.length())
        assertEquals("限时活动横幅三", secondItems.getJSONObject(0).getString("zh"))
        assertEquals("AI번역:限时活动横幅三", current!!.items[1].translated)

        // 6) 모든 문구가 캐시에 있으면 수동 번역을 눌러도 추가 HTTP 요청을 보내지 않는다.
        val allCachedScreen = screenResult("官方正品保障", "限时活动横幅三")
        current = allCachedScreen
        coordinator.onOnDeviceTranslationReady(allCachedScreen, isManual = true)
        assertEquals(2, requestPayloads.size)
        assertEquals("AI번역:官方正品保障", current!!.items[0].translated)
        assertEquals("AI번역:限时活动横幅三", current!!.items[1].translated)

        // 7) 캐시 비우기(서비스 변경 / AI 끄기) 뒤에는 다시 요청한다.
        coordinator.clearCache()
        val afterClear = screenResult("官方正品保障")
        current = afterClear
        coordinator.onOnDeviceTranslationReady(afterClear, isManual = true)
        awaitCondition { synchronized(requestPayloads) { requestPayloads.size } == 3 }
        assertEquals(3, requestPayloads.size)
    }

    private fun sentTexts(request: AiHttpRequest): List<Pair<Int, String>> {
        val content = JSONObject(request.bodyUtf8).getJSONArray("messages").getJSONObject(1).getString("content")
        val items = JSONObject(content).getJSONArray("items")
        return (0 until items.length()).map { i -> items.getJSONObject(i).let { it.getInt("id") to it.getString("zh") } }
    }

    @Test
    fun optedInAutoRunWaitsForTheActiveRequestThenSendsOnlyNewPhrasesOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sent = mutableListOf<List<String>>()
        var current: TranslationResult? = screenResult("包邮正品", "横幅甲")
        var applied = 0
        lateinit var coordinator: AiTranslationCoordinator
        val transport = AiHttpTransport { req, _ ->
            val texts = sentTexts(req)
            sent += texts.map { it.second }
            if (sent.size == 1) {
                // 요청 도중 배너가 바뀌어 자동 번역이 두 번 돈 상황
                repeat(2) {
                    current = screenResult("包邮正品", "横幅乙")
                    coordinator.onOnDeviceTranslationReady(current!!, isManual = false)
                }
            }
            // "横幅乙"은 번역하지 못한 답(빈 글)이 온다.
            AiHttpResponse.HttpResult(
                200,
                openAiItemsJson(*texts.map { (id, zh) -> id to if (zh == "横幅乙") "" else "번역 $zh" }.toTypedArray()),
            )
        }
        coordinator = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = dispatcher,
            client = AiTranslationClient(transport, defaultRetryDelayMs = 0L),
            configProvider = {
                AiTranslationCoordinator.Config(true, true, AiProvider.OPENAI, AiProvider.OPENAI, "k", null)
            },
            currentResultProvider = { current },
            onLoadingChanged = {},
            onResultApplied = { base, updated ->
                (current === base).also { if (it) { current = updated; applied++ } }
            },
            onError = {},
        )

        coordinator.onOnDeviceTranslationReady(current!!, isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(listOf("包邮正品", "横幅甲"), listOf("横幅乙")), sent)
        assertEquals("번역 包邮正品", current!!.items[0].translated)
        assertEquals(1, applied)
    }

    @Test
    fun lateAnswerDoesNotMarkAScreenWithoutMatchingPhrases() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var current: TranslationResult? = screenResult("包邮正品")
        var applied = 0
        val transport = AiHttpTransport { req, _ ->
            current = screenResult("完全不同")
            AiHttpResponse.HttpResult(200, openAiItemsJson(*sentTexts(req).map { it.first to "번역" }.toTypedArray()))
        }
        val coordinator = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = dispatcher,
            client = AiTranslationClient(transport, defaultRetryDelayMs = 0L),
            configProvider = {
                AiTranslationCoordinator.Config(true, false, AiProvider.OPENAI, AiProvider.OPENAI, "k", null)
            },
            currentResultProvider = { current },
            onLoadingChanged = {},
            onResultApplied = { _, _ -> applied++; true },
            onError = {},
        )
        coordinator.onOnDeviceTranslationReady(current!!, isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals(0, applied)
        assertEquals("폰:完全不同", current!!.items[0].translated)
    }

    @Test
    fun rejectedRequestAsksToCheckKeyAndModel() = runTest {
        val coordinator = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            client = AiTranslationClient({ _, _ -> AiHttpResponse.HttpResult(400, "") }, defaultRetryDelayMs = 0L),
            configProvider = {
                AiTranslationCoordinator.Config(true, false, AiProvider.GEMINI, AiProvider.GEMINI, "k", null)
            },
            currentResultProvider = { null },
            onLoadingChanged = {},
            onResultApplied = { _, _ -> false },
            onError = {},
        )
        assertEquals(AiErrorCategory.REQUEST_REJECTED, coordinator.testConnection(AiProvider.GEMINI, "k", null))
    }

    @Test
    fun executesDisconnectCallbackOnBackgroundThreadWhenCancelled() {
        val callerThread = Thread.currentThread()
        val callbackThread = AtomicReference<Thread?>()
        val latch = CountDownLatch(1)
        val handle = AiCallHandle()
        handle.attachCancelAction {
            callbackThread.set(Thread.currentThread())
            latch.countDown()
        }
        handle.cancel()
        assertTrue(latch.await(2, TimeUnit.SECONDS))
        assertNotNull(callbackThread.get())
        assertNotSame("conn.disconnect()는 호출 스레드가 아닌 백그라운드 스레드에서 실행되어야 함", callerThread, callbackThread.get())
    }

    @Test
    fun turningOffDeletingKeyChangingProviderOrStoppingCaptureDuringRetryStopsNextCall() = runTest {
        val mutations: List<Pair<String, (AiTranslationCoordinator.Config) -> AiTranslationCoordinator.Config>> =
            listOf(
                "끄기" to { it.copy(aiEnabled = false) },
                "키 삭제" to { it.copy(apiKey = "") },
                "서비스 변경" to {
                    it.copy(provider = AiProvider.CLAUDE, consentedProvider = AiProvider.CLAUDE)
                },
                "캡처 종료" to { it.copy(captureRunning = false) },
            )
        for ((name, mutate) in mutations) {
            val calls = AtomicInteger(0)
            val transport = AiHttpTransport { _, _ ->
                calls.incrementAndGet()
                AiHttpResponse.HttpResult(429, "", retryAfterHeader = "3")
            }
            var config = AiTranslationCoordinator.Config(
                true, false, AiProvider.OPENAI, AiProvider.OPENAI, "secret", null,
            )
            val coordinator = AiTranslationCoordinator(
                scope = this,
                ioDispatcher = StandardTestDispatcher(testScheduler),
                client = AiTranslationClient(transport, defaultRetryDelayMs = 0L),
                configProvider = { config },
                currentResultProvider = { screenResult("包邮") },
                onLoadingChanged = {},
                onResultApplied = { _, _ -> false },
                onError = {},
            )

            coordinator.onOnDeviceTranslationReady(screenResult("包邮"), isManual = true)
            testScheduler.runCurrent()
            assertEquals("$name: 첫 호출", 1, calls.get())

            config = mutate(config)
            testScheduler.advanceUntilIdle()
            assertEquals("$name: 이후 HTTP 호출이 없어야 함", 1, calls.get())
        }
    }

    @Test
    fun autoSendStopsAfterAuthFailureAndAfterWholeResponseRejection() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)

        // 401 뒤에는 자동 전송이 멈추고, 수동으로 누를 때만 다시 보낸다.
        val authCalls = AtomicInteger(0)
        val authCoordinator = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = dispatcher,
            client = AiTranslationClient(
                AiHttpTransport { _, _ ->
                    authCalls.incrementAndGet()
                    AiHttpResponse.HttpResult(401, "")
                },
                defaultRetryDelayMs = 0L,
            ),
            configProvider = {
                AiTranslationCoordinator.Config(true, true, AiProvider.OPENAI, AiProvider.OPENAI, "k", null)
            },
            currentResultProvider = { null },
            onLoadingChanged = {},
            onResultApplied = { _, _ -> false },
            onError = {},
        )
        authCoordinator.onOnDeviceTranslationReady(screenResult("包邮"), isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals(1, authCalls.get())
        repeat(3) {
            authCoordinator.onOnDeviceTranslationReady(screenResult("包邮"), isManual = false)
            testScheduler.advanceUntilIdle()
        }
        assertEquals("401 뒤 자동 전송은 멈춰야 함", 1, authCalls.get())
        authCoordinator.onOnDeviceTranslationReady(screenResult("包邮"), isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals(2, authCalls.get())

        // 답을 읽었지만 검증에서 모두 떨어지면 rejected에만 넣고 자동 전송은 막지 않는다.
        val rejectCalls = AtomicInteger(0)
        val rejectPayloads = mutableListOf<List<String>>()
        val rejectCoordinator = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = dispatcher,
            client = AiTranslationClient(
                AiHttpTransport { req, _ ->
                    rejectCalls.incrementAndGet()
                    val texts = sentTexts(req)
                    rejectPayloads += texts.map { it.second }
                    AiHttpResponse.HttpResult(
                        200,
                        openAiItemsJson(*texts.map { (id, _) -> id to "" }.toTypedArray()),
                    )
                },
                defaultRetryDelayMs = 0L,
            ),
            configProvider = {
                AiTranslationCoordinator.Config(true, true, AiProvider.OPENAI, AiProvider.OPENAI, "k", null)
            },
            currentResultProvider = { null },
            onLoadingChanged = {},
            onResultApplied = { _, _ -> false },
            onError = {},
        )
        rejectCoordinator.onOnDeviceTranslationReady(screenResult("包邮"), isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals(1, rejectCalls.get())
        repeat(3) {
            rejectCoordinator.onOnDeviceTranslationReady(screenResult("包邮"), isManual = false)
            testScheduler.advanceUntilIdle()
        }
        assertEquals("거부 뒤 같은 화면 자동 전송은 없어야 함", 1, rejectCalls.get())
        // 새 문구가 나오면 그 문구만 한 번 보낸다.
        rejectCoordinator.onOnDeviceTranslationReady(screenResult("包邮", "限时活动"), isManual = false)
        testScheduler.advanceUntilIdle()
        assertEquals(2, rejectCalls.get())
        assertEquals(listOf("限时活动"), rejectPayloads.last())
        rejectCoordinator.onOnDeviceTranslationReady(screenResult("包邮"), isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals("수동으로 누르면 거부된 문구도 다시 보낸다", 3, rejectCalls.get())
    }

    @Test
    fun changingModelDoesNotReusePreviousModelCache() = runTest {
        val calls = AtomicInteger(0)
        val transport = AiHttpTransport { req, _ ->
            calls.incrementAndGet()
            val model = JSONObject(req.bodyUtf8).getString("model")
            val texts = sentTexts(req)
            AiHttpResponse.HttpResult(
                200,
                openAiItemsJson(*texts.map { (id, _) -> id to "$model 번역" }.toTypedArray()),
            )
        }
        var customModel: String? = "model-a"
        var current: TranslationResult? = screenResult("包邮")
        val coordinator = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            client = AiTranslationClient(transport, defaultRetryDelayMs = 0L),
            configProvider = {
                AiTranslationCoordinator.Config(
                    true, true, AiProvider.OPENAI, AiProvider.OPENAI, "k", customModel,
                )
            },
            currentResultProvider = { current },
            onLoadingChanged = {},
            onResultApplied = { base, updated ->
                if (current === base) {
                    current = updated
                    true
                } else {
                    false
                }
            },
            onError = {},
        )

        coordinator.onOnDeviceTranslationReady(current!!, isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals("model-a 번역", current!!.items[0].translated)
        assertEquals(1, calls.get())

        customModel = "model-b"
        coordinator.onOnDeviceTranslationReady(current!!, isManual = false)
        testScheduler.advanceUntilIdle()
        assertEquals("이전 모델 캐시를 쓰면 안 됨", 2, calls.get())
        assertEquals("model-b 번역", current!!.items[0].translated)
    }

    @Test
    fun cachedPhrasesAppliedBeforeSendRemainAfterLaterFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val failMode = AtomicBoolean(false)
        val requestPayloads = mutableListOf<JSONObject>()
        val transport = AiHttpTransport { req, _ ->
            if (failMode.get()) {
                AiHttpResponse.HttpResult(500, "")
            } else {
                val body = JSONObject(req.bodyUtf8)
                val userContent = JSONObject(
                    body.getJSONArray("messages").getJSONObject(1).getString("content"),
                )
                synchronized(requestPayloads) { requestPayloads += userContent }
                val items = userContent.getJSONArray("items")
                val pairs = (0 until items.length()).map { i ->
                    val obj = items.getJSONObject(i)
                    obj.getInt("id") to "AI번역:${obj.getString("zh")}"
                }.toTypedArray()
                AiHttpResponse.HttpResult(200, openAiItemsJson(*pairs))
            }
        }
        var current: TranslationResult? = screenResult("官方正品保障")
        val coordinator = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = dispatcher,
            client = AiTranslationClient(transport, defaultRetryDelayMs = 0L),
            configProvider = {
                AiTranslationCoordinator.Config(true, false, AiProvider.OPENAI, AiProvider.OPENAI, "k", null)
            },
            currentResultProvider = { current },
            onLoadingChanged = {},
            onResultApplied = { base, updated ->
                if (current === base) {
                    current = updated
                    true
                } else {
                    false
                }
            },
            onError = {},
        )

        coordinator.onOnDeviceTranslationReady(current!!, isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals("AI번역:官方正品保障", current!!.items[0].translated)

        failMode.set(true)
        val secondScreen = screenResult("官方正品保障", "限时活动新品")
        current = secondScreen
        coordinator.onOnDeviceTranslationReady(secondScreen, isManual = true)
        testScheduler.advanceUntilIdle()

        assertEquals("AI번역:官方正品保障", current!!.items[0].translated)
        assertEquals("폰:限时活动新品", current!!.items[1].translated)
    }

    @Test
    fun connectFailureBlocksAutoSendForSixtySecondsByFakeClock() = runTest {
        val calls = AtomicInteger(0)
        var fakeNowMs = 0L
        val transport = AiHttpTransport { _, _ ->
            val n = calls.incrementAndGet()
            if (n <= 2) {
                AiHttpResponse.NetworkError(timedOut = false, kind = NetworkFailureKind.CONNECT_FAILURE)
            } else {
                AiHttpResponse.HttpResult(200, openAiItemsJson(0 to "번역 包邮"))
            }
        }
        var current: TranslationResult? = screenResult("包邮")
        val coordinator = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            client = AiTranslationClient(transport, defaultRetryDelayMs = 0L),
            nowMs = { fakeNowMs },
            configProvider = {
                AiTranslationCoordinator.Config(true, true, AiProvider.OPENAI, AiProvider.OPENAI, "k", null)
            },
            currentResultProvider = { current },
            onLoadingChanged = {},
            onResultApplied = { base, updated ->
                if (current === base) {
                    current = updated
                    true
                } else {
                    false
                }
            },
            onError = {},
        )

        coordinator.onOnDeviceTranslationReady(current!!, isManual = true)
        testScheduler.advanceUntilIdle()
        assertEquals(2, calls.get())

        fakeNowMs = 30_000L
        coordinator.onOnDeviceTranslationReady(current!!, isManual = false)
        testScheduler.advanceUntilIdle()
        assertEquals("60초 안에는 자동 전송이 없어야 함", 2, calls.get())

        fakeNowMs = 61_000L
        coordinator.onOnDeviceTranslationReady(current!!, isManual = false)
        testScheduler.advanceUntilIdle()
        assertEquals("60초가 지나면 한 번 더 보낸다", 3, calls.get())
        assertEquals("번역 包邮", current!!.items[0].translated)
    }

    @Test
    fun concurrentStartsLeaveOnlyOneLiveRequest() = runBlocking {
        val handles = mutableListOf<AiCallHandle>()
        val entered = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val transport = AiHttpTransport { req, handle ->
            synchronized(handles) {
                handles += handle
                if (handles.size == 2) secondEntered.countDown()
            }
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            val texts = sentTexts(req)
            AiHttpResponse.HttpResult(
                200,
                openAiItemsJson(*texts.map { (id, zh) -> id to "번역 $zh" }.toTypedArray()),
            )
        }
        var current: TranslationResult? = screenResult("包邮")
        val coordinator = AiTranslationCoordinator(
            scope = this,
            ioDispatcher = Dispatchers.IO,
            client = AiTranslationClient(transport, defaultRetryDelayMs = 0L),
            configProvider = {
                AiTranslationCoordinator.Config(true, false, AiProvider.OPENAI, AiProvider.OPENAI, "k", null)
            },
            currentResultProvider = { current },
            onLoadingChanged = {},
            onResultApplied = { base, updated ->
                if (current === base) {
                    current = updated
                    true
                } else {
                    false
                }
            },
            onError = {},
        )
        val screen = current!!
        val first = Thread { coordinator.onOnDeviceTranslationReady(screen, isManual = true) }
        val second = Thread { coordinator.onOnDeviceTranslationReady(screen, isManual = true) }
        first.start()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        second.start()
        first.join(5_000)
        second.join(5_000)
        assertTrue(secondEntered.await(5, TimeUnit.SECONDS))
        val snapshotHandles = synchronized(handles) { handles.toList() }
        assertEquals(2, snapshotHandles.size)
        assertTrue(
            "먼저 등록된 요청은 취소되어야 함: ${snapshotHandles.map { it.isCancelled }}",
            snapshotHandles.count { it.isCancelled } == 1,
        )
        release.countDown()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline &&
            current!!.items[0].translated != "번역 包邮"
        ) {
            Thread.sleep(10)
        }
        assertEquals("번역 包邮", current!!.items[0].translated)
    }

    /** 보낸 본문을 모으고 [answer]로 답하는 화면. topic은 [topic]이 null이 아닐 때만 답에 넣는다. */
    private inner class FakeScreen(scope: TestScope, auto: Boolean) {
        val payloads = mutableListOf<JSONObject>()
        var current: TranslationResult? = null
        var topic: String? = null
        var answer: (String) -> String = { "번역 $it" }
        var onRequest: () -> Unit = {}
        private val scheduler = scope.testScheduler

        val coordinator = AiTranslationCoordinator(
            scope = scope,
            ioDispatcher = StandardTestDispatcher(scope.testScheduler),
            client = AiTranslationClient(
                AiHttpTransport { req, _ ->
                    val messages = JSONObject(req.bodyUtf8).getJSONArray("messages")
                    payloads += JSONObject(messages.getJSONObject(1).getString("content"))
                    onRequest()
                    val items = JSONArray()
                    for ((id, zh) in sentTexts(req)) items.put(JSONObject().put("id", id).put("ko", answer(zh)))
                    val content = JSONObject().put("items", items).putOpt("topic", topic)
                    val message = JSONObject().put("content", content.toString())
                    val choice = JSONObject().put("finish_reason", "stop").put("message", message)
                    AiHttpResponse.HttpResult(
                        200, JSONObject().put("choices", JSONArray().put(choice)).toString(),
                    )
                },
                defaultRetryDelayMs = 0L,
            ),
            configProvider = {
                AiTranslationCoordinator.Config(true, auto, AiProvider.OPENAI, AiProvider.OPENAI, "k", null)
            },
            currentResultProvider = { current },
            onLoadingChanged = {},
            onResultApplied = { base, updated ->
                (current === base).also { if (it) current = updated }
            },
            onError = {},
        )

        fun show(vararg sources: String, manual: Boolean) {
            current = screenResult(*sources)
            coordinator.onOnDeviceTranslationReady(current!!, isManual = manual)
            scheduler.advanceUntilIdle()
        }

        fun sent(index: Int): List<String> = payloads[index].getJSONArray("items").let { items ->
            (0 until items.length()).map { items.getJSONObject(it).getString("zh") }
        }
    }

    /** 답에서 일부 문구를 빼거나 빈 번역·중복 id를 흉내 내는 화면. */
    private inner class OmitScreen(scope: TestScope) {
        val payloads = mutableListOf<JSONObject>()
        var current: TranslationResult? = null
        var omitZh: Set<String> = emptySet()
        var emptyZh: Set<String> = emptySet()
        var duplicateFirst = false
        private val scheduler = scope.testScheduler

        val coordinator = AiTranslationCoordinator(
            scope = scope,
            ioDispatcher = StandardTestDispatcher(scope.testScheduler),
            client = AiTranslationClient(
                AiHttpTransport { req, _ ->
                    val messages = JSONObject(req.bodyUtf8).getJSONArray("messages")
                    payloads += JSONObject(messages.getJSONObject(1).getString("content"))
                    val items = JSONArray()
                    for ((id, zh) in sentTexts(req)) {
                        if (zh in omitZh) continue
                        items.put(JSONObject().put("id", id).put("ko", if (zh in emptyZh) "" else "번역 $zh"))
                    }
                    if (duplicateFirst && items.length() > 0) {
                        val first = items.getJSONObject(0)
                        val withDuplicate = JSONArray().put(first)
                        for (j in 0 until items.length()) withDuplicate.put(items.getJSONObject(j))
                        AiHttpResponse.HttpResult(
                            200,
                            openAiItemsJson(*parsePairs(withDuplicate)),
                        )
                    } else {
                        AiHttpResponse.HttpResult(200, itemsJson(items))
                    }
                },
                defaultRetryDelayMs = 0L,
            ),
            configProvider = {
                AiTranslationCoordinator.Config(true, true, AiProvider.OPENAI, AiProvider.OPENAI, "k", null)
            },
            currentResultProvider = { current },
            onLoadingChanged = {},
            onResultApplied = { base, updated ->
                (current === base).also { if (it) current = updated }
            },
            onError = {},
        )

        private fun parsePairs(items: JSONArray): Array<Pair<Int, String>> =
            (0 until items.length()).map { i ->
                val o = items.getJSONObject(i)
                o.getInt("id") to o.getString("ko")
            }.toTypedArray()

        private fun itemsJson(items: JSONArray): String {
            val content = JSONObject().put("items", items)
            val message = JSONObject().put("content", content.toString())
            val choice = JSONObject().put("finish_reason", "stop").put("message", message)
            return JSONObject().put("choices", JSONArray().put(choice)).toString()
        }

        fun show(vararg sources: String, manual: Boolean) {
            current = screenResult(*sources)
            coordinator.onOnDeviceTranslationReady(current!!, isManual = manual)
            scheduler.advanceUntilIdle()
        }

        fun sent(index: Int): List<String> = payloads[index].getJSONArray("items").let { items ->
            (0 until items.length()).map { items.getJSONObject(it).getString("zh") }
        }
    }

    @Test
    fun autoRunSendsCachedPhrasesOnlyAsContextWithoutExtraRequests() = runTest {
        val screen = FakeScreen(this, auto = true)
        screen.show("包邮", "正品", manual = false)
        screen.show("包邮", "正品", "显卡", manual = false)
        repeat(5) { screen.show("包邮", "正品", "显卡", manual = false) }

        assertEquals(2, screen.payloads.size)
        assertEquals(listOf("显卡"), screen.sent(1))
        val context = screen.payloads[1].getJSONArray("context")
        assertEquals(2, context.length())
        assertEquals("包邮", context.getJSONObject(0).getString("zh"))
        assertEquals("번역 包邮", context.getJSONObject(0).getString("ko"))
    }

    @Test
    fun manualPressResendsPhrasesOfAnotherSessionOnlyOnce() = runTest {
        val screen = FakeScreen(this, auto = true)
        screen.show("包邮", "显卡", manual = true)
        // 다른 화면: 겹치는 문구가 4개 중 1개(25%)뿐이다.
        val other = arrayOf("包邮", "衣服", "裤子", "鞋子")
        repeat(3) { screen.show(*other, manual = false) }
        assertEquals("자동 번역은 캐시에 없는 문구만 보낸다", 2, screen.payloads.size)
        assertEquals(listOf("衣服", "裤子", "鞋子"), screen.sent(1))

        screen.answer = { "새 번역 $it" }
        var shownWhileWaiting: String? = null
        screen.onRequest = { shownWhileWaiting = screen.current!!.items[0].translated }
        screen.show(*other, manual = true)
        assertEquals(listOf("包邮"), screen.sent(2))
        assertEquals("번역 包邮", shownWhileWaiting)
        assertEquals("새 번역 包邮", screen.current!!.items[0].translated)

        screen.show(*other, manual = true)
        screen.show(*other, manual = false)
        assertEquals("같은 세션의 문구는 다시 보내지 않는다", 3, screen.payloads.size)
    }

    @Test
    fun rejectedResendKeepsTheOldTranslationAndIsNotRepeated() = runTest {
        val screen = FakeScreen(this, auto = true)
        screen.show("包邮", manual = true)
        screen.show("衣服", manual = true)
        screen.answer = { "" }
        repeat(3) { screen.show("包邮", manual = true) }
        repeat(3) { screen.show("包邮", manual = false) }

        assertEquals(3, screen.payloads.size)
        assertEquals("번역 包邮", screen.current!!.items[0].translated)
    }

    @Test
    fun previousTopicFollowsOnlyTheSameScreenAndIsClearedWithTheCache() = runTest {
        val screen = FakeScreen(this, auto = true)
        screen.topic = "그래픽카드 상품 목록"
        screen.show("包邮", "显卡", manual = true)
        assertFalse(screen.payloads[0].has("previous_topic"))
        screen.show("包邮", "显卡", "主板", manual = true)
        assertEquals("그래픽카드 상품 목록", screen.payloads[1].getString("previous_topic"))

        screen.show("衣服", manual = true)
        assertFalse(screen.payloads[2].has("previous_topic"))

        screen.coordinator.clearCache()
        screen.show("衣服", manual = true)
        assertFalse(screen.payloads[3].has("previous_topic"))
    }

    @Test
    fun lateTopicOfAnotherScreenIsDropped() = runTest {
        val screen = FakeScreen(this, auto = false)
        screen.topic = "그래픽카드 상품 목록"
        screen.onRequest = {
            // 답을 기다리는 동안 자동 번역으로 다른 화면이 나온 상황
            screen.onRequest = {}
            screen.current = screenResult("衣服")
            screen.coordinator.onOnDeviceTranslationReady(screen.current!!, isManual = false)
        }
        screen.show("显卡", manual = true)
        screen.show("衣服", manual = true)

        assertEquals(2, screen.payloads.size)
        assertFalse(screen.payloads[1].has("previous_topic"))
    }

    @Test
    fun missingTwoOfTenResentOnceOnNextAutoUpdateThenStops() = runTest {
        val screen = OmitScreen(this)
        val sources = (0 until 10).map { "商品文案$it" }.toTypedArray()
        val missing = setOf("商品文案8", "商品文案9")
        screen.omitZh = missing

        screen.show(*sources, manual = true)
        // 답을 받자마자 연쇄 요청은 만들지 않는다.
        assertEquals(1, screen.payloads.size)
        assertEquals(sources.toList(), screen.sent(0))

        screen.show(*sources, manual = false)
        assertEquals(2, screen.payloads.size)
        assertEquals(listOf("商品文案8", "商品文案9"), screen.sent(1))

        // 두 번째에도 빠지면 rejected가 되어 더는 보내지 않는다.
        screen.show(*sources, manual = false)
        assertEquals(2, screen.payloads.size)

        // 수동으로 누르면 다시 보낼 수 있다.
        screen.omitZh = emptySet()
        screen.show(*sources, manual = true)
        assertEquals(3, screen.payloads.size)
        assertEquals(listOf("商品文案8", "商品文案9"), screen.sent(2))
    }

    @Test
    fun allMissingIsRejectedWithoutRetry() = runTest {
        val screen = OmitScreen(this)
        screen.omitZh = setOf("商品文案0", "商品文案1", "商品文案2")

        screen.show("商品文案0", "商品文案1", "商品文案2", manual = true)
        assertEquals(1, screen.payloads.size)

        screen.show("商品文案0", "商品文案1", "商品文案2", manual = false)
        assertEquals(1, screen.payloads.size)
    }

    @Test
    fun duplicateIdAndEmptyKoAreRejectedNotMissing() = runTest {
        val dup = OmitScreen(this)
        dup.duplicateFirst = true
        val sources = arrayOf("商品文案0", "商品文案1", "商品文案2")
        dup.show(*sources, manual = true)
        assertEquals(1, dup.payloads.size)
        dup.show(*sources, manual = false)
        assertEquals("중복 id는 빠짐으로 보지 않고 rejected로 둔다", 1, dup.payloads.size)

        val empty = OmitScreen(this)
        empty.emptyZh = setOf("商品文案1")
        empty.show(*sources, manual = true)
        assertEquals(1, empty.payloads.size)
        empty.show(*sources, manual = false)
        assertEquals("빈 ko는 빠짐으로 보지 않고 rejected로 둔다", 1, empty.payloads.size)
    }

    @Test
    fun missingRetryIsOnceAcrossSessionsAndResetByClearCache() = runTest {
        val screen = OmitScreen(this)
        screen.omitZh = setOf("共同商品")
        fun transmissionsOfCommon(): Int = screen.payloads.indices.count { idx ->
            "共同商品" in screen.sent(idx)
        }

        val screenA = arrayOf("共同商品", "甲商品一", "甲商品二", "甲商品三")
        // 겹침 25%라 A와 B는 서로 다른 세션이다.
        val screenB = arrayOf("完全不同一", "完全不同二", "完全不同三", "共同商品")

        screen.show(*screenA, manual = true)
        screen.show(*screenB, manual = false)
        screen.show(*screenA, manual = false)
        screen.show(*screenB, manual = false)
        screen.show(*screenA, manual = false)

        // 세션을 오가도 빠진 문구의 자동 전송은 처음과 재요청 한 번, 총 2번까지만이다.
        assertEquals(2, transmissionsOfCommon())

        screen.coordinator.clearCache()
        screen.show(*screenA, manual = false)
        assertEquals(3, transmissionsOfCommon())
        screen.show(*screenA, manual = false)
        assertEquals(4, transmissionsOfCommon())
        screen.show(*screenA, manual = false)
        assertEquals(4, transmissionsOfCommon())
    }

    @Test
    fun salesPhraseOnlyScreenSendsNoRequestAndMixedLineIsSent() = runTest {
        val screen = FakeScreen(this, auto = true)

        screen.show("已售1.2万+", manual = true)
        assertEquals(0, screen.payloads.size)

        screen.show("已售1.2万+", "限时8折 连衣裙", manual = true)
        assertEquals(1, screen.payloads.size)
        assertEquals(listOf("限时8折 连衣裙"), screen.sent(0))
        val context = screen.payloads[0].getJSONArray("context")
        assertEquals(1, context.length())
        assertEquals("已售1.2万+", context.getJSONObject(0).getString("zh"))
        assertEquals("폰:已售1.2万+", context.getJSONObject(0).getString("ko"))
    }
}
