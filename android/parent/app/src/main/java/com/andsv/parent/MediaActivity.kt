package com.andsv.parent

import android.os.Bundle
import android.util.TypedValue
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.andsv.parent.databinding.ActivityMediaBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Media captured on the phone — photos, voice notes, call recordings — newest
 * first, from the server. Files themselves are opened in the web dashboard,
 * which serves them from the server's media store.
 */
class MediaActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMediaBinding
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
        binding = ActivityMediaBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = getString(R.string.media_title)
        binding.serverLine.text =
            "${intent.getStringExtra("deviceName") ?: getString(R.string.app_name)} · ${store.currentServer.name}"
        load()
    }

    private fun load() {
        lifecycleScope.launch(Dispatchers.IO) {
            val items = Api(store.baseUrl, store.tokenFor(serverId))
                .eventsRaw(deviceId, "media", 500)
            withContext(Dispatchers.Main) { render(items) }
        }
    }

    private fun render(items: List<org.json.JSONObject>) {
        val content = binding.content
        content.removeAllViews()
        if (items.isEmpty()) {
            content.addView(infoText(getString(R.string.no_media)))
            content.addView(infoText(getString(R.string.media_note)))
            return
        }
        for (item in items) {
            val name = item.optString("fileName", "")
                .ifEmpty { item.optString("name", "") }
                .ifEmpty { item.optString("filename", "") }
                .ifEmpty { item.optString("eventId", "") }
            val kind = item.optString("mimeType", "")
                .ifEmpty { item.optString("type", "") }
            val at = item.optString("capturedAt", "")
            content.addView(infoText("• $name${if (kind.isNotEmpty()) " · $kind" else ""} · $at"))
        }
        content.addView(infoText(getString(R.string.media_note)))
    }

    private fun infoText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(this@MediaActivity, R.color.muted))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(0, 0, 0, dp(6))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
