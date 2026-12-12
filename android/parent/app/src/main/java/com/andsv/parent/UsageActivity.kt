package com.andsv.parent

import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.andsv.parent.databinding.ActivityUsageBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * App usage from the server: which apps the phone used, and for how long, most
 * used first.
 *
 * Two real bugs made this screen look empty before: it asked the server for
 * kind "usage", but the server's usage events are kind "app_usage" (see
 * workers/api/src/index.ts EVENT_KINDS) — so the server always answered with
 * nothing — and it read the time from "durationMs", while the phone reports
 * "foregroundMs". Both are fixed here, and the screen now walks every page
 * of usage history with Load all, with a day filter like the web's.
 */
class UsageActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUsageBinding
    private lateinit var store: Store

    private var deviceId: String = ""
    private var deviceName: String = ""
    private var serverId: String = "cloudflare"

    private val rows = mutableListOf<JSONObject>()
    private var nextBefore: String? = null
    private var nextBeforeId: String? = null
    private var endReached = false
    private var loading = false
    private var spinnerReady = false

    private val dayOptions = listOf(
        "All days" to null,
        "Today" to 0,
        "Yesterday" to 1,
        "Last 7 days" to 7,
    )
    private var dayIndex = 0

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
        binding = ActivityUsageBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = getString(R.string.usage_title)
        binding.serverLine.text = "$deviceName · ${store.currentServer.name}"
        DeviceNav.bindMenuButton(binding.menuButton, this, deviceId, deviceName)
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, dayOptions.map { it.first })
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.daySpinner.adapter = adapter
        binding.daySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                if (!spinnerReady) return
                dayIndex = position
                render()
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
        binding.loadAll.setOnClickListener { loadAll() }
        binding.loadMore.setOnClickListener { loadMore() }
        spinnerReady = true
        loadMore()
    }

    private fun api() = Api(store.baseUrl, store.tokenFor(serverId))

    private fun dayStartInstant(): Instant? {
        val daysBack = dayOptions[dayIndex].second ?: return null
        val zone = ZoneId.systemDefault()
        return LocalDate.now(zone).minusDays(daysBack.toLong()).atStartOfDay(zone).toInstant()
    }

    private fun loadMore() {
        if (loading || endReached) return
        loading = true
        binding.progress.text = getString(R.string.loading)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val (items, before, beforeId) = api()
                    .eventsRawPaged(deviceId, "app_usage", 500, nextBefore, nextBeforeId)
                withContext(Dispatchers.Main) {
                    rows.addAll(items)
                    nextBefore = before
                    nextBeforeId = beforeId
                    if (before == null) endReached = true
                    loading = false
                    render()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    loading = false
                    binding.progress.text = getString(R.string.load_failed, e.message ?: "")
                }
            }
        }
    }

    private fun loadAll() {
        if (loading) return
        loading = true
        binding.progress.text = getString(R.string.loading)
        lifecycleScope.launch(Dispatchers.IO) {
            var batches = 0
            try {
                while (!endReached) {
                    val (items, before, beforeId) = api()
                        .eventsRawPaged(deviceId, "app_usage", 500, nextBefore, nextBeforeId)
                    rows.addAll(items)
                    batches++
                    nextBefore = before
                    nextBeforeId = beforeId
                    if (before == null || items.isEmpty()) endReached = true
                    withContext(Dispatchers.Main) {
                        binding.progress.text =
                            getString(R.string.load_progress, rows.size, batches)
                    }
                }
                withContext(Dispatchers.Main) {
                    loading = false
                    render()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    loading = false
                    binding.progress.text = getString(R.string.load_failed, e.message ?: "")
                }
            }
        }
    }

    private fun render() {
        val dayStart = dayStartInstant()
        val byApp = mutableMapOf<String, Pair<Long, Long>>()
        for (row in rows) {
            val at = row.optString("capturedAt", "")
            if (dayStart != null && (TimeFormat.parse(at)?.let { it < dayStart } ?: false)) continue
            val app = row.optString("app", "").ifEmpty { row.optString("packageName", "") }
            val seconds = aggregateSeconds(row)
            val (count, total) = byApp[app] ?: Pair(0L, 0L)
            byApp[app] = Pair(count + 1, total + seconds)
        }
        val sorted = byApp.entries.sortedByDescending { it.value.second }
        val content = binding.content
        content.removeAllViews()
        if (sorted.isEmpty()) {
            content.addView(infoText(getString(R.string.no_usage)))
            binding.progress.text = ""
            return
        }
        for ((app, value) in sorted) {
            val (count, seconds) = value
            val minutes = seconds / 60
            val label = AppLabel.label(app.ifEmpty { null })
            val time = if (seconds > 0) " · ${minutes} min" else ""
            content.addView(infoText("• $label$time · $count reports"))
        }
        binding.progress.text = if (endReached) {
            getString(R.string.end_of_list)
        } else {
            getString(R.string.usage_loaded, rows.size)
        }
    }

    private fun infoText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(this@UsageActivity, R.color.muted))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(0, 0, 0, dp(6))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        /** Seconds of foreground time in one usage event. The phone reports
         * "foregroundMs" — the old code only looked for "durationMs", so every
         * report counted as zero seconds. Pure, so the tests can check it. */
        fun aggregateSeconds(row: JSONObject): Long = when {
            row.has("foregroundMs") -> row.optLong("foregroundMs") / 1000
            row.has("durationMs") -> row.optLong("durationMs") / 1000
            row.has("durationSec") -> row.optLong("durationSec")
            row.has("seconds") -> row.optLong("seconds")
            else -> 0L
        }
    }
}
