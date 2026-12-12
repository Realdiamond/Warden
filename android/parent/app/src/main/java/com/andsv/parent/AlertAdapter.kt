package com.andsv.parent

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.andsv.parent.databinding.ItemAlertBinding

/**
 * One row in the Alerts feed, the way a phone notification looks: the name
 * at the top, the message below it, and the time at the side — the time only,
 * because the day is already known from the Today/Yesterday grouping. The
 * app is shown small underneath, as a real name (WhatsApp, Messenger, …) —
 * never a raw value like "orca" or "android", and never with a "Notification"
 * label in front of it, since this whole screen is already alerts.
 */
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
        val who = row.sender?.takeIf { it.isNotBlank() }
            ?: row.conversation?.takeIf { it.isNotBlank() }
            ?: AppLabel.label(row.app)
        holder.binding.avatar.text = who.firstOrNull()?.uppercase().orEmpty()
        holder.binding.name.text = who
        holder.binding.time.text = TimeFormat.timeOnly(row.capturedAt)
        holder.binding.text.text = row.text ?: ""
        holder.binding.app.text = AppLabel.label(row.app)
    }

    override fun getItemCount(): Int = rows.size

    fun update(newRows: List<LocalDb.StoredEvent>) {
        rows = newRows
        notifyDataSetChanged()
    }
}
