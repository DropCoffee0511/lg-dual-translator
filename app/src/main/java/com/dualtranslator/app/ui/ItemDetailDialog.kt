package com.dualtranslator.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.dualtranslator.app.R
import com.dualtranslator.app.core.AiProvider
import com.dualtranslator.app.core.KrwFormatter
import com.dualtranslator.app.core.TranslatedItem
import com.dualtranslator.app.databinding.DialogItemDetailBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

object ItemDetailDialog {

    fun show(context: Context, item: TranslatedItem, rate: Double): AlertDialog {
        val binding = DialogItemDetailBinding.inflate(LayoutInflater.from(context))
        binding.tvDetailTranslated.text = item.translated
        binding.tvDetailSource.text = item.source
        binding.tvDetailTranslationSource.text =
            context.getString(R.string.detail_translation_source, sourceLabel(context, item))

        if (item.prices.isNotEmpty()) {
            binding.layoutDetailPrices.visibility = View.VISIBLE
            binding.tvDetailPrices.text = item.prices.joinToString("\n") { price ->
                context.getString(
                    R.string.detail_price_item,
                    price.raw,
                    KrwFormatter.badge(price.cny, rate),
                )
            }
        } else {
            binding.layoutDetailPrices.visibility = View.GONE
        }

        binding.btnCopyTranslated.setOnClickListener {
            copyToClipboard(
                context = context,
                label = context.getString(R.string.clip_label_translated),
                text = item.translated,
                toastMessage = context.getString(R.string.toast_copied_translated),
            )
        }

        binding.btnCopySource.setOnClickListener {
            copyToClipboard(
                context = context,
                label = context.getString(R.string.clip_label_source),
                text = item.source,
                toastMessage = context.getString(R.string.toast_copied_source),
            )
        }

        return MaterialAlertDialogBuilder(context)
            .setTitle(R.string.detail_title)
            .setView(binding.root)
            .setPositiveButton(R.string.btn_close, null)
            .show()
    }

    fun showCopyChoice(context: Context, item: TranslatedItem): AlertDialog {
        val options = arrayOf(
            context.getString(R.string.copy_option_korean),
            context.getString(R.string.copy_option_chinese),
        )
        return MaterialAlertDialogBuilder(context)
            .setTitle(R.string.copy_dialog_title)
            .setItems(options) { _, which ->
                if (which == 0) {
                    copyToClipboard(
                        context = context,
                        label = context.getString(R.string.clip_label_translated),
                        text = item.translated,
                        toastMessage = context.getString(R.string.toast_copied_translated),
                    )
                } else {
                    copyToClipboard(
                        context = context,
                        label = context.getString(R.string.clip_label_source),
                        text = item.source,
                        toastMessage = context.getString(R.string.toast_copied_source),
                    )
                }
            }
            .setNegativeButton(R.string.btn_close, null)
            .show()
    }

    private fun sourceLabel(context: Context, item: TranslatedItem): String {
        val providerId = item.aiProviderId ?: return context.getString(R.string.ai_badge_on_device)
        val labelRes = when (AiProvider.fromId(providerId)) {
            AiProvider.GEMINI -> R.string.ai_provider_gemini
            AiProvider.CLAUDE -> R.string.ai_provider_claude
            AiProvider.DEEPSEEK -> R.string.ai_provider_deepseek
            AiProvider.OPENAI -> R.string.ai_provider_openai
            AiProvider.OPENROUTER -> R.string.ai_provider_openrouter
            AiProvider.QWEN -> R.string.ai_provider_qwen
            AiProvider.MISTRAL -> R.string.ai_provider_mistral
            AiProvider.GROQ -> R.string.ai_provider_groq
        }
        return context.getString(R.string.ai_badge_provider, context.getString(labelRes))
    }

    private fun copyToClipboard(
        context: Context,
        label: String,
        text: String,
        toastMessage: String,
    ) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
    }
}
