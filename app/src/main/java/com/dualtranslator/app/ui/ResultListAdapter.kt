package com.dualtranslator.app.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.dualtranslator.app.R
import com.dualtranslator.app.core.KrwFormatter
import com.dualtranslator.app.core.OverlayLayout
import com.dualtranslator.app.core.TranslatedItem
import com.dualtranslator.app.databinding.ItemResultCardBinding
import kotlin.math.roundToInt

class ResultListAdapter(
    private val onCardClick: (TranslatedItem) -> Unit,
) : ListAdapter<ResultListAdapter.CardRow, ResultListAdapter.CardViewHolder>(DiffCallback) {

    data class CardRow(
        val item: TranslatedItem,
        val rate: Double,
        val textScale: OverlayLayout.TextScale = OverlayLayout.TextScale.NORMAL,
    )

    fun submitItems(
        items: List<TranslatedItem>,
        rate: Double,
        textScale: OverlayLayout.TextScale = OverlayLayout.TextScale.NORMAL,
    ) {
        submitList(items.map { CardRow(it, rate, textScale) })
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardViewHolder {
        val binding = ItemResultCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return CardViewHolder(binding, onCardClick)
    }

    override fun onBindViewHolder(holder: CardViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class CardViewHolder(
        private val binding: ItemResultCardBinding,
        private val onCardClick: (TranslatedItem) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(row: CardRow) {
            val context = binding.root.context
            val item = row.item
            val scale = row.textScale.factor
            binding.tvPriceBadges.setTextSize(TypedValue.COMPLEX_UNIT_SP, PRICE_BADGE_BASE_SP * scale)
            binding.tvTranslatedText.setTextSize(TypedValue.COMPLEX_UNIT_SP, TRANSLATED_TEXT_BASE_SP * scale)
            binding.tvSourceText.setTextSize(TypedValue.COMPLEX_UNIT_SP, SOURCE_TEXT_BASE_SP * scale)
            binding.tvTranslatedText.text = item.translated
            binding.tvSourceText.text = item.source

            if (item.prices.isNotEmpty()) {
                val formattedPrices = item.prices.joinToString("  ") { price ->
                    context.getString(
                        R.string.detail_price_item,
                        price.raw,
                        KrwFormatter.badge(price.cny, row.rate),
                    )
                }
                binding.tvPriceBadges.text = formattedPrices
                binding.tvPriceBadges.visibility = View.VISIBLE
                val strokePx = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP,
                    2f,
                    context.resources.displayMetrics,
                ).roundToInt()
                binding.cardRoot.strokeWidth = strokePx
                binding.cardRoot.setStrokeColor(ColorStateList.valueOf(PRICE_STROKE_COLOR))
            } else {
                binding.tvPriceBadges.visibility = View.GONE
                val strokePx = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP,
                    1f,
                    context.resources.displayMetrics,
                ).roundToInt()
                binding.cardRoot.strokeWidth = strokePx
                binding.cardRoot.setStrokeColor(ColorStateList.valueOf(DEFAULT_STROKE_COLOR))
            }

            binding.cardRoot.setOnClickListener {
                onCardClick(item)
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<CardRow>() {
        override fun areItemsTheSame(oldItem: CardRow, newItem: CardRow): Boolean =
            oldItem.item.id == newItem.item.id && oldItem.item.source == newItem.item.source

        override fun areContentsTheSame(oldItem: CardRow, newItem: CardRow): Boolean =
            oldItem == newItem
    }

    private companion object {
        const val PRICE_BADGE_BASE_SP = 15f
        const val TRANSLATED_TEXT_BASE_SP = 17f
        const val SOURCE_TEXT_BASE_SP = 14f
        val PRICE_STROKE_COLOR = Color.rgb(255, 179, 0)
        val DEFAULT_STROKE_COLOR = Color.rgb(207, 216, 220)
    }
}
