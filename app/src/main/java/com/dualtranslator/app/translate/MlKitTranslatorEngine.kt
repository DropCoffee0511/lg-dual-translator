package com.dualtranslator.app.translate

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

sealed interface ModelState {
    object Unknown : ModelState
    object Missing : ModelState
    data class Downloading(val startedAtMs: Long) : ModelState
    object Ready : ModelState
    data class Failed(val message: String) : ModelState
}

class ModelNotReadyException(message: String) : Exception(message)

class MlKitTranslatorEngine(context: Context) : TranslatorEngine, Closeable {
    private val appContext: Context = context.applicationContext
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 번역·다운로드·삭제를 하나의 Mutex로 직렬화한다. Mutex는 재진입이 안 되므로
    // 락을 쥔 채 공개 함수를 서로 부르지 않고 내부 함수로 나눈다.
    private val mutex = Mutex()

    private val mutableModelState = MutableStateFlow<ModelState>(ModelState.Unknown)
    val modelState: StateFlow<ModelState> = mutableModelState.asStateFlow()

    private var translatorClient: Translator? = null

    init {
        LogGuard.enable()
    }

    private val downloadJobLock = Any()
    private var downloadJob: Job? = null

    private val translationCache = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_CACHE_SIZE
    }

    override suspend fun translateBatch(texts: List<String>): List<String> {
        if (texts.isEmpty()) return emptyList()
        if (mutableModelState.value !is ModelState.Ready) {
            startDownloadInBackground()
            throw ModelNotReadyException("번역 모델이 아직 준비되지 않았습니다")
        }
        return mutex.withLock {
            // 락을 얻는 동안 재다운로드가 시작됐을 수 있어 Ready를 다시 확인한다.
            if (mutableModelState.value !is ModelState.Ready) {
                throw ModelNotReadyException("번역 모델이 아직 준비되지 않았습니다")
            }
            val client = translatorClient ?: createClient().also { translatorClient = it }
            texts.map { text ->
                translationCache[text] ?: run {
                    val translated: String = client.translate(text).await()
                    translationCache[text] = translated
                    translated
                }
            }
        }
    }

    suspend fun refreshState() {
        mutex.withLock { refreshStateLocked() }
    }

    suspend fun ensureModel() {
        mutex.withLock {
            if (mutableModelState.value is ModelState.Ready) return@withLock
            refreshStateLocked()
            if (mutableModelState.value is ModelState.Ready) return@withLock
            if (!hasActiveNetwork()) {
                mutableModelState.value = ModelState.Failed("네트워크 연결이 없습니다")
                return@withLock
            }
            downloadLocked()
        }
    }

    suspend fun redownload(): Boolean {
        return mutex.withLock {
            // 오프라인이면 기존 모델·클라이언트·캐시·상태를 그대로 두고 시작하지 않는다.
            if (!hasActiveNetwork()) return@withLock false

            // 삭제 전에 Downloading으로 바꿔 두어야 그 사이 들어온 번역이 Ready로 오해하지 않는다.
            mutableModelState.value = ModelState.Downloading(SystemClock.elapsedRealtime())
            try {
                translatorClient?.close()
                translatorClient = null
                translationCache.clear()

                val manager = RemoteModelManager.getInstance()
                manager.deleteDownloadedModel(remoteModel(TranslateLanguage.CHINESE)).await()
                manager.deleteDownloadedModel(remoteModel(TranslateLanguage.KOREAN)).await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableModelState.value = ModelState.Failed("모델 삭제에 실패했습니다")
                return@withLock false
            }

            downloadLocked()
            true
        }
    }

    override fun close() {
        synchronized(downloadJobLock) {
            downloadJob?.cancel()
            downloadJob = null
        }
        engineScope.cancel()
        translatorClient?.close()
        translatorClient = null
    }

    private fun startDownloadInBackground() {
        synchronized(downloadJobLock) {
            if (downloadJob?.isActive == true) return
            downloadJob = engineScope.launch { ensureModel() }
        }
    }

    private suspend fun refreshStateLocked() {
        val manager = RemoteModelManager.getInstance()
        val downloaded = try {
            val chinese: Boolean = manager.isModelDownloaded(
                remoteModel(TranslateLanguage.CHINESE)
            ).await()
            val korean: Boolean = manager.isModelDownloaded(
                remoteModel(TranslateLanguage.KOREAN)
            ).await()
            chinese && korean
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mutableModelState.value = ModelState.Failed("모델 상태를 확인하지 못했습니다")
            return
        }
        mutableModelState.value = if (downloaded) ModelState.Ready else ModelState.Missing
    }

    private suspend fun downloadLocked() {
        mutableModelState.value = ModelState.Downloading(SystemClock.elapsedRealtime())
        try {
            val client = translatorClient ?: createClient().also { translatorClient = it }
            val completed = withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) {
                val task: Task<Void> = client.downloadModelIfNeeded()
                task.await()
                true
            }
            mutableModelState.value = if (completed == true) {
                ModelState.Ready
            } else {
                ModelState.Failed("모델 다운로드 시간이 초과했습니다")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mutableModelState.value = ModelState.Failed("모델 다운로드에 실패했습니다")
        }
    }

    private fun remoteModel(language: String): TranslateRemoteModel =
        TranslateRemoteModel.Builder(language).build()

    private fun createClient(): Translator =
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.CHINESE)
                .setTargetLanguage(TranslateLanguage.KOREAN)
                .build()
        )

    private fun hasActiveNetwork(): Boolean {
        val connectivityManager =
            appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
        val network = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private companion object {
        const val MAX_CACHE_SIZE = 500
        const val DOWNLOAD_TIMEOUT_MS = 5 * 60 * 1000L
    }
}
