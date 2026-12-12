package com.andsv.parent

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.andsv.parent.databinding.ActivityLocationBinding
import kotlinx.coroutines.launch

/**
 * Location tab: where this device has been, newest first, straight from the server —
 * the latest spot on its own card with an "Open in map" button, then the history
 * below it. Locations are not saved on the phone like chats and alerts are.
 */
class LocationActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLocationBinding
    private lateinit var store: Store

    private var deviceId: String = ""
    private var latest: LocationEvent? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        binding = ActivityLocationBinding.inflate(layoutInflater)
        setContentView(binding.root)
        deviceId = intent.getStringExtra("deviceId") ?: ""
        if (deviceId.isEmpty()) {
            finish()
            return
        }
        binding.title.text = getString(R.string.location_title)
        binding.serverLine.text =
            "${intent.getStringExtra("deviceName") ?: getString(R.string.app_name)} · ${store.currentServer.name}"
        binding.openMap.isEnabled = false
        binding.openMap.setOnClickListener {
            latest?.let {
                val uri = Uri.parse("geo:${it.lat},${it.lon}?q=${it.lat},${it.lon}")
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            }
        }
        DeviceNav.bind(
            binding.bottomNav.root, this, DeviceNav.Tab.LOCATION,
            deviceId, intent.getStringExtra("deviceName") ?: "",
        )
        load()
    }

    private fun load() {
        val token = store.token ?: return
        binding.status.text = getString(R.string.loading)
        lifecycleScope.launch {
            val events = Api(store.baseUrl, token).locationEvents(deviceId, 200)
            binding.history.removeAllViews()
            latest = events.firstOrNull()
            val first = events.firstOrNull()
            if (first == null) {
                binding.status.text = getString(R.string.no_locations)
                binding.latest.text = getString(R.string.no_location)
                binding.openMap.isEnabled = false
                return@launch
            }
            binding.status.text = getString(R.string.locations_count, events.size)
            binding.latest.text =
                getString(R.string.latest_fmt, first.lat, first.lon, first.capturedAt)
            binding.openMap.isEnabled = true
            for (event in events.drop(1)) binding.history.addView(locationRow(event))
        }
    }

    /** One history row: a dot on the timeline, when, and where. */
    private fun locationRow(event: LocationEvent): View {
        val pad = dp(16)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundResource(R.drawable.card_bg)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(0, 0, 0, dp(12)) }
        }
        val dot = View(this).apply {
            setBackgroundResource(R.drawable.avatar_circle)
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                marginEnd = dp(12)
            }
        }
        val whenView = TextView(this).apply {
            text = event.capturedAt
            setTextColor(ContextCompat.getColor(this@LocationActivity, R.color.ink))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val whereView = TextView(this).apply {
            text = "%.5f, %.5f".format(event.lat, event.lon)
            setTextColor(ContextCompat.getColor(this@LocationActivity, R.color.faint))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        row.addView(dot)
        row.addView(whenView)
        row.addView(whereView)
        return row
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
