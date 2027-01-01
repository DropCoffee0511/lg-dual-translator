package com.dualtranslator.app.ui

import android.annotation.SuppressLint
import android.app.Application
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.Display
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dualtranslator.app.R
import com.dualtranslator.app.capture.CaptureRepository
import com.dualtranslator.app.capture.GraySampler
import com.dualtranslator.app.core.AiErrorCategory
import com.dualtranslator.app.core.AiProvider
import com.dualtranslator.app.core.BlockFilter
import com.dualtranslator.app.core.FloatingButtonPosition
import com.dualtranslator.app.core.FrameDiffMonitor
import com.dualtranslator.app.core.Glossary
import com.dualtranslator.app.core.OverlayLayout
import com.dualtranslator.app.core.TranslationResult
import com.dualtranslator.app.ocr.MlKitOcrEngine
import com.dualtranslator.app.ocr.PriceRecoveringOcrEngine
import com.dualtranslator.app.ocr.QuantityUnitRecoveringOcrEngine
import com.dualtranslator.app.pipeline.SingleFlight
import com.dualtranslator.app.pipeline.TranslationPipeline
import com.dualtranslator.app.settings.SecretStore
import com.dualtranslator.app.settings.SettingsStore
import com.dualtranslator.app.translate.GlossaryTranslator
import com.dualtranslator.app.translate.MlKitTranslatorEngine
import com.dualtranslator.app.translate.ModelState
import com.dualtranslator.app.translate.ai.AiMemoryCache
import com.dualtranslator.app.translate.ai.AiTranslationClient
import com.dualtranslator.app.translate.ai.AiTranslationCoordinator
import com.dualtranslator.app.translate.ai.HttpsUrlConnectionTransport
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ScreenNoticeType {
    NONE,
    PROTECTED_SCREEN,
    NO_CHINESE_FOUND,
    TRANSLATION_FAILED,
    OCR_FAILED,
    NO_FRAME_YET,
}

@StringRes
fun AiErrorCategory.toNoticeStringRes(): Int = when (this) {
    AiErrorCategory.AUTH_KEY_ERROR -> R.string.ai_error_auth_key
    AiErrorCategory.QUOTA_OR_BILLING -> R.string.ai_error_quota_billing
    AiErrorCategory.MODEL_NOT_FOUND -> R.string.ai_error_model_not_found
    AiErrorCategory.REQUEST_REJECTED -> R.string.ai_error_request_rejected
    AiErrorCategory.NETWORK_OR_TIMEOUT -> R.string.ai_error_network_timeout
    AiErrorCategory.OTHER -> R.string.ai_error_other
}

data class MainUiState(
    val captureRunning: Boolean = false,
    val busy: Boolean = false,
    val autoTranslate: Boolean = false,
    val listMode: Boolean = false,
    val textScale: OverlayLayout.TextScale = OverlayLayout.TextScale.NORMAL,
    val cnyRate: Double = SettingsStore.DEFAULT_CNY_RATE,
    val onDefaultDisplay: Boolean = false,
    val lastBitmap: Bitmap? = null,
    val lastResult: TranslationResult? = null,
    val noticeType: ScreenNoticeType = ScreenNoticeType.NONE,
    val aiEnabled: Boolean = false,
    val aiAutoTranslate: Boolean = false,
    val aiProvider: AiProvider = AiProvider.GEMINI,
    val aiConsentedProvider: AiProvider? = null,
    val aiLoading: Boolean = false,
    val aiApplied: Boolean = false,
    val aiNoticeCategory: AiErrorCategory? = null,
) {
    @get:StringRes
    val noticeTextRes: Int?
        get() = when (noticeType) {
            ScreenNoticeType.NONE -> null
            ScreenNoticeType.PROTECTED_SCREEN -> R.string.notice_protected_screen
            ScreenNoticeType.NO_CHINESE_FOUND -> R.string.notice_no_chinese_found
            ScreenNoticeType.TRANSLATION_FAILED -> R.string.notice_translation_failed
            ScreenNoticeType.OCR_FAILED -> R.string.notice_ocr_failed
            ScreenNoticeType.NO_FRAME_YET -> R.string.notice_no_frame_yet
        }

    val showDownloadModelButton: Boolean
        get() = noticeType == ScreenNoticeType.TRANSLATION_FAILED
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsStore = SettingsStore(application)
    private val secretStore = SecretStore(application)

    private val glossary: Glossary = application.assets
        .open(GLOSSARY_ASSET_NAME)
        .bufferedReader(Charsets.UTF_8)
        .use { Glossary.fromJson(it.readText()) }

    private val mlKitTranslator = MlKitTranslatorEngine(application)
    // 용어 사전 치환·보정이 빠지지 않도록 반드시 GlossaryTranslator로 감싸 파이프라인에 연결한다.
    private val glossaryTranslator = GlossaryTranslator(mlKitTranslator, glossary)
    private val mlKitOcrEngine = MlKitOcrEngine()
    private val ocrEngine = QuantityUnitRecoveringOcrEngine(
        delegate = PriceRecoveringOcrEngine(mlKitOcrEngine),
        reReader = mlKitOcrEngine,
    )
    private val pipeline = TranslationPipeline(
        ocr = ocrEngine,
        translator = glossaryTranslator,
        statusBarHeight = readStatusBarHeight(application),
        onOcrTimed = { lastOcrMs = it },
        glossary = glossary,
    )
    private var runCount = 0
    @Volatile private var lastOcrMs = 0L

    private val monitorLock = Any()
    private val frameDiffMonitor = FrameDiffMonitor()

    private val manualTriggerLock = Any()
    private val markBaselineAfterRun = AtomicBoolean(false)
    private val allowReuseLastBitmap = AtomicBoolean(false)

    // 캡처·OCR·번역은 모두 Dispatchers.Default에서 돌도록 전용 코루틴 컨텍스트를 쓴다.
    private val pipelineScope = CoroutineScope(viewModelScope.coroutineContext + Dispatchers.Default)
    private val singleFlight = SingleFlight(pipelineScope) {
        executeTranslation()
    }

    private val mutableUiState = MutableStateFlow(
        MainUiState(
            captureRunning = CaptureRepository.status.value.running,
            busy = false,
            autoTranslate = settingsStore.autoTranslate,
            listMode = settingsStore.listMode,
            textScale = settingsStore.textScale,
            cnyRate = settingsStore.cnyRate,
            aiEnabled = settingsStore.aiEnabled,
            aiAutoTranslate = settingsStore.aiAutoTranslate,
            aiProvider = settingsStore.aiProvider,
            aiConsentedProvider = settingsStore.consentedAiProvider,
        ),
    )
    val uiState: StateFlow<MainUiState> = mutableUiState.asStateFlow()

    val modelState: StateFlow<ModelState> = mlKitTranslator.modelState

    private var aiNoticeDismissJob: Job? = null

    private val aiCoordinator = AiTranslationCoordinator(
        scope = viewModelScope,
        ioDispatcher = Dispatchers.IO,
        client = AiTranslationClient(HttpsUrlConnectionTransport()),
        cache = AiMemoryCache(maxEntries = 1_000),
        glossary = glossary,
        configProvider = {
            val provider = settingsStore.aiProvider
            AiTranslationCoordinator.Config(
                aiEnabled = settingsStore.aiEnabled,
                aiAutoTranslate = settingsStore.aiAutoTranslate,
                provider = provider,
                consentedProvider = settingsStore.consentedAiProvider,
                apiKey = secretStore.getApiKey(provider),
                customModel = settingsStore.getAiModel(provider),
                captureRunning = CaptureRepository.status.value.running,
            )
        },
        currentResultProvider = { mutableUiState.value.lastResult },
        onLoadingChanged = { loading ->
            mutableUiState.update { it.copy(aiLoading = loading) }
        },
        onResultApplied = { baseResult, updated ->
            var applied = false
            mutableUiState.update { current ->
                if (current.lastResult === baseResult && current.aiEnabled) {
                    applied = true
                    current.copy(
                        lastResult = updated,
                        aiApplied = true,
                        aiNoticeCategory = null,
                    )
                } else {
                    current
                }
            }
            applied
        },
        onError = { category ->
            showTransientAiError(category)
        },
        onLogged = { items, tookMs, status ->
            // 허용된 항목 수·소요 시간·상태 코드 외에 키·문구·오류 원문은 절대 남기지 않는다.
            Log.w(LOG_TAG, "ai items=$items tookMs=$tookMs status=$status")
        },
    )

    @Volatile
    private var displayIdReader: (suspend () -> Int?)? = null

    private var samplingJob: Job? = null

    init {
        // 엔진 생성 직후 모델 설치 상태를 갱신해 두어야 이미 받은 모델이 첫 번역에서 실패로 처리되지 않는다.
        viewModelScope.launch(Dispatchers.Default) {
            mlKitTranslator.refreshState()
        }

        viewModelScope.launch {
            singleFlight.busy.collect { isBusy ->
                mutableUiState.update { it.copy(busy = isBusy) }
            }
        }

        viewModelScope.launch {
            var wasRunning = CaptureRepository.status.value.running
            CaptureRepository.status
                .map { it.running }
                .distinctUntilChanged()
                .collect { running ->
                    if (!wasRunning && running) {
                        resetMonitor()
                    }
                    if (wasRunning && !running) {
                        // 캡처가 끝나면 진행 중인 AI 요청과 연결을 즉시 끊는다.
                        aiCoordinator.cancelInFlight()
                    }
                    wasRunning = running
                    mutableUiState.update { it.copy(captureRunning = running) }
                    syncSamplingLoop()
                }
        }

        viewModelScope.launch(Dispatchers.Default) {
            var prevModelState = mlKitTranslator.modelState.value
            mlKitTranslator.modelState.collect { nextState ->
                val becameReady = prevModelState !is ModelState.Ready && nextState is ModelState.Ready
                prevModelState = nextState
                if (becameReady && mutableUiState.value.lastResult?.translationFailed == true) {
                    allowReuseLastBitmap.set(true)
                    singleFlight.requestAuto()
                }
            }
        }

        syncSamplingLoop()
    }

    fun attachDisplayIdReader(reader: suspend () -> Int?) {
        displayIdReader = reader
    }

    fun detachDisplayIdReader() {
        displayIdReader = null
    }

    fun updateCurrentDisplayId(displayId: Int?) {
        if (displayId == null) return
        val onDefault = displayId == Display.DEFAULT_DISPLAY
        val wasOnDefault = mutableUiState.value.onDefaultDisplay
        if (wasOnDefault != onDefault) {
            if (wasOnDefault && !onDefault) {
                // 메인 화면에서 듀얼 스크린으로 옮긴 직후 현재 화면을 새로 감지할 수 있게 기준을 초기화한다.
                resetMonitor()
            }
            mutableUiState.update { it.copy(onDefaultDisplay = onDefault) }
        }
    }

    fun setAutoTranslate(enabled: Boolean) {
        if (settingsStore.autoTranslate == enabled && mutableUiState.value.autoTranslate == enabled) {
            return
        }
        settingsStore.autoTranslate = enabled
        if (enabled) {
            resetMonitor()
        }
        mutableUiState.update { it.copy(autoTranslate = enabled) }
        syncSamplingLoop()
    }

    fun toggleViewMode() {
        val nextListMode = !mutableUiState.value.listMode
        settingsStore.listMode = nextListMode
        mutableUiState.update { it.copy(listMode = nextListMode) }
    }

    fun setTextScale(scale: OverlayLayout.TextScale) {
        if (settingsStore.textScale == scale && mutableUiState.value.textScale == scale) {
            return
        }
        settingsStore.textScale = scale
        mutableUiState.update { it.copy(textScale = scale) }
    }

    internal fun updateUiStateForTest(transform: (MainUiState) -> MainUiState) {
        mutableUiState.update(transform)
    }

    fun updateCnyRate(newRate: Double) {
        settingsStore.cnyRate = newRate
        // OCR을 다시 돌리지 않고 환율 상태만 갱신해 오버레이·목록의 원화 배지만 즉시 다시 계산되게 한다.
        mutableUiState.update { it.copy(cnyRate = newRate) }
    }

    fun getFloatingButtonFraction(): FloatingButtonPosition.Fraction =
        settingsStore.floatingButtonFraction

    fun saveFloatingButtonFraction(fraction: FloatingButtonPosition.Fraction) {
        settingsStore.floatingButtonFraction = fraction
    }

    fun setAiEnabled(enabled: Boolean) {
        // 상태를 먼저 저장한 뒤 요청을 취소해 취소 직후 새 요청이 나가지 않게 한다.
        settingsStore.aiEnabled = enabled
        if (!enabled) {
            aiCoordinator.cancelInFlight()
            aiCoordinator.clearCache()
        } else {
            aiCoordinator.clearAutoBlock()
        }
        mutableUiState.update { it.copy(aiEnabled = enabled) }
    }

    fun confirmAiConsentAndEnable(provider: AiProvider) {
        val providerChanged = settingsStore.aiProvider != provider
        settingsStore.consentedAiProvider = provider
        settingsStore.aiProvider = provider
        settingsStore.aiEnabled = true
        if (providerChanged) {
            aiCoordinator.cancelInFlight()
            aiCoordinator.clearCache()
        }
        mutableUiState.update {
            it.copy(
                aiEnabled = true,
                aiProvider = provider,
                aiConsentedProvider = provider,
            )
        }
    }

    fun selectAiProviderWhileDisabled(provider: AiProvider) {
        val providerChanged = settingsStore.aiProvider != provider
        if (settingsStore.consentedAiProvider != provider) {
            settingsStore.consentedAiProvider = null
        }
        settingsStore.aiProvider = provider
        aiCoordinator.cancelInFlight()
        if (providerChanged) {
            aiCoordinator.clearCache()
        }
        mutableUiState.update {
            it.copy(
                aiProvider = provider,
                aiConsentedProvider = settingsStore.consentedAiProvider,
            )
        }
    }

    fun setAiAutoTranslate(enabled: Boolean) {
        settingsStore.aiAutoTranslate = enabled
        mutableUiState.update { it.copy(aiAutoTranslate = enabled) }
    }

    fun getAiModel(provider: AiProvider): String = settingsStore.getAiModel(provider)

    fun setAiModel(provider: AiProvider, model: String) {
        val previousEffective = settingsStore.getAiModel(provider)
        val effective = model.trim().ifEmpty { provider.defaultModel }
        settingsStore.setAiModel(provider, model)
        if (effective != previousEffective) {
            // 모델이 바뀌면 진행 중 요청을 취소하고 이전 모델의 캐시는 쓰지 않는다.
            aiCoordinator.cancelInFlight()
            aiCoordinator.clearCache()
            aiCoordinator.clearAutoBlock()
        }
    }

    fun hasAiApiKey(provider: AiProvider): Boolean = secretStore.hasApiKey(provider)

    fun saveAiApiKey(provider: AiProvider, rawKey: String): Boolean {
        val saved = secretStore.saveApiKey(provider, rawKey)
        if (saved) aiCoordinator.clearAutoBlock()
        return saved
    }

    fun deleteAiApiKey(provider: AiProvider) {
        secretStore.deleteApiKey(provider)
        aiCoordinator.cancelInFlight()
    }

    fun testAiConnection(
        provider: AiProvider,
        model: String,
        onResult: (AiErrorCategory?) -> Unit,
    ) {
        val key = secretStore.getApiKey(provider)
        if (key.isNullOrBlank()) {
            onResult(AiErrorCategory.AUTH_KEY_ERROR)
            return
        }
        viewModelScope.launch {
            val error = aiCoordinator.testConnection(provider, key, model)
            onResult(error)
        }
    }

    fun translateManual(): Boolean {
        if (!CaptureRepository.status.value.running) {
            return false
        }
        synchronized(manualTriggerLock) {
            if (singleFlight.busy.value) {
                return singleFlight.requestManual()
            }
            markBaselineAfterRun.set(true)
            val accepted = singleFlight.requestManual()
            if (!accepted) {
                markBaselineAfterRun.set(false)
            }
            return accepted
        }
    }

    fun requestModelDownload() {
        viewModelScope.launch(Dispatchers.Default) {
            mlKitTranslator.ensureModel()
        }
    }

    fun redownloadModel(onResult: (Boolean) -> Unit) {
        viewModelScope.launch(Dispatchers.Default) {
            val started = mlKitTranslator.redownload()
            withContext(Dispatchers.Main.immediate) {
                onResult(started)
            }
        }
    }

    override fun onCleared() {
        aiNoticeDismissJob?.cancel()
        aiCoordinator.cancelInFlight()
        samplingJob?.cancel()
        ocrEngine.close()
        mlKitTranslator.close()
        super.onCleared()
    }

    private fun showTransientAiError(category: AiErrorCategory) {
        aiNoticeDismissJob?.cancel()
        mutableUiState.update { it.copy(aiNoticeCategory = category) }
        aiNoticeDismissJob = viewModelScope.launch {
            delay(AI_ERROR_NOTICE_DURATION_MS)
            mutableUiState.update { current ->
                if (current.aiNoticeCategory == category) {
                    current.copy(aiNoticeCategory = null)
                } else {
                    current
                }
            }
        }
    }

    private fun resetMonitor() {
        synchronized(monitorLock) {
            frameDiffMonitor.reset()
        }
    }

    private fun syncSamplingLoop() {
        val shouldRun = mutableUiState.value.autoTranslate && CaptureRepository.status.value.running
        if (shouldRun) {
            if (samplingJob?.isActive == true) return
            samplingJob = viewModelScope.launch(Dispatchers.Default) {
                while (isActive) {
                    val reader = displayIdReader
                    val displayId = reader?.invoke()
                    updateCurrentDisplayId(displayId)

                    if (displayId != null && displayId != Display.DEFAULT_DISPLAY) {
                        val gray = CaptureRepository.sampleGray()
                        if (gray != null) {
                            val shouldTranslate = synchronized(monitorLock) {
                                frameDiffMonitor.onSample(gray, SystemClock.elapsedRealtime())
                            }
                            if (shouldTranslate) {
                                singleFlight.requestAuto()
                            }
                        }
                    }
                    delay(SAMPLE_INTERVAL_MS)
                }
            }
        } else {
            samplingJob?.cancel()
            samplingJob = null
        }
    }

    private suspend fun executeTranslation() {
        val isManual = markBaselineAfterRun.getAndSet(false)
        val canReuseBitmap = allowReuseLastBitmap.getAndSet(false)
        // 수동으로 새 번역이 시작되면 이전 AI 요청을 취소한다. 자동 번역은 진행 중인 AI 요청을 취소하지 않는다.
        if (isManual) {
            aiCoordinator.cancelInFlight()
        }

        try {
            if (mlKitTranslator.modelState.value is ModelState.Unknown) {
                mlKitTranslator.refreshState()
            }

            val gray = CaptureRepository.sampleGray()
            val freshBitmap = CaptureRepository.snapshot()
            val bitmap = freshBitmap ?: if (canReuseBitmap) mutableUiState.value.lastBitmap else null

            if (isManual && gray != null) {
                synchronized(monitorLock) {
                    frameDiffMonitor.markTranslated(gray)
                }
            }

            if (bitmap == null) {
                mutableUiState.update { it.copy(noticeType = ScreenNoticeType.NO_FRAME_YET) }
                return
            }

            if (freshBitmap != null && gray != null && GraySampler.isBlack(gray)) {
                aiCoordinator.cancelInFlight()
                mutableUiState.update {
                    it.copy(
                        lastBitmap = null,
                        lastResult = null,
                        aiApplied = false,
                        noticeType = ScreenNoticeType.PROTECTED_SCREEN,
                    )
                }
                return
            }

            val startedAt = SystemClock.elapsedRealtime()
            val result = pipeline.run(bitmap)
            // 실행 횟수와 시간만 남긴다. 화면 내용은 로그에 남기지 않는다.
            runCount++
            // LogGuard가 INFO 이하를 막으므로 WARN으로 남긴다.
            Log.w(
                LOG_TAG,
                "run=$runCount manual=$isManual items=${result.items.size} " +
                    "ocrMs=$lastOcrMs tookMs=${SystemClock.elapsedRealtime() - startedAt}",
            )
            val hasAnyHan = result.items.any { BlockFilter.hasHan(it.source) }
            val notice = when {
                !hasAnyHan -> ScreenNoticeType.NO_CHINESE_FOUND
                result.translationFailed -> ScreenNoticeType.TRANSLATION_FAILED
                else -> ScreenNoticeType.NONE
            }

            mutableUiState.update {
                it.copy(
                    lastBitmap = bitmap,
                    lastResult = result,
                    aiApplied = false,
                    noticeType = notice,
                )
            }

            if (hasAnyHan) {
                aiCoordinator.onOnDeviceTranslationReady(result, isManual = isManual)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // SingleFlight가 예외를 삼키므로 여기서 직접 화면 오류 상태로 알리고, 캡처 내용은 로그에 남기지 않는다.
            mutableUiState.update { it.copy(noticeType = ScreenNoticeType.OCR_FAILED) }
        }
    }

    @SuppressLint("InternalInsetResource", "DiscouragedApi")
    private fun readStatusBarHeight(application: Application): Int {
        // 캡처 대상은 다른 디스플레이라 WindowInsets로는 메인 화면의 상태바 높이를 알 수 없다.
        val id = application.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id != 0) application.resources.getDimensionPixelSize(id) else 0
    }

    private companion object {
        const val LOG_TAG = "DualTranslator"
        const val GLOSSARY_ASSET_NAME = "taobao_glossary.json"
        const val SAMPLE_INTERVAL_MS = 450L
        const val AI_ERROR_NOTICE_DURATION_MS = 3_000L
    }
}
