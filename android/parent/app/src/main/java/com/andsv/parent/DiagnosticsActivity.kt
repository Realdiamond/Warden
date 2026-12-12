package com.andsv.parent

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.andsv.parent.databinding.ActivityDiagnosticsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Diagnostics on its own page — not a text dump in the Menu. What the phone
 * and the server report for this device: device id, when it was paired, when
 * it was last seen (in human time), the app version, and how much is saved on
 * this phone. The filter box narrows the lines shown, so one line is easy to
 * find. Capture settings and blocked apps live on their own page too — see
 * [CaptureSettingsActivity].
 */
class DiagnosticsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDiagnosticsBinding
    private lateinit var store: Store
    private lateinit var db: LocalDb

    private var deviceId: String = ""
    private var deviceName: String = ""
    private var serverId: String = "cloudflare"
    private var lines: List<Pair<String, String>> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        db = LocalDb(this)
        serverId = store.currentServerId
        deviceId = intent.getStringExtra("deviceId") ?: ""
        deviceName = intent.getStringExtra("deviceName") ?: getString(R.string.app_name)
        if (deviceId.isEmpty()) {
            finish()
            return
        }
        binding = ActivityDiagnosticsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = getString(R.string.diagnostics_title)
        binding.serverLine.text = "$deviceName · ${store.currentServer.name}"
        binding.menuButton.setOnClickListener { finish() }
        binding.filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = render()
        })
        load()
    }

    override fun onDestroy() {
        db.close()
        super.onDestroy()
    }

    private fun load() {
        lifecycleScope.launch(Dispatchers.IO) {
            val detail = Api(store.baseUrl, store.tokenFor(serverId)).deviceDetail(deviceId)
            val chats = db.countEvents(serverId, deviceId, "message", "chat")
            val alerts = db.countEvents(serverId, deviceId, "message", "notification")
            val mb = db.storedBytes(this@DiagnosticsActivity) / 1_048_576.0
            val chatState = db.getSyncState(serverId, deviceId, "message", "chat")
            val alertState = db.getSyncState(serverId, deviceId, "message", "notification")
            val built = mutableListOf<Pair<String, String>>()
            built.add(getString(R.string.diag_device) to (detail?.id ?: deviceId))
            built.add(
                getString(R.string.diag_paired) to detail?.pairedAt?.let {
                    TimeFormat.formatDayTime(it)
                }.orEmpty(),
            )
            built.add(
                getString(R.string.diag_last_seen) to detail?.lastSeenAt?.let {
                    TimeFormat.formatDayTime(it)
                }.orEmpty(),
            )
            built.add(getString(R.string.diag_app_version) to appVersion())
            built.add(getString(R.string.diag_server) to store.currentServer.name)
            built.add(
                getString(R.string.diag_saved_chats) to
                    getString(R.string.saved_on_phone, chats, mb),
            )
            built.add(getString(R.string.diag_saved_alerts) to alerts.toString())
            built.add(
                getString(R.string.diag_chat_load) to if (chatState?.done == true) {
                    getString(R.string.diag_done)
                } else {
                    getString(R.string.diag_not_done)
                },
            )
            built.add(
                getString(R.string.diag_alert_load) to if (alertState?.done == true) {
                    getString(R.string.diag_done)
                } else {
                    getString(R.string.diag_not_done)
                },
            )
            withContext(Dispatchers.Main) {
                lines = built
                render()
            }
        }
    }

    private fun render() {
        val query = binding.filter.text?.toString()?.trim()?.lowercase().orEmpty()
        val content = binding.content
        content.removeAllViews()
        val shown = if (query.isEmpty()) lines else lines.filter { (k, v) ->
            k.lowercase().contains(query) || v.lowercase().contains(query)
        }
        if (shown.isEmpty()) {
            content.addView(infoText(getString(R.string.no_matches)))
            return
        }
        for ((key, value) in shown) {
            content.addView(lineRow(key, value))
        }
    }

    private fun lineRow(key: String, value: String): TextView = TextView(this).apply {
        text = "$key: $value"
        setTextColor(ContextCompat.getColor(this@DiagnosticsActivity, R.color.ink_dim))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setPadding(0, 0, 0, dp(10))
    }

    private fun infoText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(this@DiagnosticsActivity, R.color.muted))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(0, 0, 0, dp(6))
    }

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
