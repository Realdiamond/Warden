package com.andsv.child

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.andsv.child.databinding.ActivityPairingBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * Launcher screen. Shows what the app does (openly), takes the pairing code and an explicit
 * consent tick, pairs with the API, then starts the monitoring service.
 */
class PairingActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPairingBinding
    private lateinit var store: Store

    private val foregroundPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { requestBackgroundLocationIfNeeded() }

    private val backgroundPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { startMonitoring() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        binding = ActivityPairingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        showLastCrashIfAny()
        binding.errorLogButton.setOnClickListener { showErrorLog() }
        binding.exportQueueButton.setOnClickListener { exportQueue() }
        // The main server comes from the owner-signed list and cannot be edited
        // on this phone; the field only shows where pairing will connect.
        binding.baseUrl.setText(store.mainDestination().baseUrl)
        binding.baseUrl.isEnabled = false
        renderDestinations()
        binding.pairButton.setOnClickListener { attemptPair() }

        if (store.isPaired) {
            binding.pairCode.isEnabled = false
            binding.consentCheckbox.isEnabled = false
            binding.pairButton.isEnabled = false
            setStatus(getString(R.string.already_paired), StatusTone.OK)
        }
        if (store.hasAnyPairedDestination) {
            ensureLocationPermissions()
        }
    }

    override fun onResume() {
        super.onResume()
        renderDestinations()
        updatePermissionButtons()
        reportStatus()
    }

    /** Push the current permission states so the dashboard's setup checklist updates right away. */
    private fun reportStatus() {
        if (!store.hasAnyPairedDestination) return
        lifecycleScope.launch {
            try {
                val statusJson = Permissions.asJson(this@PairingActivity)
                val at = Instant.now().toString()
                for (destination in store.destinations()) {
                    val destToken = destination.deviceToken ?: continue
                    if (!store.isCurrentDestination(destination)) continue
                    try {
                        Api(destination.baseUrl).postStatus(destToken, statusJson, BuildConfig.VERSION_NAME, at)
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                // non-critical
            }
        }
    }

    private fun updatePermissionButtons() {
        val paired = store.hasAnyPairedDestination

        if (paired && !UsageReporter.hasUsageAccess(this)) {
            binding.usageAccessButton.visibility = View.VISIBLE
            binding.usageAccessButton.setOnClickListener {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        } else {
            binding.usageAccessButton.visibility = View.GONE
        }

        if (paired && !hasNotificationAccess()) {
            binding.notifAccessButton.visibility = View.VISIBLE
            binding.notifAccessButton.setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        } else {
            binding.notifAccessButton.visibility = View.GONE
        }

        if (paired && !hasAccessibilityAccess()) {
            binding.accessibilityButton.visibility = View.VISIBLE
            binding.accessibilityButton.setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        } else {
            binding.accessibilityButton.visibility = View.GONE
        }

        // All-files access, so WhatsApp media hidden from the gallery can still be collected.
        if (paired && !Permissions.allFilesAccess(this)) {
            binding.allFilesButton.visibility = View.VISIBLE
            binding.allFilesButton.setOnClickListener { openAllFilesAccess() }
        } else {
            binding.allFilesButton.visibility = View.GONE
        }

        if (paired) {
            binding.screenShareButton.visibility = View.VISIBLE
            binding.screenShareButton.setOnClickListener {
                startActivity(Intent(this, ProjectionActivity::class.java))
            }
        } else {
            binding.screenShareButton.visibility = View.GONE
        }

        // Export the waiting-message queues to Downloads (copy only — uploading keeps going).
        binding.exportQueueButton.visibility = if (paired) View.VISIBLE else View.GONE

        val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(this, AndsvAdminReceiver::class.java)
        if (paired && !dpm.isAdminActive(admin)) {
            binding.adminButton.visibility = View.VISIBLE
            binding.adminButton.setOnClickListener {
                val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                    .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                    .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, getString(R.string.admin_explanation))
                startActivity(intent)
            }
        } else {
            binding.adminButton.visibility = View.GONE
        }

        // Battery: ask the OS to stop pausing Andsv in the background (Samsung is aggressive here,
        // which is what stops the chat reader and notification listener from running).
        if (paired && !Permissions.batteryUnrestricted(this)) {
            binding.batteryButton.visibility = View.VISIBLE
            binding.batteryButton.setOnClickListener {
                try {
                    val intent = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:$packageName"),
                    )
                    startActivity(intent)
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        } else {
            binding.batteryButton.visibility = View.GONE
        }

        // Hide / show the launcher icon — always available (independent of pairing).
        binding.hideIconButton.setText(if (store.iconHidden) R.string.show_icon else R.string.hide_icon)
        binding.hideIconButton.setOnClickListener {
            if (store.iconHidden) {
                setIconHidden(false)
                Toast.makeText(this, R.string.icon_shown, Toast.LENGTH_LONG).show()
                updatePermissionButtons()
            } else {
                AlertDialog.Builder(this)
                    .setTitle(R.string.hide_icon_title)
                    .setMessage(R.string.hide_icon_message)
                    .setPositiveButton(R.string.confirm) { _, _ ->
                        setIconHidden(true)
                        Toast.makeText(this, R.string.icon_hidden, Toast.LENGTH_LONG).show()
                        updatePermissionButtons()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    /** Enable/disable the launcher activity. Disabling removes the icon from the app drawer (One UI
     *  applies it after a reboot or lock/unlock). */
    private fun setIconHidden(hidden: Boolean) {
        val launcher = ComponentName(this, LauncherActivity::class.java)
        val state = if (hidden) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        packageManager.setComponentEnabledSetting(launcher, state, PackageManager.DONT_KILL_APP)
        store.iconHidden = hidden
    }

    private fun hasNotificationAccess(): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    private fun hasAccessibilityAccess(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        return enabled.split(":").any { it.startsWith("$packageName/") }
    }

    /**
     * Read-only view of the owner-signed server list with paired/queue status.
     * Servers cannot be added, removed, or redirected from this phone; the list
     * updates itself from the owner's signed updates.
     */
    private fun renderDestinations() {
        val list = binding.destinationsList
        list.removeAllViews()
        for (destination in store.destinations()) {
            val queued = try {
                Outbox.getFor(this, destination).count()
            } catch (_: Exception) {
                0
            }
            val role = getString(
                if (destination.isMain) R.string.destination_role_main else R.string.destination_role_mirror,
            )
            val state = getString(
                if (destination.isPaired) R.string.destination_connected else R.string.destination_not_connected,
            )
            val label = android.widget.TextView(this).apply {
                text = getString(R.string.destination_status, destination.name, role, state, queued)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            list.addView(label)
        }
    }

    private fun attemptPair() {
        if (!binding.consentCheckbox.isChecked) {
            Toast.makeText(this, R.string.must_consent, Toast.LENGTH_LONG).show()
            return
        }
        val code = binding.pairCode.text.toString().trim()
        if (code.isEmpty()) {
            Toast.makeText(this, R.string.enter_code, Toast.LENGTH_SHORT).show()
            return
        }
        // A pairing code is issued by one server, but the phone cannot tell
        // which one from the code alone. Try the main server first, then each
        // other signed destination, and pair with whichever accepts the code.
        // Once any server is paired, auto-enrollment covers the rest.
        val consentAt = Instant.now().toString()

        binding.pairButton.isEnabled = false
        setStatus(getString(R.string.pairing), StatusTone.NEUTRAL)

        lifecycleScope.launch {
            val deviceName = Build.MODEL ?: "Android device"
            val destinations = store.destinations().sortedByDescending { it.isMain }
            var lastError = "invalid_pair_code"
            var paired = false
            for (destination in destinations) {
                if (destination.isPaired) continue
                when (val result = Api(destination.baseUrl).pair(code, deviceName, BuildConfig.VERSION_NAME, consentAt)) {
                    is PairResult.Success -> {
                        store.updateDestinationCredentials(destination.id, result.deviceId, result.deviceToken)
                        store.consentAcceptedAt = consentAt
                        paired = true
                        break
                    }
                    is PairResult.Failure -> lastError = result.error
                }
            }
            if (paired) {
                setStatus(getString(R.string.paired_ok), StatusTone.OK)
                renderDestinations()
                // Enroll the other servers right away instead of waiting for the service loop.
                ServerListSync.refresh(this@PairingActivity, forceFetch = true)
                renderDestinations()
                ensureLocationPermissions()
            } else {
                binding.pairButton.isEnabled = true
                setStatus(getString(R.string.pair_failed, lastError), StatusTone.DANGER)
            }
        }
    }

    /** Auto-show the last crash once, right after it happened. */
    private fun showLastCrashIfAny() {
        val trace = store.lastCrash ?: return
        if (store.crashSeen) return
        store.crashSeen = true
        showCrashDialog(trace)
    }

    /**
     * Copy every server queue to Downloads (e.g. andsv-outbox-cloudflare-2026-12-12.db) so the
     * waiting messages can be read from the phone later. Copy only: nothing is deleted or
     * cleared, and uploading keeps going exactly as before.
     */
    private fun exportQueue() {
        binding.exportQueueButton.isEnabled = false
        setStatus(getString(R.string.export_queue_running), StatusTone.NEUTRAL)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val results = OutboxExport.exportAll(this@PairingActivity)
                val saved = results.joinToString(", ") { "${it.fileName} (${it.events} events)" }
                withContext(Dispatchers.Main) {
                    setStatus(getString(R.string.export_queue_done, saved), StatusTone.OK)
                    Toast.makeText(
                        this@PairingActivity,
                        getString(R.string.export_queue_done, saved),
                        Toast.LENGTH_LONG,
                    ).show()
                    Diag.log(this@PairingActivity, "export", "saved $saved")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    setStatus(getString(R.string.export_queue_failed, e.message ?: "unknown"), StatusTone.DANGER)
                }
            } finally {
                withContext(Dispatchers.Main) { binding.exportQueueButton.isEnabled = true }
            }
        }
    }

    /** The "View last error log" button — show the last saved crash, or say there is none. */
    private fun showErrorLog() {
        val diag = store.diagLog
        val trace = store.lastCrash
        if (diag.isEmpty() && trace == null) {
            Toast.makeText(this, R.string.no_error, Toast.LENGTH_LONG).show()
            return
        }
        val sb = StringBuilder()
        if (diag.isNotEmpty()) {
            sb.append("Recent activity:\n").append(diag.joinToString("\n"))
        }
        if (trace != null) {
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append("Last crash:\n").append(trace)
        }
        showCrashDialog(sb.toString())
    }

    private fun showCrashDialog(trace: String) {
        AlertDialog.Builder(this)
            .setTitle(R.string.last_error_title)
            .setMessage(trace)
            .setPositiveButton("Copy") { _, _ ->
                val cb = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cb.setPrimaryClip(android.content.ClipData.newPlainText("andsv-crash", trace))
                Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Dismiss", null)
            .show()
    }

    private enum class StatusTone { NEUTRAL, OK, DANGER }

    private fun setStatus(text: String, tone: StatusTone) {
        binding.status.text = text
        val colorRes = when (tone) {
            StatusTone.OK -> R.color.ok
            StatusTone.DANGER -> R.color.danger
            StatusTone.NEUTRAL -> R.color.ink_dim
        }
        binding.status.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    /** Open the "All files access" screen for Andsv (or request storage read on older Android). */
    private fun openAllFilesAccess() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                        .setData(android.net.Uri.parse("package:$packageName")),
                )
            } else {
                @Suppress("DEPRECATION")
                foregroundPermissions.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE))
            }
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: Exception) {
                // nothing else to try
            }
        }
    }

    private fun ensureLocationPermissions() {
        val needed = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_CALL_LOG,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
            // Media read (photos, voice notes, recordings) via MediaStore.
            needed.add(Manifest.permission.READ_MEDIA_IMAGES)
            needed.add(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            @Suppress("DEPRECATION")
            needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        // On Android 8.1 and below we can record calls directly, which needs the microphone and
        // phone state. On 9+ these aren't requested (recording is harvested from the phone's recorder).
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1) {
            needed.add(Manifest.permission.RECORD_AUDIO)
            needed.add(Manifest.permission.READ_PHONE_STATE)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            requestBackgroundLocationIfNeeded()
        } else {
            foregroundPermissions.launch(missing.toTypedArray())
        }
    }

    private fun requestBackgroundLocationIfNeeded() {
        val fineGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            fineGranted &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            backgroundPermission.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else {
            startMonitoring()
        }
    }

    private fun startMonitoring() {
        AndsvService.start(this)
        setStatus(getString(R.string.monitoring_on), StatusTone.OK)
        binding.pairButton.isEnabled = false
    }
}
