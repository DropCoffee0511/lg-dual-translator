package com.dualtranslator.app.ui

import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.dualtranslator.app.R
import com.dualtranslator.app.capture.CaptureRepository
import com.dualtranslator.app.core.AiConsentNoticeKind
import com.dualtranslator.app.core.AiErrorCategory
import com.dualtranslator.app.core.AiModelDescriptionKind
import com.dualtranslator.app.core.AiModelOption
import com.dualtranslator.app.core.AiModelSelection
import com.dualtranslator.app.core.AiProtocol
import com.dualtranslator.app.core.AiProvider
import com.dualtranslator.app.core.AiTranslationStatus
import com.dualtranslator.app.core.OverlayLayout
import com.dualtranslator.app.databinding.DialogSettingsBinding
import com.dualtranslator.app.settings.SettingsStore
import com.dualtranslator.app.translate.ModelState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.math.BigDecimal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

object SettingsDialog {

    interface AiSettingsActions {
        fun setAiEnabled(enabled: Boolean)
        fun confirmConsentAndEnable(provider: AiProvider)
        fun selectProviderWhileDisabled(provider: AiProvider)
        fun setAiAutoTranslate(enabled: Boolean)
        fun getAiModel(provider: AiProvider): String
        fun setAiModel(provider: AiProvider, model: String)
        fun hasApiKey(provider: AiProvider): Boolean
        fun saveApiKey(provider: AiProvider, rawKey: String): Boolean
        fun deleteApiKey(provider: AiProvider)
        fun testConnection(
            provider: AiProvider,
            model: String,
            onResult: (AiErrorCategory?) -> Unit,
        )
    }

    private data class ProviderUiMeta(
        @StringRes val labelRes: Int,
        @StringRes val companyRes: Int,
        @StringRes val keyGuideFormatRes: Int = R.string.settings_ai_key_guide_format,
    )

    private val PROVIDER_UI_META: Map<AiProvider, ProviderUiMeta> = mapOf(
        AiProvider.GEMINI to ProviderUiMeta(R.string.ai_provider_gemini, R.string.ai_company_gemini),
        AiProvider.CLAUDE to ProviderUiMeta(R.string.ai_provider_claude, R.string.ai_company_claude),
        AiProvider.DEEPSEEK to ProviderUiMeta(R.string.ai_provider_deepseek, R.string.ai_company_deepseek),
        AiProvider.OPENAI to ProviderUiMeta(R.string.ai_provider_openai, R.string.ai_company_openai),
        AiProvider.OPENROUTER to ProviderUiMeta(R.string.ai_provider_openrouter, R.string.ai_company_openrouter),
        AiProvider.QWEN to ProviderUiMeta(
            R.string.ai_provider_qwen,
            R.string.ai_company_qwen,
            R.string.settings_ai_key_guide_qwen,
        ),
        AiProvider.MISTRAL to ProviderUiMeta(R.string.ai_provider_mistral, R.string.ai_company_mistral),
        AiProvider.GROQ to ProviderUiMeta(R.string.ai_provider_groq, R.string.ai_company_groq),
    )

    fun show(
        context: Context,
        uiStateFlow: StateFlow<MainUiState>,
        modelStateFlow: StateFlow<ModelState>,
        aiActions: AiSettingsActions,
        onToggleCapture: () -> Unit,
        onSetAutoTranslate: (Boolean) -> Unit,
        onToggleViewMode: () -> Unit,
        onSetTextScale: (OverlayLayout.TextScale) -> Unit = {},
        onSaveRate: (Double) -> Unit,
        onRedownload: (onResult: (Boolean) -> Unit) -> Unit,
        onDismiss: (() -> Unit)? = null,
    ): AlertDialog {
        val binding = DialogSettingsBinding.inflate(LayoutInflater.from(context))
        val initialRate = uiStateFlow.value.cnyRate
        val formattedRate = BigDecimal.valueOf(initialRate).stripTrailingZeros().toPlainString()
        binding.etCnyRate.setText(formattedRate)
        binding.etCnyRate.setSelection(binding.etCnyRate.text?.length ?: 0)
        binding.etCnyRate.doAfterTextChanged {
            binding.tilCnyRate.error = null
        }

        val providers = AiProvider.entries
        val providerLabels = providers.map { provider ->
            context.getString(PROVIDER_UI_META.getValue(provider).labelRes)
        }
        val dropdownAdapter = ArrayAdapter(
            context,
            android.R.layout.simple_list_item_1,
            providerLabels,
        )
        binding.actvAiProvider.setAdapter(dropdownAdapter)

        fun descriptionText(kind: AiModelDescriptionKind): String = context.getString(
            when (kind) {
                AiModelDescriptionKind.DEFAULT -> R.string.ai_model_desc_default
                AiModelDescriptionKind.CHEAPEST -> R.string.ai_model_desc_cheapest
                AiModelDescriptionKind.FAST -> R.string.ai_model_desc_fast
                AiModelDescriptionKind.QUALITY_HIGH_COST -> R.string.ai_model_desc_quality_high_cost
            }
        )

        val customModelOption = AiModelOption("", AiModelDescriptionKind.DEFAULT)
        val modelAdapter = object : ArrayAdapter<AiModelOption>(
            context,
            android.R.layout.simple_list_item_2,
            // 두 줄 레이아웃은 글자 칸을 지정하지 않으면 ArrayAdapter가 예외를 던진다.
            android.R.id.text1,
            mutableListOf(),
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                val option = getItem(position)!!
                view.findViewById<TextView>(android.R.id.text1).text =
                    if (option.id.isEmpty()) context.getString(R.string.ai_model_custom) else option.id
                view.findViewById<TextView>(android.R.id.text2).apply {
                    text = descriptionText(option.descriptionKind)
                    visibility = if (option.id.isEmpty()) View.GONE else View.VISIBLE
                }
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                getView(position, convertView, parent)

        }
        binding.actvAiModel.setAdapter(modelAdapter)

        fun syncModelPickerFor(provider: AiProvider, savedName: String) {
            modelAdapter.clear()
            modelAdapter.addAll(provider.modelOptions + customModelOption)
            modelAdapter.notifyDataSetChanged()
            when (val selection = provider.selectionFor(savedName)) {
                is AiModelSelection.Listed -> {
                    binding.tilAiModel.visibility = View.GONE
                    binding.etAiModel.setText(selection.option.id)
                    binding.actvAiModel.setText(selection.option.id, false)
                }
                is AiModelSelection.Custom -> {
                    binding.tilAiModel.visibility = View.VISIBLE
                    binding.etAiModel.setText(selection.name)
                    binding.etAiModel.setSelection(binding.etAiModel.text?.length ?: 0)
                    binding.actvAiModel.setText(context.getString(R.string.ai_model_custom), false)
                }
            }
        }

        val dialogScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var suppressAiWidgetCallbacks = false
        var suppressTextSizeCallback = false
        var activeConsentDialog: AlertDialog? = null
        var loadedModelProvider: AiProvider? = null

        fun displayLabelFor(provider: AiProvider): String =
            context.getString(PROVIDER_UI_META.getValue(provider).labelRes)

        fun companyLabelFor(provider: AiProvider): String =
            context.getString(PROVIDER_UI_META.getValue(provider).companyRes)

        fun keyGuideTextFor(provider: AiProvider): String {
            val meta = PROVIDER_UI_META.getValue(provider)
            return context.getString(meta.keyGuideFormatRes, provider.keyGuideUrl)
        }

        fun consentExtraLineFor(provider: AiProvider): String = context.getString(
            when (provider.consentNoticeKind) {
                AiConsentNoticeKind.GEMINI_FREE_TIER -> R.string.ai_consent_extra_gemini
                AiConsentNoticeKind.OPENROUTER_RELAY -> R.string.ai_consent_extra_openrouter
                AiConsentNoticeKind.CHECK_PROVIDER_TERMS -> R.string.ai_consent_extra_terms
            },
        )

        fun renderKeyAndModelFor(provider: AiProvider, forceReloadModel: Boolean) {
            binding.tvAiKeyGuide.text = keyGuideTextFor(provider)
            val keySaved = aiActions.hasApiKey(provider)
            // 저장된 키는 어떤 경우에도 입력창에 다시 넣거나 표시하지 않는다.
            if (keySaved) {
                binding.etAiApiKey.setText("")
                binding.layoutAiKeySaved.visibility = View.VISIBLE
                binding.layoutAiKeyInput.visibility = View.GONE
            } else {
                binding.layoutAiKeySaved.visibility = View.GONE
                binding.layoutAiKeyInput.visibility = View.VISIBLE
            }

            if (forceReloadModel || loadedModelProvider != provider) {
                loadedModelProvider = provider
                syncModelPickerFor(provider, aiActions.getAiModel(provider))
            }
        }

        fun renderCaptureStatus() {
            val status = CaptureRepository.status.value
            binding.btnDialogCaptureToggle.setText(
                if (status.running) R.string.btn_capture_stop else R.string.btn_capture_start,
            )
            val text = when {
                status.running && status.lastFrameAtMs != null -> {
                    val elapsedSec = ((SystemClock.elapsedRealtime() - status.lastFrameAtMs) / 1000L)
                        .coerceAtLeast(0L)
                    context.getString(
                        R.string.status_active,
                        status.width,
                        status.height,
                        status.densityDpi,
                        elapsedSec,
                    )
                }
                status.running && status.width > 0 && status.height > 0 -> {
                    context.getString(
                        R.string.status_waiting_with_size,
                        status.width,
                        status.height,
                        status.densityDpi,
                    )
                }
                !status.running && !status.error.isNullOrBlank() -> {
                    context.getString(R.string.status_error, status.error)
                }
                else -> context.getString(R.string.status_waiting)
            }
            if (binding.tvDialogCaptureStatus.text.toString() != text) {
                binding.tvDialogCaptureStatus.text = text
            }
        }

        fun renderTranslationStatus(state: MainUiState) {
            val status = AiProtocol.translationStatus(
                aiEnabled = state.aiEnabled,
                consented = state.aiConsentedProvider == state.aiProvider,
                hasKey = aiActions.hasApiKey(state.aiProvider),
                aiAuto = state.aiAutoTranslate,
            )
            when (status) {
                AiTranslationStatus.ON_DEVICE_ONLY -> {
                    binding.tvTranslationStatusLine1.setText(R.string.settings_translation_status_on_device)
                    binding.tvTranslationStatusLine2.visibility = View.GONE
                }
                AiTranslationStatus.AI_READY_MANUAL,
                AiTranslationStatus.AI_READY_AUTO -> {
                    binding.tvTranslationStatusLine1.text = context.getString(
                        R.string.settings_translation_status_ai_ready,
                        displayLabelFor(state.aiProvider),
                    )
                    binding.tvTranslationStatusLine2.visibility = View.VISIBLE
                    binding.tvTranslationStatusLine2.text = context.getString(
                        if (status == AiTranslationStatus.AI_READY_AUTO) {
                            R.string.settings_translation_status_model_auto
                        } else {
                            R.string.settings_translation_status_model_manual
                        },
                        aiActions.getAiModel(state.aiProvider),
                    )
                }
                AiTranslationStatus.AI_NEEDS_KEY_OR_CONSENT -> {
                    binding.tvTranslationStatusLine1.setText(R.string.settings_translation_status_on_device)
                    binding.tvTranslationStatusLine2.visibility = View.VISIBLE
                    binding.tvTranslationStatusLine2.setText(R.string.settings_translation_status_needs_key)
                }
            }
        }

        fun renderUiControls(state: MainUiState) {
            binding.btnDialogModeToggle.setText(
                if (state.listMode) R.string.btn_mode_list else R.string.btn_mode_overlay,
            )
            if (binding.switchDialogAutoTranslate.isChecked != state.autoTranslate) {
                binding.switchDialogAutoTranslate.isChecked = state.autoTranslate
            }
            val expectedTextSizeBtnId = when (state.textScale) {
                OverlayLayout.TextScale.SMALL -> R.id.btnTextSizeSmall
                OverlayLayout.TextScale.NORMAL -> R.id.btnTextSizeNormal
                OverlayLayout.TextScale.LARGE -> R.id.btnTextSizeLarge
            }
            if (binding.toggleTextSize.checkedButtonId != expectedTextSizeBtnId) {
                suppressTextSizeCallback = true
                binding.toggleTextSize.check(expectedTextSizeBtnId)
                suppressTextSizeCallback = false
            }

            suppressAiWidgetCallbacks = true
            if (binding.switchAiEnabled.isChecked != state.aiEnabled) {
                binding.switchAiEnabled.isChecked = state.aiEnabled
            }
            if (binding.switchAiAutoTranslate.isChecked != state.aiAutoTranslate) {
                binding.switchAiAutoTranslate.isChecked = state.aiAutoTranslate
            }
            val expectedLabel = displayLabelFor(state.aiProvider)
            if (binding.actvAiProvider.text?.toString() != expectedLabel) {
                binding.actvAiProvider.setText(expectedLabel, false)
            }
            suppressAiWidgetCallbacks = false

            renderKeyAndModelFor(state.aiProvider, forceReloadModel = false)
            renderTranslationStatus(state)
        }

        fun showConsentConfirmation(targetProvider: AiProvider) {
            activeConsentDialog?.dismiss()
            val message = context.getString(
                R.string.ai_consent_message,
                companyLabelFor(targetProvider),
                consentExtraLineFor(targetProvider),
            )
            activeConsentDialog = MaterialAlertDialogBuilder(context)
                .setTitle(R.string.ai_consent_title)
                .setMessage(message)
                .setNegativeButton(R.string.btn_cancel) { _, _ ->
                    renderUiControls(uiStateFlow.value)
                }
                .setPositiveButton(R.string.ai_consent_agree_enable) { _, _ ->
                    aiActions.confirmConsentAndEnable(targetProvider)
                    binding.tvAiTestStatus.visibility = View.GONE
                    renderKeyAndModelFor(targetProvider, forceReloadModel = true)
                    renderUiControls(uiStateFlow.value)
                }
                .setOnCancelListener {
                    renderUiControls(uiStateFlow.value)
                }
                .show()
        }

        fun renderModelState(state: ModelState) {
            when (state) {
                is ModelState.Unknown -> {
                    binding.tvModelState.text = context.getString(R.string.settings_model_unknown)
                    binding.progressModelDownload.visibility = View.VISIBLE
                    binding.tvModelElapsed.visibility = View.GONE
                    binding.btnRedownloadModel.setText(R.string.settings_btn_redownload)
                    binding.btnRedownloadModel.isEnabled = false
                }
                is ModelState.Missing -> {
                    binding.tvModelState.text = context.getString(R.string.settings_model_missing)
                    binding.progressModelDownload.visibility = View.GONE
                    binding.tvModelElapsed.visibility = View.GONE
                    binding.btnRedownloadModel.setText(R.string.btn_download_model)
                    binding.btnRedownloadModel.isEnabled = true
                }
                is ModelState.Downloading -> {
                    val elapsedSec = ((SystemClock.elapsedRealtime() - state.startedAtMs) / 1000L)
                        .coerceAtLeast(0L)
                    binding.tvModelState.text =
                        context.getString(R.string.settings_model_downloading)
                    binding.progressModelDownload.visibility = View.VISIBLE
                    binding.tvModelElapsed.visibility = View.VISIBLE
                    binding.tvModelElapsed.text =
                        context.getString(R.string.settings_model_elapsed, elapsedSec)
                    binding.btnRedownloadModel.isEnabled = false
                }
                is ModelState.Ready -> {
                    binding.tvModelState.text = context.getString(R.string.settings_model_ready)
                    binding.progressModelDownload.visibility = View.GONE
                    binding.tvModelElapsed.visibility = View.GONE
                    binding.btnRedownloadModel.setText(R.string.settings_btn_redownload)
                    binding.btnRedownloadModel.isEnabled = true
                }
                is ModelState.Failed -> {
                    binding.tvModelState.text =
                        context.getString(R.string.settings_model_failed, state.message)
                    binding.progressModelDownload.visibility = View.GONE
                    binding.tvModelElapsed.visibility = View.GONE
                    binding.btnRedownloadModel.setText(R.string.settings_btn_redownload)
                    binding.btnRedownloadModel.isEnabled = true
                }
            }
        }

        renderCaptureStatus()
        renderKeyAndModelFor(uiStateFlow.value.aiProvider, forceReloadModel = true)
        renderUiControls(uiStateFlow.value)

        fun saveModelName() {
            if (suppressAiWidgetCallbacks) return
            val provider = uiStateFlow.value.aiProvider
            aiActions.setAiModel(provider, binding.etAiModel.text?.toString().orEmpty())
            renderTranslationStatus(uiStateFlow.value)
        }

        binding.btnDialogCaptureToggle.setOnClickListener {
            onToggleCapture()
            renderCaptureStatus()
        }

        binding.btnDialogModeToggle.setOnClickListener {
            onToggleViewMode()
        }

        binding.switchDialogAutoTranslate.setOnCheckedChangeListener { _, isChecked ->
            if (uiStateFlow.value.autoTranslate != isChecked) {
                onSetAutoTranslate(isChecked)
            }
        }

        binding.toggleTextSize.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (suppressTextSizeCallback || !isChecked) return@addOnButtonCheckedListener
            val chosen = when (checkedId) {
                R.id.btnTextSizeSmall -> OverlayLayout.TextScale.SMALL
                R.id.btnTextSizeLarge -> OverlayLayout.TextScale.LARGE
                else -> OverlayLayout.TextScale.NORMAL
            }
            onSetTextScale(chosen)
        }

        binding.switchAiEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (suppressAiWidgetCallbacks) return@setOnCheckedChangeListener
            val current = uiStateFlow.value
            if (isChecked) {
                if (current.aiConsentedProvider == current.aiProvider) {
                    aiActions.setAiEnabled(true)
                } else {
                    // [동의하고 켜기]를 누르기 전까지는 켜지지 않도록 스위치를 되돌리고 확인 창을 띄운다.
                    suppressAiWidgetCallbacks = true
                    binding.switchAiEnabled.isChecked = false
                    suppressAiWidgetCallbacks = false
                    showConsentConfirmation(current.aiProvider)
                }
            } else {
                aiActions.setAiEnabled(false)
            }
        }

        binding.actvAiProvider.setOnItemClickListener { _, _, position, _ ->
            if (suppressAiWidgetCallbacks || position !in providers.indices) {
                return@setOnItemClickListener
            }
            val targetProvider = providers[position]
            val current = uiStateFlow.value
            if (targetProvider == current.aiProvider) return@setOnItemClickListener
            binding.etAiApiKey.setText("")
            binding.tvAiTestStatus.visibility = View.GONE
            if (current.aiEnabled) {
                suppressAiWidgetCallbacks = true
                binding.actvAiProvider.setText(displayLabelFor(current.aiProvider), false)
                suppressAiWidgetCallbacks = false
                showConsentConfirmation(targetProvider)
            } else {
                aiActions.selectProviderWhileDisabled(targetProvider)
                renderKeyAndModelFor(targetProvider, forceReloadModel = true)
            }
        }

        binding.actvAiModel.setOnItemClickListener { _, _, position, _ ->
            if (suppressAiWidgetCallbacks) return@setOnItemClickListener
            val provider = uiStateFlow.value.aiProvider
            val options = provider.modelOptions
            if (position in options.indices) {
                val modelId = options[position].id
                binding.tilAiModel.visibility = View.GONE
                binding.etAiModel.setText(modelId)
                binding.actvAiModel.setText(modelId, false)
                // 목록에서 고르면 바로 저장한다.
                aiActions.setAiModel(provider, modelId)
                renderTranslationStatus(uiStateFlow.value)
            } else {
                binding.actvAiModel.setText(context.getString(R.string.ai_model_custom), false)
                binding.tilAiModel.visibility = View.VISIBLE
                val saved = aiActions.getAiModel(provider)
                if (provider.selectionFor(saved) is AiModelSelection.Custom) {
                    binding.etAiModel.setText(saved)
                    binding.etAiModel.setSelection(binding.etAiModel.text?.length ?: 0)
                }
                binding.etAiModel.requestFocus()
            }
        }

        // 모델 이름은 입력할 때마다가 아니라 입력을 마칠 때 저장한다.
        binding.etAiModel.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveModelName()
        }

        binding.switchAiAutoTranslate.setOnCheckedChangeListener { _, isChecked ->
            if (suppressAiWidgetCallbacks) return@setOnCheckedChangeListener
            aiActions.setAiAutoTranslate(isChecked)
        }

        binding.btnSaveAiKey.setOnClickListener {
            val provider = uiStateFlow.value.aiProvider
            val typed = binding.etAiApiKey.text?.toString()?.trim().orEmpty()
            if (typed.isEmpty()) {
                binding.tvAiTestStatus.visibility = View.VISIBLE
                binding.tvAiTestStatus.setTextColor(COLOR_WARNING)
                binding.tvAiTestStatus.setText(R.string.settings_ai_key_missing)
                return@setOnClickListener
            }
            val saved = aiActions.saveApiKey(provider, typed)
            binding.etAiApiKey.setText("")
            if (saved) {
                binding.tvAiTestStatus.visibility = View.GONE
                renderKeyAndModelFor(provider, forceReloadModel = false)
                renderTranslationStatus(uiStateFlow.value)
            } else {
                binding.tvAiTestStatus.visibility = View.VISIBLE
                binding.tvAiTestStatus.setTextColor(COLOR_WARNING)
                binding.tvAiTestStatus.setText(R.string.settings_ai_key_save_failed)
            }
        }

        binding.btnDeleteAiKey.setOnClickListener {
            val provider = uiStateFlow.value.aiProvider
            aiActions.deleteApiKey(provider)
            binding.etAiApiKey.setText("")
            binding.tvAiTestStatus.visibility = View.GONE
            renderKeyAndModelFor(provider, forceReloadModel = false)
            renderTranslationStatus(uiStateFlow.value)
        }

        binding.btnTestAiConnection.setOnClickListener {
            val provider = uiStateFlow.value.aiProvider
            val typedKey = binding.etAiApiKey.text?.toString()?.trim().orEmpty()
            if (!aiActions.hasApiKey(provider)) {
                if (typedKey.isEmpty()) {
                    binding.tvAiTestStatus.visibility = View.VISIBLE
                    binding.tvAiTestStatus.setTextColor(COLOR_WARNING)
                    binding.tvAiTestStatus.setText(R.string.settings_ai_key_missing)
                    return@setOnClickListener
                }
                if (!aiActions.saveApiKey(provider, typedKey)) {
                    binding.etAiApiKey.setText("")
                    binding.tvAiTestStatus.visibility = View.VISIBLE
                    binding.tvAiTestStatus.setTextColor(COLOR_WARNING)
                    binding.tvAiTestStatus.setText(R.string.settings_ai_key_save_failed)
                    return@setOnClickListener
                }
                binding.etAiApiKey.setText("")
                renderKeyAndModelFor(provider, forceReloadModel = false)
                renderTranslationStatus(uiStateFlow.value)
            }

            val model = binding.etAiModel.text?.toString().orEmpty().trim()
                .ifEmpty { provider.defaultModel }
            aiActions.setAiModel(provider, model)
            renderTranslationStatus(uiStateFlow.value)

            binding.btnTestAiConnection.isEnabled = false
            binding.tvAiTestStatus.visibility = View.VISIBLE
            binding.tvAiTestStatus.setTextColor(COLOR_NEUTRAL)
            binding.tvAiTestStatus.setText(R.string.settings_ai_testing)

            aiActions.testConnection(provider, model) { errorCategory ->
                binding.btnTestAiConnection.isEnabled = true
                binding.tvAiTestStatus.visibility = View.VISIBLE
                if (errorCategory == null) {
                    binding.tvAiTestStatus.setTextColor(COLOR_OK)
                    binding.tvAiTestStatus.setText(R.string.settings_ai_test_ok)
                } else {
                    binding.tvAiTestStatus.setTextColor(COLOR_WARNING)
                    binding.tvAiTestStatus.setText(errorCategory.toNoticeStringRes())
                }
            }
        }

        binding.btnRedownloadModel.setOnClickListener {
            binding.tvModelActionNotice.visibility = View.GONE
            binding.btnRedownloadModel.isEnabled = false
            onRedownload { started ->
                if (started) {
                    binding.tvModelActionNotice.visibility = View.VISIBLE
                    binding.tvModelActionNotice.text =
                        context.getString(R.string.settings_redownload_started)
                } else {
                    // 오프라인이면 MlKitTranslatorEngine.redownload()가 false를 돌려주므로 즉시 안내한다.
                    val msg = context.getString(R.string.settings_redownload_offline)
                    binding.tvModelActionNotice.visibility = View.VISIBLE
                    binding.tvModelActionNotice.text = msg
                    binding.btnRedownloadModel.isEnabled = true
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }

        var uiJob: Job? = null
        var captureJob: Job? = null
        var stateJob: Job? = null
        var tickerJob: Job? = null

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.settings_title)
            .setView(binding.root)
            .setNegativeButton(R.string.btn_close, null)
            .setPositiveButton(R.string.settings_btn_save, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = binding.etCnyRate.text?.toString().orEmpty()
                val parsed = SettingsStore.parseRate(raw)
                if (parsed == null) {
                    // 잘못된 환율 입력은 저장하지 않고 대화상자를 닫지 않은 채 오류만 표시한다.
                    binding.tilCnyRate.error = context.getString(R.string.settings_rate_error)
                } else {
                    val provider = uiStateFlow.value.aiProvider
                    val pendingKey = binding.etAiApiKey.text?.toString()?.trim().orEmpty()
                    if (pendingKey.isNotEmpty() && !aiActions.hasApiKey(provider)) {
                        aiActions.saveApiKey(provider, pendingKey)
                        binding.etAiApiKey.setText("")
                    }
                    binding.tilCnyRate.error = null
                    saveModelName()
                    onSaveRate(parsed)
                    Toast.makeText(context, R.string.toast_rate_saved, Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }

            uiJob = dialogScope.launch {
                uiStateFlow.collect { state ->
                    renderUiControls(state)
                }
            }
            captureJob = dialogScope.launch {
                CaptureRepository.status
                    .map { Triple(it.running, it.lastFrameAtMs != null, it.error) }
                    .distinctUntilChanged()
                    .collect {
                        renderCaptureStatus()
                    }
            }
            stateJob = dialogScope.launch {
                modelStateFlow.collect { state ->
                    renderModelState(state)
                }
            }
            tickerJob = dialogScope.launch {
                while (isActive) {
                    renderCaptureStatus()
                    val current = modelStateFlow.value
                    if (current is ModelState.Downloading) {
                        renderModelState(current)
                    }
                    delay(1000L)
                }
            }
        }

        dialog.setOnDismissListener {
            saveModelName()
            activeConsentDialog?.dismiss()
            activeConsentDialog = null
            binding.etAiApiKey.setText("")
            uiJob?.cancel()
            captureJob?.cancel()
            stateJob?.cancel()
            tickerJob?.cancel()
            dialogScope.cancel()
            onDismiss?.invoke()
        }

        dialog.show()
        return dialog
    }

    private val COLOR_OK = Color.rgb(46, 125, 50)
    private val COLOR_WARNING = Color.rgb(191, 54, 12)
    private val COLOR_NEUTRAL = Color.rgb(69, 90, 100)
}
