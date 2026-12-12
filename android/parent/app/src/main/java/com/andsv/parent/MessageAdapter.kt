package com.andsv.parent

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.andsv.parent.databinding.ItemMessageBinding

/** One message row in an open conversation, oldest on top. Owns its list. */
class MessageAdapter : RecyclerView.Adapter<MessageAdapter.Holder>() {

    private val rows = mutableListOf<LocalDb.StoredEvent>()

    class Holder(val binding: ItemMessageBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemMessageBinding.inflate(
            LayoutInflater.from(parent.context), parent, false,
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = rows[position]
        val who = when (row.direction) {
            "out" -> "You"
            else -> row.sender ?: "Unknown"
        }
        holder.binding.meta.text = "$who · ${row.capturedAt}"
        holder.binding.text.text = row.text ?: ""
    }

    override fun getItemCount(): Int = rows.size

    fun first(): LocalDb.StoredEvent? = rows.firstOrNull()

    fun setRows(newRows: List<LocalDb.StoredEvent>) {
        rows.clear()
        rows.addAll(newRows)
        notifyDataSetChanged()
    }

    /** Prepend older messages above the ones already shown. */
    fun prepend(older: List<LocalDb.StoredEvent>) {
        if (older.isEmpty()) return
        rows.addAll(0, older)
        notifyItemRangeInserted(0, older.size)
    }
}
