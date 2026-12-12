package com.andsv.parent

import android.os.Bundle
import android.util.TypedValue
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.andsv.parent.databinding.ActivityUsageBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * App usage from the server: which apps the phone used, and for how long, most
 * used first. Times come from the usage events the monitored app reports.
 */
class UsageActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUsageBinding
    private lateinit var store: Store

    private var deviceId: String = ""
    private var serverId: String = "cloudflare"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        serverId = store.currentServerId
        deviceId = intent.getStringExtra("deviceId") ?: ""
        if (deviceId.isEmpty()) {
            finish()
            return
        }
        binding = ActivityUsageBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = getString(R.string.usage_title)
        binding.serverLine.text =
            "${intent.getStringExtra("deviceName") ?: getString(R.string.app_name)} · ${store.currentServer.name}"
        load()
    }

    private fun load() {
        lifecycleScope.launch(Dispatchers.IO) {
            val rows = Api(store.baseUrl, store.tokenFor(serverId))
                .eventsRaw(deviceId, "usage", 500)
            val byApp = mutableMapOf<String, Pair<Long, Long>>()
            for (row in rows) {
                val app = row.optString("app", "").ifEmpty { row.optString("packageName", "") }
                val seconds = when {
                    row.has("durationSec") -> row.optLong("durationSec")
                    row.has("durationMs") -> row.optLong("durationMs") / 1000
                    row.has("seconds") -> row.optLong("seconds")
                    else -> 0L
                }
                val (count, total) = byApp[app] ?: Pair(0L, 0L)
                byApp[app] = Pair(count + 1, total + seconds)
            }
            val sorted = byApp.entries.sortedByDescending { it.value.second }
            withContext(Dispatchers.Main) { render(sorted) }
        }
    }

    private fun render(sorted: List<Map.Entry<String, Pair<Long, Long>>>) {
        val content = binding.content
        content.removeAllViews()
        if (sorted.isEmpty()) {
            content.addView(infoText(getString(R.string.no_usage)))
            return
        }
        for ((app, value) in sorted) {
            val (count, seconds) = value
            val minutes = seconds / 60
            val label = AppLabel.label(app.ifEmpty { null })
            val time = if (seconds > 0) " · ${minutes} min" else ""
            content.addView(infoText("• $label$time · $count reports"))
        }
    }

    private fun infoText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(this@UsageActivity, R.color.muted))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(0, 0, 0, dp(6))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
