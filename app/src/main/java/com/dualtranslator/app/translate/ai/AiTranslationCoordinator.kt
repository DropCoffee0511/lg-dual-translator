package com.dualtranslator.app.translate.ai

import com.dualtranslator.app.core.AiErrorCategory
import com.dualtranslator.app.core.AiProtocol
import com.dualtranslator.app.core.AiProvider
import com.dualtranslator.app.core.BlockFilter
import com.dualtranslator.app.core.Glossary
import com.dualtranslator.app.core.GlossaryTerm
import com.dualtranslator.app.core.ScreenContext
import com.dualtranslator.app.core.TranslationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AiTranslationCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val client: AiTranslationClient,
    private val cache: AiMemoryCache = AiMemoryCache(),
    private val glossary: Glossary = Glossary(emptyList()),
    private val glossaryTerms: List<GlossaryTerm> = glossary.terms,
    private val configProvider: () -> Config,
    private val currentResultProvider: () -> TranslationResult?,
    private val onLoadingChanged: (Boolean) -> Unit,
    private val onResultApplied: (baseResult: TranslationResult, updated: TranslationResult) -> Boolean,
    private val onError: (AiErrorCategory) -> Unit,
    private val onLogged: (items: Int, tookMs: Long, status: Int) -> Unit = { _, _, _ -> },
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    data class Config(
        val aiEnabled: Boolean,
        val aiAutoTranslate: Boolean,
        val provider: AiProvider,
        val consentedProvider: AiProvider? = provider,
        val apiKey: String?,
        val customModel: String?,
        val captureRunning: Boolean = true,
    )

    private val lock = Any()
    private var activeJob: Job? = null
    private var activeHandle: AiCallHandle? = null
    private var lastCacheScopeKey: String? = null
    private var autoRunPending = false
    private var autoHardBlocked = false
    private var autoBlockedUntilMs: Long = 0L

    // 이어진 같은 화면을 한 세션으로 본다. 주제와 캐시 번역이 어느 화면의 것인지 가리는 데 쓴다.
    private var session = 0
    private var sessionPhrases: Set<String> = emptySet()
    private var sessionTopic: String? = null

    // 검증에서 떨어진 문구를 자동 번역이 반복해서 보내 요금이 쌓이지 않게 한다.
    private val rejected = AiMemoryCache()

    // 답에서 빠진 문구를 세션과 상관없이 한 번만 다시 보낼 수 있게 재시도한 키를 모아 둔다.
    // rejected처럼 크기 제한이 있는 캐시를 써서 무한히 커지지 않게 한다. clearCache에서만 지운다.
    private val missingRetried = AiMemoryCache()

    fun onOnDeviceTranslationReady(baseResult: TranslationResult, isManual: Boolean) {
        val config = configProvider()
        val effectiveModel = effectiveModel(config)
        val scopeKey = AiProtocol.phraseCacheKey(config.provider, effectiveModel, "")
        synchronized(lock) {
            if (lastCacheScopeKey != null && lastCacheScopeKey != scopeKey) {
                clearCache()
                autoHardBlocked = false
                autoBlockedUntilMs = 0L
            }
            lastCacheScopeKey = scopeKey
        }

        if (!config.aiEnabled) {
            clearCache()
            synchronized(lock) {
                autoHardBlocked = false
                autoBlockedUntilMs = 0L
            }
            cancelInFlight()
            return
        }
        if (config.consentedProvider != config.provider) {
            cancelInFlight()
            return
        }
        val apiKey = config.apiKey?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            cancelInFlight()
            return
        }
        if (!config.captureRunning) {
            cancelInFlight()
            return
        }

        val (currentSession, previousTopic) = enterScreen(baseResult)

        if (!isManual && !config.aiAutoTranslate) {
            // 자동 번역은 진행 중인 요청을 취소하지 않는다. 움직이는 배너 때문에 요청이 끝나지 못하는 일을 막는다.
            applyCachedPhrases(baseResult, config.provider, effectiveModel)
            return
        }
        if (!isManual) {
            val blocked = synchronized(lock) {
                autoHardBlocked || nowMs() < autoBlockedUntilMs
            }
            if (blocked) {
                applyCachedPhrases(baseResult, config.provider, effectiveModel)
                return
            }
            val waitForActive = synchronized(lock) {
                (activeJob != null).also { if (it) autoRunPending = true }
            }
            if (waitForActive) {
                applyCachedPhrases(baseResult, config.provider, effectiveModel)
                return
            }
        } else {
            synchronized(lock) {
                autoHardBlocked = false
                autoBlockedUntilMs = 0L
            }
        }
        cancelInFlight()
        // 캐시에 있는 문구를 먼저 화면에 반영한 뒤, 없는 문구만 보낸다.
        applyCachedPhrases(baseResult, config.provider, effectiveModel)

        fun keyOf(source: String) = AiProtocol.phraseCacheKey(config.provider, effectiveModel, source)
        val sources = baseResult.items.map { it.source }.toSet()
        val cached = sources.mapNotNull { source -> cache.entry(keyOf(source))?.let { source to it } }.toMap()
        // 직접 누르면 다른 화면의 맥락으로 만든 번역과 떨어진 문구도 다시 보낸다.
        val excludedSources = sources.filterTo(HashSet()) { source ->
            val entry = cached[source]
            if (isManual) entry?.session == currentSession else entry != null || rejected.get(keyOf(source)) != null
        }
        val batch = AiProtocol.prepareBatch(
            result = baseResult,
            glossary = glossaryForBatch(),
            provider = config.provider,
            apiKey = apiKey,
            customModel = config.customModel,
            excludeSources = excludedSources,
            cachedTranslations = cached.mapValues { it.value.translation },
            previousTopic = previousTopic,
        ) ?: return

        val handle = AiCallHandle()
        val job = scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
            val startedNs = System.nanoTime()
            var succeeded = false
            try {
                val outcome = client.send(batch, handle) {
                    val currentConfig = configProvider()
                    currentConfig.aiEnabled &&
                        currentConfig.provider == batch.provider &&
                        currentConfig.consentedProvider == batch.provider &&
                        currentConfig.captureRunning &&
                        currentConfig.apiKey?.trim() == apiKey
                }
                val tookMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
                if (handle.isCancelled || outcome is AiTranslationClient.Outcome.Cancelled) {
                    return@launch
                }

                when (outcome) {
                    is AiTranslationClient.Outcome.Success -> {
                        val parsed = AiProtocol.parseResponse(batch.provider, outcome.rawBody)
                        val merged = AiProtocol.validateAndMerge(
                            baseResult,
                            batch.sentItems,
                            parsed,
                            batch.provider,
                        )
                        onLogged(batch.sentItems.size, tookMs, outcome.statusCode)
                        if (parsed is AiProtocol.ParseOutcome.Invalid) {
                            // 답을 읽지 못한 경우는 문구를 rejected에 넣고 60초만 자동 전송을 멈춘다.
                            for (sent in batch.sentItems) {
                                rejected.put(
                                    AiProtocol.phraseCacheKey(
                                        batch.provider,
                                        batch.model,
                                        sent.originalSource,
                                    ),
                                    "",
                                )
                            }
                            synchronized(lock) {
                                autoBlockedUntilMs = nowMs() + AUTO_BLOCK_DURATION_MS
                            }
                            if (!handle.isCancelled &&
                                (isManual || currentResultProvider() === baseResult)
                            ) {
                                onError(AiErrorCategory.OTHER)
                            }
                            return@launch
                        }
                        val parsedOk = parsed as AiProtocol.ParseOutcome.Parsed
                        rememberTopic(parsedOk.topic, currentSession, handle)
                        // 답에 id 자체가 없던 문구만 빠짐으로 본다. 중복·빈 ko·검증 탈락은 rejected로 둔다.
                        val missingIds = batch.sentItems
                            .filter { it.id !in parsedOk.translationsById && it.id !in parsedOk.duplicateIds }
                            .map { it.id }
                            .toSet()
                        val allMissing = missingIds.size == batch.sentItems.size
                        for (sent in batch.sentItems) {
                            val key = AiProtocol.phraseCacheKey(batch.provider, batch.model, sent.originalSource)
                            // 다시 보낸 문구의 답이 떨어지면 기존 번역을 이 세션 것으로 삼아 누를 때마다 보내지 않는다.
                            val ko = merged.acceptedTranslations[sent.id] ?: cache.get(key)
                            if (ko != null) {
                                cache.put(key, ko, currentSession)
                                missingRetried.remove(key)
                            } else if (sent.id in missingIds && !allMissing) {
                                // 빠진 문구는 세션과 상관없이 한 번만 다시 보내고, 두 번째에도 빠지면 rejected에 넣는다.
                                if (missingRetried.get(key) != null) {
                                    rejected.put(key, "")
                                } else {
                                    missingRetried.put(key, "")
                                }
                            } else {
                                rejected.put(key, "")
                            }
                        }
                        if (merged.wholeResponseInvalid) {
                            // 읽었지만 검증에서 모두 떨어진 경우는 rejected에만 넣고 자동 전송을 막지 않는다.
                            if (!handle.isCancelled &&
                                (isManual || currentResultProvider() === baseResult)
                            ) {
                                onError(AiErrorCategory.OTHER)
                            }
                            return@launch
                        }
                        // 답이 늦게 도착했으면 현재 화면에서 원문이 같은 항목에만 반영한다.
                        if (!handle.isCancelled) {
                            succeeded = true
                            // 겹치는 문구가 없는 화면에 AI 표시가 붙지 않도록 바뀐 것이 있을 때만 알린다.
                            currentResultProvider()?.let { target ->
                                val updated = applyPhrasesTo(target, batch.provider, batch.model)
                                if (updated != target) onResultApplied(target, updated)
                            }
                        }
                    }

                    is AiTranslationClient.Outcome.Failure -> {
                        onLogged(batch.sentItems.size, tookMs, outcome.statusCode)
                        val hardBlocked = when (outcome.category) {
                            AiErrorCategory.AUTH_KEY_ERROR,
                            AiErrorCategory.QUOTA_OR_BILLING,
                            AiErrorCategory.MODEL_NOT_FOUND,
                            AiErrorCategory.REQUEST_REJECTED -> true
                            AiErrorCategory.NETWORK_OR_TIMEOUT -> false
                            else -> outcome.statusCode !in 500..599
                        }
                        synchronized(lock) {
                            if (hardBlocked) {
                                autoHardBlocked = true
                            } else {
                                autoBlockedUntilMs = nowMs() + AUTO_BLOCK_DURATION_MS
                            }
                        }
                        if (!handle.isCancelled &&
                            (isManual || currentResultProvider() === baseResult)
                        ) {
                            onError(outcome.category)
                        }
                    }

                    is AiTranslationClient.Outcome.Cancelled -> Unit
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                val tookMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
                onLogged(batch.sentItems.size, tookMs, -1)
                synchronized(lock) { autoHardBlocked = true }
                if (!handle.isCancelled &&
                    (isManual || currentResultProvider() === baseResult)
                ) {
                    onError(AiErrorCategory.OTHER)
                }
            } finally {
                if (clearIfCurrent(handle) && succeeded) {
                    currentResultProvider()?.let { onOnDeviceTranslationReady(it, isManual = false) }
                }
            }
        }

        synchronized(lock) {
            val oldJob = activeJob
            val oldHandle = activeHandle
            activeHandle = handle
            activeJob = job
            onLoadingChanged(true)
            job.start()
            oldHandle?.cancel()
            oldJob?.cancel()
        }
    }

    fun clearCache() {
        cache.clear()
        rejected.clear()
        missingRetried.clear()
        synchronized(lock) { startSession(emptySet()) }
    }

    /** 지금 화면의 세션 번호와, 같은 화면을 앞서 번역할 때 받은 주제를 돌려준다. */
    private fun enterScreen(result: TranslationResult): Pair<Int, String?> {
        val phrases = result.items.map { it.source }.filterTo(HashSet()) { BlockFilter.hasHan(it) }
        return synchronized(lock) {
            if (ScreenContext.isSameScreen(sessionPhrases, phrases)) sessionPhrases = phrases else startSession(phrases)
            session to sessionTopic
        }
    }

    private fun startSession(phrases: Set<String>) {
        session++
        sessionPhrases = phrases
        sessionTopic = null
    }

    private fun rememberTopic(topic: String?, requestSession: Int, handle: AiCallHandle) {
        synchronized(lock) {
            // 답을 기다리는 동안 화면이 바뀌었거나 캐시를 비웠으면 그 주제는 버린다.
            if (topic != null && requestSession == session && !handle.isCancelled) sessionTopic = topic
        }
    }

    private fun effectiveModel(config: Config): String =
        config.customModel?.trim()?.takeIf { it.isNotEmpty() } ?: config.provider.defaultModel

    private fun glossaryForBatch(): Glossary =
        if (glossary.terms.isNotEmpty() || glossary.domainHints.isNotEmpty()) {
            glossary
        } else {
            Glossary(glossaryTerms)
        }

    private fun applyCachedPhrases(
        baseResult: TranslationResult,
        provider: AiProvider,
        model: String,
    ) {
        val updated = applyPhrasesTo(baseResult, provider, model)
        val changedCount = updated.items.indices.count {
            updated.items[it] != baseResult.items[it]
        }
        if (changedCount == 0) return
        onResultApplied(baseResult, updated)
        onLogged(changedCount, 0L, 0)
    }

    private fun applyPhrasesTo(
        target: TranslationResult,
        provider: AiProvider,
        model: String,
    ): TranslationResult {
        val updatedItems = target.items.map { item ->
            val ko = cache.get(AiProtocol.phraseCacheKey(provider, model, item.source))
            // AI 답이 폰 번역과 같아도 출처는 AI로 표시한다.
            if (ko != null && (ko != item.translated || item.aiProviderId != provider.id)) {
                item.copy(translated = ko, aiProviderId = provider.id)
            } else {
                item
            }
        }
        return target.copy(items = updatedItems)
    }

    fun cancelInFlight() {
        val (jobToCancel, handleToCancel) = synchronized(lock) {
            val j = activeJob
            val h = activeHandle
            activeJob = null
            activeHandle = null
            autoRunPending = false
            if (j != null || h != null) onLoadingChanged(false)
            j to h
        }
        handleToCancel?.cancel()
        jobToCancel?.cancel()
    }

    fun clearAutoBlock() {
        synchronized(lock) {
            autoHardBlocked = false
            autoBlockedUntilMs = 0L
        }
    }

    /**
     * 고정 문구 "你好"만 전송해 연결·인증·모델 정상 여부를 확인한다. 성공 시 null, 실패 시 오류 분류를 돌려준다.
     */
    suspend fun testConnection(
        provider: AiProvider,
        apiKey: String,
        customModel: String?,
    ): AiErrorCategory? {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) return AiErrorCategory.AUTH_KEY_ERROR
        val batch = AiProtocol.prepareConnectionTest(provider, trimmedKey, customModel)
        val handle = AiCallHandle()
        val startedNs = System.nanoTime()
        return withContext(ioDispatcher) {
            val outcome = client.send(batch, handle)
            val tookMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
            when (outcome) {
                is AiTranslationClient.Outcome.Success -> {
                    onLogged(1, tookMs, outcome.statusCode)
                    val parsed = AiProtocol.parseResponse(provider, outcome.rawBody)
                    val dummyBase = TranslationResult(
                        items = emptyList(),
                        frameWidth = 1,
                        frameHeight = 1,
                        translationFailed = false,
                    )
                    val merged = AiProtocol.validateAndMerge(dummyBase, batch.sentItems, parsed)
                    if (merged.wholeResponseInvalid) AiErrorCategory.OTHER else null
                }
                is AiTranslationClient.Outcome.Failure -> {
                    onLogged(1, tookMs, outcome.statusCode)
                    outcome.category
                }
                is AiTranslationClient.Outcome.Cancelled -> AiErrorCategory.OTHER
            }
        }
    }

    private companion object {
        const val AUTO_BLOCK_DURATION_MS = 60_000L
    }

    /** 요청 중에 미뤄 둔 자동 번역이 있으면 true를 돌려준다. */
    private fun clearIfCurrent(handle: AiCallHandle): Boolean {
        var runPending = false
        synchronized(lock) {
            if (activeHandle === handle) {
                activeHandle = null
                activeJob = null
                runPending = autoRunPending
                autoRunPending = false
                onLoadingChanged(false)
            }
        }
        return runPending
    }
}
