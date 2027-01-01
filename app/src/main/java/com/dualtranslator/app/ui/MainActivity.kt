package com.dualtranslator.app.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.util.TypedValue
import android.view.Display
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.dualtranslator.app.R
import com.dualtranslator.app.capture.CaptureRepository
import com.dualtranslator.app.capture.ScreenCaptureService
import com.dualtranslator.app.core.AiProvider
import com.dualtranslator.app.core.AiErrorCategory
import com.dualtranslator.app.core.FloatingButtonPosition
import com.dualtranslator.app.core.OverlayLayout
import com.dualtranslator.app.core.TranslatedItem
import com.dualtranslator.app.core.TranslationResult
import com.dualtranslator.app.databinding.ActivityMainBinding
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private lateinit var listAdapter: ResultListAdapter

    private var activeDialog: AlertDialog? = null
    private var waitingForMainDisplayConsent = false
    private var translateAfterCaptureStarts = false

    private var renderedBitmap: Bitmap? = null
    private var renderedResult: TranslationResult? = null
    private var renderedRate: Double = Double.NaN
    private var renderedTextScale: OverlayLayout.TextScale = OverlayLayout.TextScale.NORMAL

    private var floatingBtnTouching = false
    private var floatingDimScheduled = false
    private var isActivityStarted = false
    private var wasKeepingFloatingOpaque = true
    private var dimTrackedResult: TranslationResult? = null

    internal var onShortClickOverrideForTest: (() -> Unit)? = null

    private val dimFloatingBtnRunnable = Runnable {
        floatingDimScheduled = false
        if (canDimFloatingButton(viewModel.uiState.value)) {
            binding.floatingTranslateBtn.animate()
                .alpha(FLOATING_BTN_IDLE_ALPHA)
                .setDuration(FLOATING_BTN_FADE_DURATION_MS)
                .start()
        }
    }

    private var floatingFraction: FloatingButtonPosition.Fraction = FloatingButtonPosition.Fraction(
        FloatingButtonPosition.DEFAULT_X_FRACTION,
        FloatingButtonPosition.DEFAULT_Y_FRACTION,
    )
    private var floatingBtnPositioned = false

    private val aiSettingsActions = object : SettingsDialog.AiSettingsActions {
        override fun setAiEnabled(enabled: Boolean) {
            viewModel.setAiEnabled(enabled)
        }

        override fun confirmConsentAndEnable(provider: AiProvider) {
            viewModel.confirmAiConsentAndEnable(provider)
        }

        override fun selectProviderWhileDisabled(provider: AiProvider) {
            viewModel.selectAiProviderWhileDisabled(provider)
        }

        override fun setAiAutoTranslate(enabled: Boolean) {
            viewModel.setAiAutoTranslate(enabled)
        }

        override fun getAiModel(provider: AiProvider): String =
            viewModel.getAiModel(provider)

        override fun setAiModel(provider: AiProvider, model: String) {
            viewModel.setAiModel(provider, model)
        }

        override fun hasApiKey(provider: AiProvider): Boolean =
            viewModel.hasAiApiKey(provider)

        override fun saveApiKey(provider: AiProvider, rawKey: String): Boolean =
            viewModel.saveAiApiKey(provider, rawKey)

        override fun deleteApiKey(provider: AiProvider) {
            viewModel.deleteAiApiKey(provider)
        }

        override fun testConnection(
            provider: AiProvider,
            model: String,
            onResult: (AiErrorCategory?) -> Unit,
        ) {
            viewModel.testAiConnection(provider, model, onResult)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 오른쪽 메인 화면을 조작하는 동안에도 듀얼 스크린의 번역 화면이 꺼지지 않도록 유지한다.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 노치 영역까지 전체 1080x2340을 다 써야 캡처 이미지가 fitScale 1.0으로 원본과 같은 크기가 된다.
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        hideSystemBars()

        floatingFraction = viewModel.getFloatingButtonFraction()
        setupBannerInsets()
        setupFloatingButton()
        setupContentViews()

        // Activity.display는 API 30 전용이라 API 17부터 지원되는 View.display를 메인 스레드에서 읽는다.
        viewModel.attachDisplayIdReader {
            withContext(Dispatchers.Main.immediate) {
                binding.root.display?.displayId
            }
        }
        binding.root.post {
            viewModel.updateCurrentDisplayId(binding.root.display?.displayId)
            refreshFloatingButtonStatus()
        }

        // onPause·onStop에서도 캡처와 자동 번역 결과가 계속 반영되도록 onCreate~onDestroy 범위로 수집한다.
        lifecycleScope.launch {
            viewModel.uiState.collect { state ->
                if (state.captureRunning) {
                    waitingForMainDisplayConsent = false
                }
                renderUiState(state)
            }
        }

        lifecycleScope.launch {
            CaptureRepository.status
                .map { it.running to (it.lastFrameAtMs != null) }
                .distinctUntilChanged()
                .collect { (running, hasFrame) ->
                    refreshFloatingButtonStatus()
                    if (running && hasFrame && translateAfterCaptureStarts) {
                        translateAfterCaptureStarts = false
                        // 첫 프레임에는 닫히는 중인 동의창이 찍힐 수 있어 잠깐 기다렸다가 번역한다.
                        delay(CONSENT_CLOSE_DELAY_MS)
                        viewModel.translateManual()
                    }
                }
        }

        lifecycleScope.launch {
            CaptureConsentActivity.consentActive.collect { active ->
                if (!active && waitingForMainDisplayConsent) {
                    waitingForMainDisplayConsent = false
                    renderUiState(viewModel.uiState.value)
                }
                refreshFloatingButtonStatus()
            }
        }

        lifecycleScope.launch {
            while (isActive) {
                viewModel.updateCurrentDisplayId(binding.root.display?.displayId)
                refreshFloatingButtonStatus()
                delay(STATUS_POLL_INTERVAL_MS)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        isActivityStarted = true
        syncFloatingButtonAlpha(viewModel.uiState.value, resetIdleTimer = true)
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
    }

    override fun onStop() {
        isActivityStarted = false
        wasKeepingFloatingOpaque = true
        cancelFloatingButtonDim()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
        }
        viewModel.updateCurrentDisplayId(binding.root.display?.displayId)
    }

    override fun onDestroy() {
        isActivityStarted = false
        cancelFloatingButtonDim()
        dismissActiveDialog()
        viewModel.detachDisplayIdReader()
        super.onDestroy()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun setupBannerInsets() {
        val dm = resources.displayMetrics
        val padH = dpToPx(10f, dm)
        val padTop = dpToPx(10f, dm)
        val cutoutGap = dpToPx(6f, dm)
        ViewCompat.setOnApplyWindowInsetsListener(binding.bannerOverlayContainer) { view, insets ->
            val cutoutTop = insets.getInsets(WindowInsetsCompat.Type.displayCutout()).top
            view.setPadding(padH, max(padTop, cutoutTop + cutoutGap), padH, 0)
            insets
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingButton() {
        val marginPx = dpToPx(FLOATING_BTN_MARGIN_DP, resources.displayMetrics)
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()

        ViewCompat.replaceAccessibilityAction(
            binding.floatingTranslateBtn,
            AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
            getString(R.string.cd_action_open_settings),
            null,
        )

        binding.floatingTranslateBtn.setOnClickListener {
            handleFloatingShortClick()
            if (!floatingBtnTouching) {
                syncFloatingButtonAlpha(viewModel.uiState.value, resetIdleTimer = true)
            }
        }

        binding.floatingTranslateBtn.setOnLongClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            openSettingsDialog()
            true
        }

        binding.rootContainer.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            val containerW = r - l
            val containerH = b - t
            val oldW = oldR - oldL
            val oldH = oldB - oldT
            val btnW = binding.floatingTranslateBtn.width
            val btnH = binding.floatingTranslateBtn.height
            if (containerW > 0 && containerH > 0 && btnW > 0 && btnH > 0) {
                if (!floatingBtnPositioned || containerW != oldW || containerH != oldH) {
                    val pos = FloatingButtonPosition.fromFraction(
                        fractionX = floatingFraction.x,
                        fractionY = floatingFraction.y,
                        containerWidth = containerW,
                        containerHeight = containerH,
                        buttonWidth = btnW,
                        buttonHeight = btnH,
                        margin = marginPx,
                    )
                    binding.floatingTranslateBtn.x = pos.x
                    binding.floatingTranslateBtn.y = pos.y
                    floatingBtnPositioned = true
                }
            }
        }

        var downRawX = 0f
        var downRawY = 0f
        var startBtnX = 0f
        var startBtnY = 0f
        var isDragging = false
        var longPressTriggered = false

        val longPressRunnable = Runnable {
            if (!isDragging && binding.floatingTranslateBtn.isPressed) {
                longPressTriggered = true
                binding.floatingTranslateBtn.isPressed = false
                openSettingsDialogWithHaptic(binding.floatingTranslateBtn)
            }
        }

        binding.floatingTranslateBtn.setOnTouchListener { view, event ->
            val containerW = binding.rootContainer.width
            val containerH = binding.rootContainer.height
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startBtnX = view.x
                    startBtnY = view.y
                    isDragging = false
                    longPressTriggered = false
                    floatingBtnTouching = true
                    syncFloatingButtonAlpha(viewModel.uiState.value, resetIdleTimer = false)
                    view.isPressed = true
                    view.removeCallbacks(longPressRunnable)
                    view.postDelayed(longPressRunnable, longPressTimeoutMs)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && hypot(dx, dy) > touchSlop) {
                        // 끄는 동안에는 짧게·길게 누르기를 모두 취소한다.
                        isDragging = true
                        view.removeCallbacks(longPressRunnable)
                        view.isPressed = false
                    }
                    if (isDragging && containerW > 0 && containerH > 0) {
                        val clamped = FloatingButtonPosition.clamp(
                            x = startBtnX + dx,
                            y = startBtnY + dy,
                            containerWidth = containerW,
                            containerHeight = containerH,
                            buttonWidth = view.width,
                            buttonHeight = view.height,
                            margin = marginPx,
                        )
                        view.x = clamped.x
                        view.y = clamped.y
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    view.removeCallbacks(longPressRunnable)
                    view.isPressed = false
                    if (isDragging) {
                        persistFloatingPosition(view, containerW, containerH, marginPx)
                    } else if (!longPressTriggered) {
                        view.performClick()
                    }
                    isDragging = false
                    longPressTriggered = false
                    floatingBtnTouching = false
                    syncFloatingButtonAlpha(viewModel.uiState.value, resetIdleTimer = true)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    view.removeCallbacks(longPressRunnable)
                    view.isPressed = false
                    if (isDragging) {
                        persistFloatingPosition(view, containerW, containerH, marginPx)
                    }
                    isDragging = false
                    longPressTriggered = false
                    floatingBtnTouching = false
                    syncFloatingButtonAlpha(viewModel.uiState.value, resetIdleTimer = true)
                    true
                }
                else -> false
            }
        }

        binding.btnDownloadModelBanner.setOnClickListener {
            viewModel.requestModelDownload()
        }
    }

    private fun persistFloatingPosition(
        button: View,
        containerW: Int,
        containerH: Int,
        marginPx: Int,
    ) {
        if (containerW <= 0 || containerH <= 0) return
        val next = FloatingButtonPosition.toFraction(
            x = button.x,
            y = button.y,
            containerWidth = containerW,
            containerHeight = containerH,
            buttonWidth = button.width,
            buttonHeight = button.height,
            margin = marginPx,
        )
        floatingFraction = next
        viewModel.saveFloatingButtonFraction(next)
    }

    private fun handleFloatingShortClick() {
        onShortClickOverrideForTest?.let {
            it()
            return
        }
        if (!CaptureRepository.status.value.running) {
            translateAfterCaptureStarts = true
            requestCaptureStart()
        } else {
            viewModel.translateManual()
        }
    }

    private fun openSettingsDialogWithHaptic(target: View) {
        target.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        openSettingsDialog()
    }

    private fun openSettingsDialog() {
        dismissActiveDialog()
        var created: AlertDialog? = null
        val dialog = SettingsDialog.show(
            context = this,
            uiStateFlow = viewModel.uiState,
            modelStateFlow = viewModel.modelState,
            aiActions = aiSettingsActions,
            onToggleCapture = { toggleCaptureFromSettings() },
            onSetAutoTranslate = { enabled -> viewModel.setAutoTranslate(enabled) },
            onToggleViewMode = { viewModel.toggleViewMode() },
            onSetTextScale = { scale -> viewModel.setTextScale(scale) },
            onSaveRate = { newRate -> viewModel.updateCnyRate(newRate) },
            onRedownload = { callback -> viewModel.redownloadModel(callback) },
            onDismiss = { onTrackedDialogDismissed(created) },
        )
        created = dialog
        trackActiveDialog(dialog)
    }

    private fun toggleCaptureFromSettings() {
        if (CaptureRepository.status.value.running) {
            ScreenCaptureService.stop(this)
            refreshFloatingButtonStatus()
        } else {
            // 설정창이 "메인 화면에서 허용" 안내를 가리지 않게 닫는다.
            dismissActiveDialog()
            translateAfterCaptureStarts = false
            requestCaptureStart()
        }
    }

    private fun setupContentViews() {
        listAdapter = ResultListAdapter { item ->
            showCopyChoiceDialog(item)
        }
        binding.rvResults.layoutManager = LinearLayoutManager(this)
        binding.rvResults.adapter = listAdapter

        binding.overlayView.onItemClick = { item ->
            showItemDetailDialog(item)
        }
    }

    private fun showItemDetailDialog(item: TranslatedItem) {
        dismissActiveDialog()
        val dialog = ItemDetailDialog.show(
            context = this,
            item = item,
            rate = viewModel.uiState.value.cnyRate,
        )
        dialog.setOnDismissListener { onTrackedDialogDismissed(dialog) }
        trackActiveDialog(dialog)
    }

    private fun showCopyChoiceDialog(item: TranslatedItem) {
        dismissActiveDialog()
        val dialog = ItemDetailDialog.showCopyChoice(this, item)
        dialog.setOnDismissListener { onTrackedDialogDismissed(dialog) }
        trackActiveDialog(dialog)
    }

    private fun dismissActiveDialog() {
        val previous = activeDialog
        activeDialog = null
        previous?.dismiss()
    }

    private fun trackActiveDialog(dialog: AlertDialog) {
        activeDialog = dialog
        syncFloatingButtonAlpha(viewModel.uiState.value, resetIdleTimer = false)
    }

    private fun onTrackedDialogDismissed(dialog: AlertDialog?) {
        if (dialog == null || activeDialog === dialog) {
            activeDialog = null
        }
        if (!isDestroyed) {
            syncFloatingButtonAlpha(viewModel.uiState.value, resetIdleTimer = true)
            binding.root.post { hideSystemBars() }
        }
    }

    private fun requestCaptureStart() {
        val displayId = binding.root.display?.displayId
        if (displayId != null && displayId != Display.DEFAULT_DISPLAY) {
            waitingForMainDisplayConsent = true
            renderUiState(viewModel.uiState.value)
        }
        CaptureConsentActivity.launch(this)
    }

    private fun providerLabel(providerId: String?): String {
        val res = when (AiProvider.fromId(providerId)) {
            AiProvider.GEMINI -> R.string.ai_provider_gemini
            AiProvider.CLAUDE -> R.string.ai_provider_claude
            AiProvider.DEEPSEEK -> R.string.ai_provider_deepseek
            AiProvider.OPENAI -> R.string.ai_provider_openai
            AiProvider.OPENROUTER -> R.string.ai_provider_openrouter
            AiProvider.QWEN -> R.string.ai_provider_qwen
            AiProvider.MISTRAL -> R.string.ai_provider_mistral
            AiProvider.GROQ -> R.string.ai_provider_groq
        }
        return getString(res)
    }

    private fun renderUiState(state: MainUiState) {
        binding.layoutFloatingText.visibility = if (state.busy) View.INVISIBLE else View.VISIBLE
        binding.progressFloatingBusy.visibility = if (state.busy) View.VISIBLE else View.GONE

        binding.tvDefaultDisplayBanner.visibility =
            if (state.onDefaultDisplay) View.VISIBLE else View.GONE

        val showConsentPrompt = waitingForMainDisplayConsent && !state.captureRunning
        val noticeRes = if (showConsentPrompt) {
            R.string.notice_allow_on_main_display
        } else {
            state.noticeTextRes
        }
        if (noticeRes != null) {
            binding.layoutNoticeBanner.visibility = View.VISIBLE
            binding.tvNoticeMessage.setText(noticeRes)
            binding.btnDownloadModelBanner.visibility =
                if (!showConsentPrompt && state.showDownloadModelButton) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
        } else {
            binding.layoutNoticeBanner.visibility = View.GONE
            binding.btnDownloadModelBanner.visibility = View.GONE
        }

        val aiError = state.aiNoticeCategory
        if (aiError != null) {
            binding.tvAiTransientNotice.visibility = View.VISIBLE
            binding.tvAiTransientNotice.setText(aiError.toNoticeStringRes())
        } else {
            binding.tvAiTransientNotice.visibility = View.GONE
        }

        val bitmap = state.lastBitmap
        val result = state.lastResult
        val hasContent = bitmap != null && result != null

        val aiSourcedItem = result?.items?.firstOrNull { it.aiProviderId != null }
        binding.tvFloatingSource.visibility = if (hasContent) View.VISIBLE else View.GONE
        binding.tvFloatingSource.text = if (aiSourcedItem != null) {
            // 버튼이 작아 "Qwen (Alibaba, …)"처럼 괄호 설명이 붙은 이름은 앞부분만 쓴다.
            providerLabel(aiSourcedItem.aiProviderId).substringBefore(" (")
        } else {
            getString(R.string.floating_source_on_device)
        }
        // 버튼 설명에 번역 출처가 들어가므로 출처를 바꾼 뒤에 갱신한다.
        refreshFloatingButtonStatus()

        if (state.listMode) {
            binding.overlayView.visibility = View.GONE
            if (!hasContent) {
                binding.rvResults.visibility = View.GONE
                binding.tvListEmptyState.visibility = View.GONE
                binding.tvEmptyGuide.visibility = View.VISIBLE
            } else if (result != null && result.items.isEmpty()) {
                binding.rvResults.visibility = View.GONE
                binding.tvListEmptyState.visibility = View.VISIBLE
                binding.tvEmptyGuide.visibility = View.GONE
            } else {
                binding.rvResults.visibility = View.VISIBLE
                binding.tvListEmptyState.visibility = View.GONE
                binding.tvEmptyGuide.visibility = View.GONE
            }
        } else {
            binding.rvResults.visibility = View.GONE
            binding.tvListEmptyState.visibility = View.GONE
            binding.overlayView.visibility = if (hasContent) View.VISIBLE else View.GONE
            binding.tvEmptyGuide.visibility = if (hasContent) View.GONE else View.VISIBLE
        }

        if (bitmap != null && result != null) {
            if (
                bitmap !== renderedBitmap ||
                result !== renderedResult ||
                state.cnyRate != renderedRate ||
                state.textScale != renderedTextScale
            ) {
                renderedBitmap = bitmap
                renderedResult = result
                renderedRate = state.cnyRate
                renderedTextScale = state.textScale
                binding.overlayView.show(bitmap, result, state.cnyRate, state.textScale)
                listAdapter.submitItems(result.items, state.cnyRate, state.textScale)
            }
        } else if (renderedBitmap != null || renderedResult != null) {
            renderedBitmap = null
            renderedResult = null
            renderedRate = Double.NaN
            renderedTextScale = state.textScale
            binding.overlayView.clear()
            listAdapter.submitItems(emptyList(), state.cnyRate, state.textScale)
        }
        syncFloatingButtonAlpha(state, resetIdleTimer = false)
    }

    private fun canDimFloatingButton(state: MainUiState): Boolean {
        val result = state.lastResult
        val hasDisplayedTranslation =
            state.lastBitmap != null && result != null && result.items.isNotEmpty()
        return shouldAllowFloatingButtonDim(
            isActivityStarted = isActivityStarted,
            isDialogOpen = activeDialog?.isShowing == true,
            isButtonTouching = floatingBtnTouching,
            isBusy = state.busy,
            isAiLoading = state.aiLoading,
            hasDisplayedTranslation = hasDisplayedTranslation,
        )
    }

    private fun cancelFloatingButtonDim() {
        floatingDimScheduled = false
        if (::binding.isInitialized) {
            binding.floatingTranslateBtn.removeCallbacks(dimFloatingBtnRunnable)
            binding.floatingTranslateBtn.animate().cancel()
            binding.floatingTranslateBtn.alpha = FLOATING_BTN_ACTIVE_ALPHA
        }
    }

    private fun syncFloatingButtonAlpha(state: MainUiState, resetIdleTimer: Boolean) {
        if (!canDimFloatingButton(state)) {
            val result = state.lastResult
            if (state.lastBitmap == null || result == null || result.items.isEmpty()) {
                dimTrackedResult = null
            }
            wasKeepingFloatingOpaque = true
            cancelFloatingButtonDim()
            return
        }

        val becameIdleFromOpaque = wasKeepingFloatingOpaque
        wasKeepingFloatingOpaque = false
        val isNewResult = state.lastResult !== dimTrackedResult
        dimTrackedResult = state.lastResult
        if (resetIdleTimer || isNewResult || becameIdleFromOpaque) {
            binding.floatingTranslateBtn.removeCallbacks(dimFloatingBtnRunnable)
            binding.floatingTranslateBtn.animate().cancel()
            binding.floatingTranslateBtn.alpha = FLOATING_BTN_ACTIVE_ALPHA
            floatingDimScheduled = true
            binding.floatingTranslateBtn.postDelayed(
                dimFloatingBtnRunnable,
                FLOATING_BTN_IDLE_DELAY_MS,
            )
        }
    }

    internal fun updateUiStateForTest(transform: (MainUiState) -> MainUiState) {
        viewModel.updateUiStateForTest(transform)
    }

    internal fun isFloatingDimScheduledForTest(): Boolean = floatingDimScheduled

    internal fun openSettingsDialogForTest() {
        openSettingsDialog()
    }

    internal fun openItemDetailDialogForTest(item: TranslatedItem) {
        showItemDetailDialog(item)
    }

    internal fun dismissActiveDialogForTest() {
        dismissActiveDialog()
    }

    private fun refreshFloatingButtonStatus() {
        val status = CaptureRepository.status.value
        val ui = viewModel.uiState.value
        val activeFrame = status.running && status.lastFrameAtMs != null
        val borderRes = when {
            ui.aiLoading -> R.drawable.bg_floating_btn_ai_loading
            activeFrame -> R.drawable.bg_floating_btn_active
            else -> R.drawable.bg_floating_btn_waiting
        }
        binding.floatingTranslateBtn.setBackgroundResource(borderRes)

        val actionLabel = getString(
            when {
                ui.busy -> R.string.cd_floating_action_busy
                ui.aiLoading -> R.string.cd_floating_action_ai_loading
                else -> R.string.cd_floating_action_ready
            },
        )
        val captureStateLabel = getString(
            when {
                activeFrame -> R.string.cd_capture_state_active
                status.running -> R.string.cd_capture_state_waiting
                else -> R.string.cd_capture_state_off
            },
        )
        binding.floatingTranslateBtn.contentDescription = getString(
            R.string.cd_floating_btn_format,
            actionLabel,
            captureStateLabel,
        ) + if (binding.tvFloatingSource.visibility == View.VISIBLE) {
            ", " + getString(R.string.detail_translation_source, binding.tvFloatingSource.text)
        } else {
            ""
        }
    }

    private fun dpToPx(dp: Float, dm: android.util.DisplayMetrics): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, dm).roundToInt()

    companion object {
        private const val FLOATING_BTN_MARGIN_DP = 16f
        private const val FLOATING_BTN_ACTIVE_ALPHA = 1.0f
        private const val FLOATING_BTN_IDLE_ALPHA = 0.45f
        private const val FLOATING_BTN_IDLE_DELAY_MS = 3_000L
        private const val FLOATING_BTN_FADE_DURATION_MS = 250L
        private const val CONSENT_CLOSE_DELAY_MS = 700L
        private const val STATUS_POLL_INTERVAL_MS = 1000L

        internal fun shouldAllowFloatingButtonDim(
            isActivityStarted: Boolean,
            isDialogOpen: Boolean,
            isButtonTouching: Boolean,
            isBusy: Boolean,
            isAiLoading: Boolean,
            hasDisplayedTranslation: Boolean,
        ): Boolean =
            isActivityStarted &&
                !isDialogOpen &&
                !isButtonTouching &&
                !isBusy &&
                !isAiLoading &&
                hasDisplayedTranslation
    }
}
