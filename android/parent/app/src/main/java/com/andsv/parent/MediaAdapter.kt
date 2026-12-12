package com.andsv.parent

import android.graphics.Bitmap
import android.util.LruCache
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.andsv.parent.databinding.ItemMediaBinding

/**
 * One row in the Media list: a photo thumbnail (or a plain card for voice
 * notes, call recordings and documents), the file name, and its kind, size
 * and time. Photos are shown as photos — never as bare file ids.
 */
class MediaAdapter(
    private var rows: List<MediaActivity.MediaItem>,
    private val thumbs: LruCache<String, Bitmap>,
    private val onClick: (MediaActivity.MediaItem) -> Unit,
    private val onBindThumb: (MediaActivity.MediaItem, Holder) -> Unit,
) : RecyclerView.Adapter<MediaAdapter.Holder>() {

    class Holder(val binding: ItemMediaBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemMediaBinding.inflate(
            LayoutInflater.from(parent.context), parent, false,
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = rows[position]
        holder.binding.name.text = MediaFilter.displayName(row.name, row.kind)
        val kindLabel = when (row.kind) {
            MediaFilter.Kind.PHOTO -> "Photo"
            MediaFilter.Kind.VOICE -> "Voice note"
            MediaFilter.Kind.CALL -> "Call recording"
            MediaFilter.Kind.DOCUMENT -> "Document"
        }
        val size = if (row.size > 0) " · ${MediaFilter.humanSize(row.size)}" else ""
        val duration = if (row.durationSec > 0) " · ${row.durationSec}s" else ""
        val app = AppLabel.label(row.app.ifEmpty { null })
        holder.binding.meta.text =
            "$kindLabel · $app$size$duration · ${TimeFormat.formatDayTime(row.capturedAt)}"
        val cached = thumbs.get(row.id)
        if (cached != null) {
            holder.binding.thumb.setImageBitmap(cached)
        } else {
            holder.binding.thumb.setImageDrawable(null)
            if (row.kind == MediaFilter.Kind.PHOTO) onBindThumb(row, holder)
        }
        holder.itemView.setOnClickListener { onClick(row) }
    }

    override fun getItemCount(): Int = rows.size

    fun update(newRows: List<MediaActivity.MediaItem>) {
        rows = newRows
        notifyDataSetChanged()
    }
}
