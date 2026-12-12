package com.andsv.parent

import android.os.Bundle
import android.util.TypedValue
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
            content.addView(infoText("• ${zone.name} — ${zone.lat}, ${zone.lon} · ${zone.radiusM.toInt()} m"))
        }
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
