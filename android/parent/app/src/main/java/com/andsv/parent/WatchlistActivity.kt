package com.andsv.parent

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.andsv.parent.databinding.ActivityWatchlistBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Watchlist, from the web dashboard: names, numbers and keywords to watch, and
 * everything that matched them. A term matches as a case-insensitive substring,
 * and numbers match on digits only — the same rule the server uses.
 */
class WatchlistActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWatchlistBinding
    private lateinit var store: Store

    private var deviceId: String = ""
    private var serverId: String = "cloudflare"
    private var selectedTerm: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        serverId = store.currentServerId
        deviceId = intent.getStringExtra("deviceId") ?: ""
        if (deviceId.isEmpty()) {
            finish()
            return
        }
        binding = ActivityWatchlistBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = getString(R.string.watchlist_title)
        binding.serverLine.text =
            "${intent.getStringExtra("deviceName") ?: getString(R.string.app_name)} · ${store.currentServer.name}"
        binding.addTerm.setOnClickListener { addTerm() }
        load()
    }

    private fun api() = Api(store.baseUrl, store.tokenFor(serverId))

    private fun load() {
        lifecycleScope.launch(Dispatchers.IO) {
            val terms = api().watchTerms(deviceId)
            val matches = selectedTerm?.let { api().watchMatches(deviceId, it) }
            withContext(Dispatchers.Main) { render(terms, matches) }
        }
    }

    private fun render(terms: List<WatchTerm>, matches: WatchMatches?) {
        val content = binding.content
        content.removeAllViews()
        if (terms.isEmpty()) {
            content.addView(infoText(getString(R.string.no_terms)))
            return
        }
        for (term in terms) {
            content.addView(termRow(term))
        }
        selectedTerm?.let { term ->
            content.addView(sectionTitle(getString(R.string.watch_matches_for, term)))
            val list = matches
            if (list == null || list.groups.isEmpty()) {
                content.addView(infoText(getString(R.string.no_matches)))
            } else {
                content.addView(infoText(getString(R.string.watch_total, list.totalMatches)))
                for (group in list.groups) {
                    content.addView(infoText("• ${group.title} — ${group.count}"))
                    group.firstText?.let { content.addView(infoText("    $it")) }
                }
            }
        }
    }

    private fun termRow(term: WatchTerm): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.card_bg)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val name = TextView(this).apply {
            text = term.term
            setTextColor(ContextCompat.getColor(this@WatchlistActivity, R.color.ink))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val view = Button(this).apply {
            text = getString(R.string.view_matches)
            setOnClickListener {
                selectedTerm = term.term
                load()
            }
        }
        val delete = Button(this).apply {
            text = getString(R.string.delete)
            setOnClickListener {
                lifecycleScope.launch(Dispatchers.IO) {
                    api().deleteWatchTerm(deviceId, term.id)
                    if (selectedTerm == term.term) selectedTerm = null
                    withContext(Dispatchers.Main) { load() }
                }
            }
        }
        row.addView(name)
        row.addView(view)
        row.addView(delete)
        return row
    }

    private fun addTerm() {
        val term = binding.termInput.text?.toString()?.trim().orEmpty()
        if (term.isEmpty()) return
        lifecycleScope.launch(Dispatchers.IO) {
            val saved = api().addWatchTerm(deviceId, term)
            withContext(Dispatchers.Main) {
                if (saved == null) {
                    Toast.makeText(
                        this@WatchlistActivity, R.string.not_available_server, Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    binding.termInput.setText("")
                    load()
                }
            }
        }
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(this@WatchlistActivity, R.color.ink))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun infoText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(this@WatchlistActivity, R.color.muted))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(0, 0, 0, dp(6))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
