package com.andsv.parent

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.LruCache
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.andsv.parent.databinding.ActivityMediaBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Media captured on the phone — photos as thumbnails, voice notes, call
 * recordings and documents — newest first, from the server. The type filter
 * (Photos / Voice notes / Call recordings / Documents) and the day filter
 * work like the web dashboard's, and "Load all" walks every page of the
 * server's media history, not just the first 500 rows. Tap a file to open
 * it on this phone.
 *
 * The server stores each file as a media event whose payload holds the media
 * type, content type, size, app and name (see workers/api/src/index.ts, POST
 * /v1/media); the bytes come back from GET /v1/devices/:id/media/:mediaId.
 * Nothing here is a bare file id any more.
 */
class MediaActivity : AppCompatActivity() {

    data class MediaItem(
        val id: String,
        val mediaType: String,
        val contentType: String,
        val size: Long,
        val app: String,
        val name: String,
        val durationSec: Long,
        val capturedAt: String,
    ) {
        val kind: MediaFilter.Kind get() = MediaFilter.kindOf(mediaType, contentType)
    }

    private lateinit var binding: ActivityMediaBinding
    private lateinit var store: Store

    private var deviceId: String = ""
    private var deviceName: String = ""
    private var serverId: String = "cloudflare"

    private val allItems = mutableListOf<MediaItem>()
    private var nextBefore: String? = null
    private var nextBeforeId: String? = null
    private var endReached = false
    private var loading = false
    private var spinnersReady = false

    private val typeOptions = listOf(
        null to "All media",
        MediaFilter.Kind.PHOTO to "Photos",
        MediaFilter.Kind.VOICE to "Voice notes",
        MediaFilter.Kind.CALL to "Call recordings",
        MediaFilter.Kind.DOCUMENT to "Documents",
    )
    private val dayOptions = listOf(
        "All days" to null,
        "Today" to 0,
        "Yesterday" to 1,
        "Last 7 days" to 7,
    )
    private var typeIndex = 0
    private var dayIndex = 0

    private lateinit var adapter: MediaAdapter

    /** Small in-memory thumbnail cache, so scrolling back does not re-download. */
    private val thumbs = object : LruCache<String, Bitmap>(40) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        serverId = store.currentServerId
        deviceId = intent.getStringExtra("deviceId") ?: ""
        deviceName = intent.getStringExtra("deviceName") ?: getString(R.string.app_name)
        if (deviceId.isEmpty()) {
            finish()
            return
        }
        binding = ActivityMediaBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = getString(R.string.media_title)
        binding.serverLine.text = "$deviceName · ${store.currentServer.name}"
        DeviceNav.bindMenuButton(binding.menuButton, this, deviceId, deviceName)

        adapter = MediaAdapter(emptyList(), thumbs, { item -> openItem(item) }) { item, holder ->
            loadThumb(item, holder)
        }
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter

        setupSpinner(binding.typeSpinner, typeOptions.map { it.second }) { position ->
            typeIndex = position
            refreshList()
        }
        setupSpinner(binding.daySpinner, dayOptions.map { it.first }) { position ->
            dayIndex = position
            refreshList()
        }
        binding.loadAll.setOnClickListener { loadAll() }
        binding.loadMore.setOnClickListener { loadMore() }
        spinnersReady = true
        loadMore()
    }

    private fun api() = Api(store.baseUrl, store.tokenFor(serverId))

    private fun setupSpinner(
        spinner: android.widget.Spinner,
        labels: List<String>,
        onPick: (Int) -> Unit,
    ) {
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                if (!spinnersReady) return
                onPick(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
    }

    private fun dayStartInstant(): Instant? {
        val daysBack = dayOptions[dayIndex].second ?: return null
        val zone = ZoneId.systemDefault()
        return LocalDate.now(zone).minusDays(daysBack.toLong()).atStartOfDay(zone).toInstant()
    }

    private fun currentFilter(): MediaFilter.Kind? = typeOptions[typeIndex].first

    private fun refreshList() {
        val kind = currentFilter()
        val dayStart = dayStartInstant()
        val shown = allItems.filter { item ->
            (kind == null || item.kind == kind) &&
                (dayStart == null || (TimeFormat.parse(item.capturedAt)?.let { it >= dayStart } ?: true))
        }
        adapter.update(shown)
        binding.empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        binding.progress.text = if (allItems.isEmpty()) {
            ""
        } else {
            getString(R.string.media_loaded, allItems.size)
        }
    }

    /** One more page of media from the server. */
    private fun loadMore() {
        if (loading || endReached) return
        loading = true
        binding.progress.text = getString(R.string.loading)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val (items, before, beforeId) = api()
                    .eventsRawPaged(deviceId, "media", 500, nextBefore, nextBeforeId)
                val parsed = items.mapNotNull { parse(it) }
                withContext(Dispatchers.Main) {
                    if (parsed.isEmpty() && before == null) endReached = true
                    nextBefore = before
                    nextBeforeId = beforeId
                    if (before == null) endReached = true
                    val known = allItems.map { it.id }.toSet()
                    allItems.addAll(parsed.filter { it.id !in known })
                    allItems.sortByDescending { it.capturedAt }
                    loading = false
                    refreshList()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    loading = false
                    binding.progress.text = getString(R.string.load_failed, e.message ?: "")
                }
            }
        }
    }

    /** Every page of media from the server, until there is nothing more. */
    private fun loadAll() {
        if (loading) return
        loading = true
        binding.progress.text = getString(R.string.loading)
        lifecycleScope.launch(Dispatchers.IO) {
            var batches = 0
            try {
                while (!endReached) {
                    val (items, before, beforeId) = api()
                        .eventsRawPaged(deviceId, "media", 500, nextBefore, nextBeforeId)
                    val parsed = items.mapNotNull { parse(it) }
                    val known = allItems.map { it.id }.toSet()
                    allItems.addAll(parsed.filter { it.id !in known })
                    batches++
                    nextBefore = before
                    nextBeforeId = beforeId
                    if (before == null || parsed.isEmpty()) {
                        endReached = true
                    }
                    withContext(Dispatchers.Main) {
                        allItems.sortByDescending { it.capturedAt }
                        binding.progress.text =
                            getString(R.string.load_progress, allItems.size, batches)
                    }
                }
                withContext(Dispatchers.Main) {
                    loading = false
                    refreshList()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    loading = false
                    binding.progress.text = getString(R.string.load_failed, e.message ?: "")
                }
            }
        }
    }

    /** Decode a photo thumbnail in the background, once per file. */
    private fun loadThumb(item: MediaItem, holder: MediaAdapter.Holder) {
        if (item.kind != MediaFilter.Kind.PHOTO) return
        thumbs.get(item.id)?.let {
            holder.binding.thumb.setImageBitmap(it)
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val bytes = api().mediaBytes(deviceId, item.id) ?: return@launch
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            val scale = maxOf(1, minOf(options.outWidth, options.outHeight) / 144)
            val decode = BitmapFactory.Options().apply { inSampleSize = scale }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decode) ?: return@launch
            thumbs.put(item.id, bitmap)
            withContext(Dispatchers.Main) {
                holder.binding.thumb.setImageBitmap(bitmap)
            }
        }
    }

    /** Download a file to this phone's cache and open it with a viewer. */
    private fun openItem(item: MediaItem) {
        lifecycleScope.launch(Dispatchers.IO) {
            val bytes = api().mediaBytes(deviceId, item.id)
            if (bytes == null) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MediaActivity, R.string.not_available_server, Toast.LENGTH_SHORT,
                    ).show()
                }
                return@launch
            }
            val safeName = item.name.ifBlank { "media-${item.id.take(8)}" }
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val file = File(cacheDir, safeName)
            file.writeBytes(bytes)
            val uri = FileProvider.getUriForFile(
                this@MediaActivity, "$packageName.fileprovider", file,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, item.contentType.ifBlank { "application/octet-stream" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            withContext(Dispatchers.Main) {
                try {
                    startActivity(intent)
                } catch (e: Exception) {
                    Toast.makeText(
                        this@MediaActivity, R.string.not_available_server, Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    companion object {
        /** One media event payload into a list item. Null when it is not media. */
        fun parse(o: JSONObject): MediaItem? {
            val id = o.optString("eventId", "").ifEmpty { return null }
            return MediaItem(
                id = id,
                mediaType = o.optString("mediaType", ""),
                contentType = o.optString("contentType", ""),
                size = o.optLong("size", 0),
                app = o.optString("app", ""),
                name = o.optString("name", ""),
                durationSec = o.optLong("durationSec", 0),
                capturedAt = o.optString("capturedAt", ""),
            )
        }
    }
}
