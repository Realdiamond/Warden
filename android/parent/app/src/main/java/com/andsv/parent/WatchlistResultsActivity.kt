package com.andsv.parent

import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.andsv.parent.databinding.ActivityWatchlistResultsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One watchlist search on its own page, like the web dashboard: tap a term
 * (or "All matches") in the Watchlist and this page shows what matched it —
 * the text, where it was found (chat, alert or call), which app and
 * conversation, and when.
 *
 * The search runs against the server's database, not just the copy saved on
 * this phone, and the result is saved on the phone: opening the page shows
 * the saved copy at once, then a fresh server search replaces it, so the
 * list updates itself for the latest every time it is opened.
 */
class WatchlistResultsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWatchlistResultsBinding
    private lateinit var store: Store
    private lateinit var db: LocalDb

    private var deviceId: String = ""
    private var deviceName: String = ""
    private var serverId: String = "cloudflare"
    private var term: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        db = LocalDb(this)
        serverId = store.currentServerId
        deviceId = intent.getStringExtra("deviceId") ?: ""
        deviceName = intent.getStringExtra("deviceName") ?: getString(R.string.app_name)
        term = intent.getStringExtra("term")?.takeIf { it.isNotBlank() }
        if (deviceId.isEmpty()) {
            finish()
            return
        }
        binding = ActivityWatchlistResultsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = term ?: getString(R.string.watch_all)
        binding.serverLine.text = "$deviceName · ${store.currentServer.name}"
        binding.menuButton.setOnClickListener { finish() }
        load()
    }

    override fun onDestroy() {
        db.close()
        super.onDestroy()
    }

    private fun cacheKey(): String = term ?: ""

    private fun load() {
        val api = Api(store.baseUrl, store.tokenFor(serverId))
        // Saved copy first, so the page is never empty while the server is asked.
        lifecycleScope.launch(Dispatchers.IO) {
            val saved = db.getWatchResults(serverId, deviceId, cacheKey())
            val savedAt = db.watchResultsFetchedAt(serverId, deviceId, cacheKey())
            withContext(Dispatchers.Main) {
                if (saved != null) {
                    render(api.parseWatchMatches(saved))
                    binding.status.text = savedAt?.let {
                        getString(R.string.watch_saved_at, TimeFormat.formatDayTime(
                            java.time.Instant.ofEpochMilli(it).toString(),
                        ))
                    }.orEmpty()
                } else {
                    binding.status.text = getString(R.string.loading)
                }
            }
            // Fresh search against the server's database, then save it on the phone.
            val raw = api.watchMatchesRaw(deviceId, term)
            withContext(Dispatchers.Main) {
                if (raw == null) {
                    if (saved == null) binding.status.text = getString(R.string.not_available_server)
                    return@withContext
                }
                db.putWatchResults(serverId, deviceId, cacheKey(), raw)
                render(api.parseWatchMatches(raw))
                binding.status.text = getString(R.string.watch_updated)
            }
        }
    }

    private fun render(matches: WatchMatches) {
        val content = binding.content
        content.removeAllViews()
        if (matches.groups.isEmpty()) {
            content.addView(infoText(getString(R.string.no_matches)))
            return
        }
        content.addView(infoText(getString(R.string.watch_total, matches.totalMatches)))
        for (group in matches.groups) {
            content.addView(sectionTitle("${group.title} · ${group.count}"))
            for (match in group.matches) {
                content.addView(matchRow(group, match))
            }
        }
    }

    /** One match: its text, where it was found, and when — tap a chat match
     * to open that conversation. */
    private fun matchRow(group: WatchGroup, match: WatchMatch): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.card_bg)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val where = when (match.kind) {
            "call" -> getString(R.string.watch_where_call)
            else -> if (match.source == "notification") {
                getString(R.string.watch_where_alert)
            } else {
                getString(R.string.watch_where_chat)
            }
        }
        val text = TextView(this).apply {
            this.text = match.text?.takeIf { it.isNotBlank() }
                ?: match.number?.takeIf { it.isNotBlank() }
                ?: match.name?.takeIf { it.isNotBlank() }
                ?: getString(R.string.watch_no_text)
            setTextColor(ContextCompat.getColor(this@WatchlistResultsActivity, R.color.ink))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        val meta = TextView(this).apply {
            val app = AppLabel.label(match.app ?: group.app)
            this.text = "$where · $app · ${TimeFormat.formatDayTime(match.capturedAt)}"
            setTextColor(ContextCompat.getColor(this@WatchlistResultsActivity, R.color.faint))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, 0)
        }
        row.addView(text)
        row.addView(meta)
        if (match.kind == "message" && match.source != "notification") {
            row.setOnClickListener {
                val intent = Intent(this, ThreadActivity::class.java)
                intent.putExtra("deviceId", deviceId)
                intent.putExtra("deviceName", deviceName)
                intent.putExtra("app", match.app ?: group.app)
                intent.putExtra("conversation", group.title)
                startActivity(intent)
            }
        }
        return row
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(this@WatchlistResultsActivity, R.color.ink))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun infoText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(this@WatchlistResultsActivity, R.color.muted))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(0, 0, 0, dp(6))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
