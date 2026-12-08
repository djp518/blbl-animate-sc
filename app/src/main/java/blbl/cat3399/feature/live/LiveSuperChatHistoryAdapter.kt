package blbl.cat3399.feature.live

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.core.image.ImageLoader
import blbl.cat3399.core.image.ImageUrl
import blbl.cat3399.core.model.LiveSuperChat
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.databinding.ItemLiveSuperChatHistoryBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class LiveSuperChatHistoryAdapter : RecyclerView.Adapter<LiveSuperChatHistoryAdapter.Vh>() {
    private val items = ArrayList<LiveSuperChat>()

    fun submit(list: List<LiveSuperChat>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Vh {
        val binding =
            ItemLiveSuperChatHistoryBinding.inflate(
                LayoutInflater.from(parent.context).cloneInUserScale(parent.context),
                parent,
                false,
            )
        return Vh(binding)
    }

    override fun onBindViewHolder(holder: Vh, position: Int) {
        holder.bind(items[position])
    }

    class Vh(private val binding: ItemLiveSuperChatHistoryBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: LiveSuperChat) {
            val headerColor = parseColor(item.backgroundColor, DEFAULT_HEADER_COLOR)
            val bodyColor = parseColor(item.backgroundBottomColor, DEFAULT_BODY_COLOR)
            binding.liveScHistoryHeader.setBackgroundColor(headerColor)
            binding.tvScHistoryMessage.setBackgroundColor(bodyColor)

            binding.tvScHistoryUser.text = item.userName.ifBlank { "匿名" }
            binding.tvScHistoryUser.setTextColor(parseColor(item.userNameColor, DEFAULT_USER_COLOR))
            binding.tvScHistoryPrice.text = "￥${item.price}"
            binding.tvScHistoryPrice.setTextColor(parseColor(item.backgroundPriceColor, DEFAULT_PRICE_COLOR))
            binding.tvScHistoryMessage.text = item.message
            binding.tvScHistoryMessage.setTextColor(parseColor(item.messageFontColor, Color.WHITE))

            val timeText = formatTime(item.startTimeSeconds)
            binding.tvScHistoryTime.text = timeText
            binding.tvScHistoryTime.visibility = if (timeText.isEmpty()) View.GONE else View.VISIBLE

            binding.root.contentDescription =
                "醒目留言，${binding.tvScHistoryUser.text}，${binding.tvScHistoryPrice.text}，${item.message}"

            ImageLoader.loadInto(binding.ivScHistoryAvatar, ImageUrl.avatar(item.userFaceUrl))
            val backgroundImage = item.backgroundImageUrl
            binding.ivScHistoryBackground.visibility =
                if (backgroundImage.isNullOrBlank()) View.GONE else View.VISIBLE
            ImageLoader.loadInto(binding.ivScHistoryBackground, backgroundImage)
        }

        private fun formatTime(epochSeconds: Long?): String {
            val seconds = epochSeconds?.takeIf { it > 0L } ?: return ""
            return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(seconds * 1_000L))
        }

        private fun parseColor(raw: String, fallback: Int): Int =
            runCatching { Color.parseColor(raw.trim()) }.getOrDefault(fallback)

        private companion object {
            const val DEFAULT_HEADER_COLOR = 0xFFEDF5FF.toInt()
            const val DEFAULT_BODY_COLOR = 0xFF2A60B2.toInt()
            const val DEFAULT_USER_COLOR = 0xFF666666.toInt()
            const val DEFAULT_PRICE_COLOR = 0xFF7497CD.toInt()
        }
    }
}
