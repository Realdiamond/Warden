package com.andsv.parent

import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.andsv.parent.databinding.ActivityCaptureSettingsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Capture settings and blocked apps on their own page: view what the phone
 * is set to capture, change it, and save it — the server merges the change
 * over the stored settings, so a setting the parent does not touch keeps its
 * current value. Blocked apps are toggled per app, with real names.
 */
class CaptureSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCaptureSettingsBinding
    private lateinit var store: Store

    private var deviceId: String = ""
    private var deviceName: String = ""
    private var serverId: String = "cloudflare"

    private val switches = mutableMapOf<String, Switch>()
    private lateinit var maxMbInput: EditText
    private val blockedSwitches = mutableMapOf<String, Switch>()
    private var blockedApps: List<String> = emptyList()

    /** (stored key, label) for every capture setting the server understands. */
    private val settings = listOf(
        "mediaWifiOnly" to "Media on Wi-Fi only",
        "capturePhotos" to "Capture photos",
        "captureVoice" to "Capture voice notes",
        "captureCalls" to "Capture call recordings",
        "captureDocuments" to "Capture documents",
        "limitMediaSize" to "Limit media size",
    )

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
        binding = ActivityCaptureSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = getString(R.string.capture_title)
        binding.serverLine.text = "$deviceName · ${store.currentServer.name}"
        binding.menuButton.setOnClickListener { finish() }
        binding.save.setOnClickListener { save() }
        load()
    }

    private fun load() {
        binding.status.text = getString(R.string.loading)
        lifecycleScope.launch(Dispatchers.IO) {
            val detail = Api(store.baseUrl, store.tokenFor(serverId)).deviceDetail(deviceId)
            withContext(Dispatchers.Main) {
                if (detail == null) {
                    binding.status.text = getString(R.string.not_available_server)
                    return@withContext
                }
                blockedApps = detail.blockedApps
                render(detail)
                binding.status.text = ""
            }
        }
    }

    private fun render(detail: DeviceDetail) {
        val content = binding.content
        content.removeAllViews()
        content.addView(sectionTitle(getString(R.string.capture_section)))
        for ((key, label) in settings) {
            val on = detail.captureSettings[key]?.toBooleanStrictOrNull() ?: true
            val row = rowSwitch(label, on)
            switches[key] = row
            content.addView(row)
        }
        val maxMb = detail.captureSettings["maxMediaMb"]?.toIntOrNull() ?: 100
        maxMbInput = EditText(this).apply {
            setText(maxMb.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(ContextCompat.getColor(this@CaptureSettingsActivity, R.color.ink))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setBackgroundResource(R.drawable.bg_input)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        content.addView(sectionTitle(getString(R.string.capture_max_mb)))
        content.addView(maxMbInput)
        content.addView(sectionTitle(getString(R.string.menu_blocked)))
        for ((pkg, label) in AppLabel.KNOWN_APPS) {
            val row = rowSwitch(label, blockedApps.contains(pkg))
            blockedSwitches[pkg] = row
            content.addView(row)
        }
    }

    private fun rowSwitch(label: String, on: Boolean): Switch = Switch(this).apply {
        text = label
        isChecked = on
        setTextColor(ContextCompat.getColor(this@CaptureSettingsActivity, R.color.ink))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setPadding(0, dp(8), 0, dp(8))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    private fun save() {
        val values = mutableMapOf<String, Any>()
        for ((key, row) in switches) values[key] = row.isChecked
        maxMbInput.text?.toString()?.toIntOrNull()?.let { values["maxMediaMb"] = it }
        val blocked = blockedSwitches.filter { it.value.isChecked }.keys.toList()
        binding.status.text = getString(R.string.loading)
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = Api(store.baseUrl, store.tokenFor(serverId))
                .updateRules(deviceId, blockedApps = blocked, captureSettings = values)
            withContext(Dispatchers.Main) {
                if (ok) {
                    binding.status.text = getString(R.string.settings_saved)
                    Toast.makeText(
                        this@CaptureSettingsActivity, R.string.settings_saved, Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    binding.status.text = getString(R.string.command_failed)
                }
            }
        }
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(this@CaptureSettingsActivity, R.color.ink))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
