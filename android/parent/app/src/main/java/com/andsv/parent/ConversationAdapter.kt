package com.andsv.parent

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.andsv.parent.databinding.ItemConversationBinding

/** One row in the Chats list: an avatar with the first letter, the conversation
 * name, the last message, the count and last time, and the app as a pill. */
class ConversationAdapter(
    private var rows: List<LocalDb.ConversationRow>,
    private val onClick: (LocalDb.ConversationRow) -> Unit,
) : RecyclerView.Adapter<ConversationAdapter.Holder>() {

    class Holder(val binding: ItemConversationBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemConversationBinding.inflate(
            LayoutInflater.from(parent.context), parent, false,
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = rows[position]
        holder.binding.avatar.text = row.conversation.firstOrNull()?.uppercase().orEmpty()
        holder.binding.name.text = row.conversation
        val preview = row.lastText?.takeIf { it.isNotBlank() } ?: ""
        holder.binding.preview.text = if (row.lastSender.isNullOrBlank()) {
            preview
        } else {
            "${row.lastSender}: $preview"
        }
        holder.binding.meta.text = "${row.count} messages · ${TimeFormat.formatDayTime(row.lastCapturedAt)}"
        holder.binding.appPill.text = appLabel(row.app)
        holder.itemView.setOnClickListener { onClick(row) }
    }

    override fun getItemCount(): Int = rows.size

    fun update(newRows: List<LocalDb.ConversationRow>) {
        rows = newRows
        notifyDataSetChanged()
    }

    private fun appLabel(pkg: String): String = AppLabel.label(pkg)
}
