package com.dualtranslator.app.settings

import android.content.Context
import com.dualtranslator.app.core.AiProvider
import com.dualtranslator.app.core.FloatingButtonPosition
import com.dualtranslator.app.core.OverlayLayout

class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    var cnyRate: Double
        get() = prefs.getString(KEY_CNY_RATE, null)?.let(::parseRate) ?: DEFAULT_CNY_RATE
        set(value) {
            val valid = if (value.isFinite() && value > 0.0 && value <= MAX_CNY_RATE) {
                value
            } else {
                DEFAULT_CNY_RATE
            }
            prefs.edit().putString(KEY_CNY_RATE, valid.toString()).apply()
        }

    var autoTranslate: Boolean
        get() = prefs.getBoolean(KEY_AUTO_TRANSLATE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_TRANSLATE, value).apply()
        }

    var listMode: Boolean
        get() = prefs.getBoolean(KEY_LIST_MODE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_LIST_MODE, value).apply()
        }

    var textScale: OverlayLayout.TextScale
        get() = OverlayLayout.TextScale.fromId(prefs.getString(KEY_TEXT_SCALE, null))
        set(value) {
            prefs.edit().putString(KEY_TEXT_SCALE, value.id).apply()
        }

    var floatingButtonFraction: FloatingButtonPosition.Fraction
        get() {
            val fx = prefs.getFloat(KEY_FLOATING_X_FRACTION, FloatingButtonPosition.DEFAULT_X_FRACTION)
            val fy = prefs.getFloat(KEY_FLOATING_Y_FRACTION, FloatingButtonPosition.DEFAULT_Y_FRACTION)
            return FloatingButtonPosition.Fraction(
                x = if (fx.isFinite()) fx.coerceIn(0f, 1f) else FloatingButtonPosition.DEFAULT_X_FRACTION,
                y = if (fy.isFinite()) fy.coerceIn(0f, 1f) else FloatingButtonPosition.DEFAULT_Y_FRACTION,
            )
        }
        set(value) {
            val safeX = if (value.x.isFinite()) value.x.coerceIn(0f, 1f) else FloatingButtonPosition.DEFAULT_X_FRACTION
            val safeY = if (value.y.isFinite()) value.y.coerceIn(0f, 1f) else FloatingButtonPosition.DEFAULT_Y_FRACTION
            prefs.edit()
                .putFloat(KEY_FLOATING_X_FRACTION, safeX)
                .putFloat(KEY_FLOATING_Y_FRACTION, safeY)
                .apply()
        }

    var aiEnabled: Boolean
        get() = prefs.getBoolean(KEY_AI_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AI_ENABLED, value).apply()
        }

    var aiAutoTranslate: Boolean
        get() = prefs.getBoolean(KEY_AI_AUTO_TRANSLATE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AI_AUTO_TRANSLATE, value).apply()
        }

    var aiProvider: AiProvider
        get() = AiProvider.fromId(prefs.getString(KEY_AI_PROVIDER, AiProvider.GEMINI.id))
        set(value) {
            prefs.edit().putString(KEY_AI_PROVIDER, value.id).apply()
        }

    var consentedAiProvider: AiProvider?
        get() = prefs.getString(KEY_AI_CONSENTED_PROVIDER, null)?.let { id ->
            AiProvider.entries.firstOrNull { it.id == id }
        }
        set(value) {
            if (value == null) {
                prefs.edit().remove(KEY_AI_CONSENTED_PROVIDER).apply()
            } else {
                prefs.edit().putString(KEY_AI_CONSENTED_PROVIDER, value.id).apply()
            }
        }

    fun getAiModel(provider: AiProvider): String {
        val stored = prefs.getString(modelKey(provider), null)?.trim()
        return if (stored.isNullOrEmpty()) provider.defaultModel else stored
    }

    fun setAiModel(provider: AiProvider, model: String) {
        val trimmed = model.trim()
        if (trimmed.isEmpty() || trimmed == provider.defaultModel) {
            prefs.edit().remove(modelKey(provider)).apply()
        } else {
            prefs.edit().putString(modelKey(provider), trimmed).apply()
        }
    }

    private fun modelKey(provider: AiProvider): String = "ai_model_${provider.id}"

    companion object {
        const val DEFAULT_CNY_RATE = 195.0
        private const val MAX_CNY_RATE = 10000.0
        private const val PREFS_NAME = "dual_translator_settings"
        private const val KEY_CNY_RATE = "cny_rate"
        private const val KEY_AUTO_TRANSLATE = "auto_translate"
        private const val KEY_LIST_MODE = "list_mode"
        private const val KEY_TEXT_SCALE = "text_scale"
        private const val KEY_FLOATING_X_FRACTION = "floating_x_fraction"
        private const val KEY_FLOATING_Y_FRACTION = "floating_y_fraction"
        private const val KEY_AI_ENABLED = "ai_enabled"
        private const val KEY_AI_AUTO_TRANSLATE = "ai_auto_translate"
        private const val KEY_AI_PROVIDER = "ai_provider"
        private const val KEY_AI_CONSENTED_PROVIDER = "ai_consented_provider"

        fun parseRate(input: String): Double? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null
            val parsed = trimmed.toDoubleOrNull() ?: return null
            if (!parsed.isFinite() || parsed <= 0.0 || parsed > MAX_CNY_RATE) return null
            return parsed
        }
    }
}
