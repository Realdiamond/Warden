package com.andsv.parent

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.andsv.parent.databinding.ActivityCallsBinding
import kotlinx.coroutines.launch

/**
 * Calls tab: every call on this device, newest first, straight from the server —
 * number, direction, how long it lasted, and when. Calls are not saved on the phone
 * like chats and alerts are; this tab always reads the latest from the server.
 */
class CallsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCallsBinding
    private lateinit var store: Store

    private var deviceId: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        binding = ActivityCallsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        deviceId = intent.getStringExtra("deviceId") ?: ""
        if (deviceId.isEmpty()) {
            finish()
            return
        }
        binding.title.text = getString(R.string.calls_title)
        binding.serverLine.text =
            "${intent.getStringExtra("deviceName") ?: getString(R.string.app_name)} · ${store.currentServer.name}"
        DeviceNav.bind(
            binding.bottomNav.root, this, DeviceNav.Tab.CALLS,
            deviceId, intent.getStringExtra("deviceName") ?: "",
        )
        load()
    }

    private fun load() {
        val token = store.token ?: return
        binding.status.text = getString(R.string.loading)
        lifecycleScope.launch {
            val calls = Api(store.baseUrl, token).calls(deviceId, 200)
            binding.list.removeAllViews()
            if (calls.isEmpty()) {
                binding.status.text = getString(R.string.no_calls)
                return@launch
            }
            val totalMin = calls.sumOf { it.durationSec } / 60
            val incoming = calls.count { it.direction == "in" }
            val outgoing = calls.count { it.direction == "out" }
            binding.status.text = getString(
                R.string.calls_summary, calls.size, incoming, outgoing, totalMin,
            )
            for (call in calls) binding.list.addView(callRow(call))
        }
    }

    /** One call row: direction pill, number, duration and time, on a card. */
    private fun callRow(call: CallItem): View {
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
        val direction = when (call.direction) {
            "in" -> getString(R.string.incoming)
            "out" -> getString(R.string.outgoing)
            else -> call.direction
        }
        val pill = TextView(this).apply {
            text = direction
            val colorRes = if (call.direction == "in") R.color.ok else R.color.brand
            setTextColor(ContextCompat.getColor(this@CallsActivity, colorRes))
            setBackgroundResource(
                if (call.direction == "in") R.drawable.bg_pill_ok else R.drawable.chip_unselected,
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(12) }
        }
        val numberView = TextView(this).apply {
            text = call.number ?: getString(R.string.unnamed)
            setTextColor(ContextCompat.getColor(this@CallsActivity, R.color.ink))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val metaView = TextView(this).apply {
            text = "${formatDuration(call.durationSec)} · ${call.capturedAt}"
            setTextColor(ContextCompat.getColor(this@CallsActivity, R.color.faint))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        textCol.addView(numberView)
        textCol.addView(metaView)
        row.addView(pill)
        row.addView(textCol)
        return row
    }

    private fun formatDuration(seconds: Long): String {
        val min = seconds / 60
        val sec = seconds % 60
        return if (min > 0) "%d:%02d".format(min, sec) else "${sec}s"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
