package com.andsv.parent

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.andsv.parent.databinding.ItemAlertBinding

/** One row in the Alerts feed: an avatar with the app's first letter, which app,
 * who sent it, when, and the message text. */
class AlertAdapter(
    private var rows: List<LocalDb.StoredEvent>,
) : RecyclerView.Adapter<AlertAdapter.Holder>() {

    class Holder(val binding: ItemAlertBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemAlertBinding.inflate(
            LayoutInflater.from(parent.context), parent, false,
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = rows[position]
        val who = row.sender?.takeIf { it.isNotBlank() } ?: "Unknown"
        holder.binding.avatar.text = appLabel(row.app).firstOrNull()?.uppercase().orEmpty()
        holder.binding.meta.text = "Notification · ${appLabel(row.app)} · $who · ${row.capturedAt}"
        holder.binding.text.text = row.text ?: ""
    }

    override fun getItemCount(): Int = rows.size

    fun update(newRows: List<LocalDb.StoredEvent>) {
        rows = newRows
        notifyDataSetChanged()
    }

    private fun appLabel(pkg: String?): String = pkg?.substringAfterLast('.') ?: "Unknown"
}
