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
import com.andsv.parent.databinding.ActivityGeofencesBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Safe zones (geofences), from the web dashboard: named places with a radius.
 * The phone reports entering and leaving them. Adding a zone centres it on the
 * device's latest location, with a 200 m radius.
 */
class GeofencesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGeofencesBinding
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
        binding = ActivityGeofencesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = getString(R.string.geofences_title)
        binding.serverLine.text =
            "${intent.getStringExtra("deviceName") ?: getString(R.string.app_name)} · ${store.currentServer.name}"
        DeviceNav.bindMenuButton(
            binding.menuButton, this, deviceId,
            intent.getStringExtra("deviceName") ?: "",
        )
        binding.addZone.setOnClickListener { addZone() }
        load()
    }

    private fun api() = Api(store.baseUrl, store.tokenFor(serverId))

    private fun load() {
        lifecycleScope.launch(Dispatchers.IO) {
            val zones = api().geofences(deviceId)
            withContext(Dispatchers.Main) { render(zones) }
        }
    }

    private fun render(zones: List<GeofenceZone>) {
        val content = binding.content
        content.removeAllViews()
        if (zones.isEmpty()) {
            content.addView(infoText(getString(R.string.no_zones)))
            return
        }
        for (zone in zones) {
            content.addView(zoneRow(zone))
        }
    }

    /** One zone: its name, radius, place and when it was made — with a delete
     * button, so a zone can be removed from here instead of only from the web. */
    private fun zoneRow(zone: GeofenceZone): LinearLayout {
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
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val name = TextView(this).apply {
            this.text = zone.name
            setTextColor(ContextCompat.getColor(this@GeofencesActivity, R.color.ink))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val meta = TextView(this).apply {
            val whenText = zone.createdAt?.let { TimeFormat.formatDayTime(it) }.orEmpty()
            this.text = "${zone.radiusM.toInt()} m · ${"%.5f".format(zone.lat)}, ${"%.5f".format(zone.lon)}" +
                if (whenText.isNotEmpty()) " · $whenText" else ""
            setTextColor(ContextCompat.getColor(this@GeofencesActivity, R.color.faint))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        text.addView(name)
        text.addView(meta)
        val delete = Button(this).apply {
            this.text = getString(R.string.delete)
            setOnClickListener {
                lifecycleScope.launch(Dispatchers.IO) {
                    api().deleteGeofence(deviceId, zone.id)
                    withContext(Dispatchers.Main) { load() }
                }
            }
        }
        row.addView(text)
        row.addView(delete)
        return row
    }

    private fun addZone() {
        val name = binding.zoneName.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) return
        lifecycleScope.launch(Dispatchers.IO) {
            val latest = api().locationEvents(deviceId, 1).firstOrNull()
            if (latest == null) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@GeofencesActivity, R.string.no_location, Toast.LENGTH_SHORT,
                    ).show()
                }
                return@launch
            }
            val saved = api().addGeofence(deviceId, name, latest.lat, latest.lon, 200.0)
            withContext(Dispatchers.Main) {
                if (saved == null) {
                    Toast.makeText(
                        this@GeofencesActivity, R.string.not_available_server, Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    binding.zoneName.setText("")
                    load()
                }
            }
        }
    }

    private fun infoText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(this@GeofencesActivity, R.color.muted))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(0, 0, 0, dp(6))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
