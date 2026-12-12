package com.andsv.parent

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.andsv.parent.databinding.ActivityDeviceBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Today tab for one device: what happened today, at a glance — messages and alerts
 * saved on this phone today, calls from the server today, the latest activity, and
 * the latest location. The other tabs (Chats, Alerts, Calls, Location) live in the
 * bottom bar, the same sections as the web dashboard's device tabs.
 */
class DeviceActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDeviceBinding
    private lateinit var store: Store
    private lateinit var db: LocalDb
    private var latest: LocationEvent? = null
    private var deviceId: String = ""
    private var deviceName: String = ""
    private var serverId: String = "cloudflare"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        db = LocalDb(this)
        serverId = store.currentServerId
        binding = ActivityDeviceBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val deviceId = intent.getStringExtra("deviceId")
        if (deviceId == null) {
            finish()
            return
        }
        this.deviceId = deviceId
        deviceName = intent.getStringExtra("deviceName") ?: getString(R.string.app_name)
        binding.title.text = deviceName
        binding.serverLine.text = store.currentServer.name
        binding.openChats.setOnClickListener {
            val intent = Intent(this, ChatsActivity::class.java)
            intent.putExtra("deviceId", this.deviceId)
            intent.putExtra("deviceName", deviceName)
            startActivity(intent)
        }
        binding.openWeb.setOnClickListener {
            startActivity(Intent(this, MainWebActivity::class.java))
        }
        binding.openMap.isEnabled = false
        binding.openMap.setOnClickListener {
            latest?.let {
                val uri = Uri.parse("geo:${it.lat},${it.lon}?q=${it.lat},${it.lon}")
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            }
        }
        DeviceNav.bindMenuButton(binding.menuButton, this, deviceId, deviceName)
        DeviceNav.bind(binding.bottomNav.root, this, DeviceNav.Tab.TODAY, deviceId, deviceName)
        load(deviceId)
    }

    override fun onDestroy() {
        db.close()
        super.onDestroy()
    }

    private fun load(deviceId: String) {
        val token = store.token ?: return
        binding.status.text = getString(R.string.loading)
        lifecycleScope.launch {
            val api = Api(store.baseUrl, token)
            val events = api.locationEvents(deviceId, 200)
            val msgs = api.messages(deviceId, 100)
            val calls = api.calls(deviceId, 100)

            val todayStart = DateTimeFormatter.ISO_INSTANT.format(
                LocalDate.now(ZoneId.systemDefault()).atStartOfDay(ZoneId.systemDefault()).toInstant(),
            )
            val chatsToday: Long
            val alertsToday: Long
            val savedChats: Long
            val savedAlerts: Long
            val savedMb: Double
            withContext(Dispatchers.IO) {
                chatsToday = db.countSince(serverId, deviceId, "message", "chat", todayStart)
                alertsToday = db.countSince(serverId, deviceId, "message", "notification", todayStart)
                savedChats = db.countEvents(serverId, deviceId, "message", "chat")
                savedAlerts = db.countEvents(serverId, deviceId, "message", "notification")
                savedMb = db.storedBytes(this@DeviceActivity) / 1_048_576.0
            }
            val callsToday = calls.count { it.capturedAt >= todayStart }

            binding.status.text = ""
            binding.chatsToday.text = chatsToday.toString()
            binding.alertsToday.text = alertsToday.toString()
            binding.callsToday.text = callsToday.toString()
            binding.savedValue.text = getString(
                R.string.saved_today_value, savedChats + savedAlerts, savedMb,
            )

            val latestMsg = msgs.firstOrNull()
            val latestCall = calls.firstOrNull()
            binding.latest.text = when {
                latestMsg == null && latestCall == null -> getString(R.string.no_activity_yet)
                else -> listOfNotNull(
                    latestMsg?.let {
                        "${it.sender ?: "Unknown"} · ${appLabel(it.app)}\n${it.text}"
                    },
                    latestCall?.let {
                        "${getString(R.string.latest_call)}: ${it.number ?: "Unknown"} · ${it.durationSec}s"
                    },
                ).joinToString("\n\n")
            }

            latest = events.firstOrNull()
            val first = events.firstOrNull()
            if (first == null) {
                binding.latestLocation.text = getString(R.string.no_location)
                binding.openMap.isEnabled = false
            } else {
                val place = first.place?.takeIf { it.isNotBlank() }
                binding.latestLocation.text = if (place != null) {
                    "$place · ${TimeFormat.formatDayTime(first.capturedAt)}"
                } else {
                    getString(R.string.latest_fmt, first.lat, first.lon, TimeFormat.formatDayTime(first.capturedAt))
                }
                binding.openMap.isEnabled = true
            }
        }
    }

    private fun appLabel(pkg: String): String = AppLabel.label(pkg)
}
