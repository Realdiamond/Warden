package com.andsv.parent

import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.andsv.parent.databinding.ItemMessageBinding
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One row in an open conversation: a day separator, or one message bubble.
 * Incoming messages sit on a surface card on the left; outgoing messages sit
 * on a brand-wash bubble on the right — like the web dashboard's thread. */
sealed interface ChatItem {
    data class Day(val label: String) : ChatItem
    data class Msg(val event: LocalDb.StoredEvent) : ChatItem
}

class MessageAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var items: List<ChatItem> = emptyList()
    private val events = mutableListOf<LocalDb.StoredEvent>()

    class MsgHolder(val binding: ItemMessageBinding) : RecyclerView.ViewHolder(binding.root)
    class DayHolder(val label: TextView) : RecyclerView.ViewHolder(label)

    override fun getItemViewType(position: Int): Int =
        if (items[position] is ChatItem.Day) TYPE_DAY else TYPE_MSG

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return if (viewType == TYPE_DAY) {
            val label = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_day_separator, parent, false) as TextView
            DayHolder(label)
        } else {
            val binding = ItemMessageBinding.inflate(
                LayoutInflater.from(parent.context), parent, false,
            )
            MsgHolder(binding)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is ChatItem.Day -> (holder as DayHolder).label.text = item.label
            is ChatItem.Msg -> {
                val binding = (holder as MsgHolder).binding
                val row = item.event
                val outgoing = row.direction == "out"
                val who = if (outgoing) "You" else row.sender ?: "Unknown"
                binding.meta.text = "$who · ${TimeFormat.timeOnly(row.capturedAt)}"
                binding.text.text = row.text ?: ""
                binding.bubble.setBackgroundResource(
                    if (outgoing) R.drawable.bubble_out else R.drawable.bubble_in,
                )
                val params = binding.bubble.layoutParams as ViewGroup.MarginLayoutParams
                params.marginStart = if (outgoing) 48 else 0
                params.marginEnd = if (outgoing) 0 else 48
                binding.bubble.layoutParams = params
                binding.root.gravity = if (outgoing) Gravity.END else Gravity.START
            }
        }
    }

    override fun getItemCount(): Int = items.size

    /** Messages only, not day separators — used for the search match count. */
    fun messageCount(): Int = events.size

    fun first(): LocalDb.StoredEvent? = events.firstOrNull()

    fun setRows(newRows: List<LocalDb.StoredEvent>) {
        events.clear()
        events.addAll(newRows)
        rebuild()
    }

    /** Prepend older messages above the ones already shown. */
    fun prepend(older: List<LocalDb.StoredEvent>) {
        if (older.isEmpty()) return
        events.addAll(0, older)
        rebuild()
    }

    private fun rebuild() {
        items = group(events)
        notifyDataSetChanged()
    }

    companion object {
        const val TYPE_DAY = 0
        const val TYPE_MSG = 1

        /** Events, oldest first, with a day separator before each new day. */
        fun group(events: List<LocalDb.StoredEvent>): List<ChatItem> {
            val out = mutableListOf<ChatItem>()
            var lastDay: String? = null
            for (event in events) {
                val day = dayLabel(event.capturedAt)
                if (day != lastDay) {
                    out.add(ChatItem.Day(day))
                    lastDay = day
                }
                out.add(ChatItem.Msg(event))
            }
            return out
        }

        /** "Today", "Yesterday", or "Fri, Dec 12" for an ISO timestamp. */
        fun dayLabel(iso: String, today: LocalDate = LocalDate.now(ZoneId.systemDefault())): String {
            val date = try {
                Instant.parse(iso).atZone(ZoneId.systemDefault()).toLocalDate()
            } catch (e: Exception) {
                return iso.take(10)
            }
            return when (date) {
                today -> "Today"
                today.minusDays(1) -> "Yesterday"
                else -> date.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US))
            }
        }
    }
}
