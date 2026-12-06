package com.andsv.child

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Geocoder
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale

/**
 * Foreground service that keeps the permanent "monitoring is on" notice visible and reports the
 * device location to the API. The ongoing notification is the overtness guarantee: it cannot be
 * swiped away while monitoring runs.
 */
class AndsvService : Service() {

    private lateinit var fused: FusedLocationProviderClient
    private lateinit var store: Store
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var callback: LocationCallback? = null
    private var usageJob: Job? = null
    private var commandJob: Job? = null
    private var mediaJob: Job? = null
    private var mediaObserver: MediaObserver? = null
    private var callLogObserver: MediaObserver? = null
    private var callRecorder: CallRecorder? = null

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        fused = LocationServices.getFusedLocationProviderClient(this)
        startForegroundSafely()
    }

    /**
     * Start the foreground service without ever crashing. On Android 14+ a "location"-typed
     * foreground service may only start when location permission is held AND the app is in an
     * eligible state (e.g. not from the background on boot) — otherwise startForeground throws a
     * SecurityException that would kill the app. So we claim the location type only when we can,
     * and fall back to a plain dataSync service, so the permanent notice and message/call capture
     * keep running regardless. Any failure is swallowed instead of crashing.
     */
    private fun startForegroundSafely() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            try {
                startForeground(NOTIF_ID, notif)
            } catch (_: Throwable) {
                stopSelf()
            }
            return
        }
        val hasLocation =
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        // Try the most capable type first, then degrade. dataSync always keeps the notice up.
        val attempts = buildList {
            if (hasLocation) {
                add(ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            }
            add(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
        for (type in attempts) {
            try {
                startForeground(NOTIF_ID, notif, type)
                return
            } catch (_: Throwable) {
                // fall through to the next, less-privileged type
            }
        }
        // Nothing worked (e.g. a very restrictive OEM) — stop quietly rather than crash. The service
        // starts cleanly the next time the app is opened in the foreground.
        try {
            stopSelf()
        } catch (_: Throwable) {
        }
    }

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = store.deviceToken
        if (token.isNullOrEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Re-assert the foreground notice with the best type we can now use (a boot-time start may
        // have fallen back to dataSync before location permission was usable).
        startForegroundSafely()
        // Keep the offline buffer draining whenever a connection is available, even with no new
        // captures (e.g. data that piled up while offline, or after a reboot).
        SyncWorker.schedulePeriodic(this)
        SyncWorker.scheduleNow(this)
        // Register the keep-alive watchdog, so if this service is ever frozen/killed by the OEM it
        // gets restarted within the next cycle.
        WatchdogWorker.schedulePeriodic(this)
        registerMediaObserver()
        registerCallLogObserver()
        // Direct call recording for Android <= 8.1 only (9+ uses the native-recorder harvester).
        // start() is re-tried on every service start so a microphone permission granted late
        // still enables it without an app restart.
        if (callRecorder == null) callRecorder = CallRecorder(applicationContext)
        callRecorder?.start()
        if (callback == null) {
            // High accuracy (GPS-preferred) for a tighter fix. The 60s interval keeps the battery
            // cost reasonable — this is a periodic fix, not continuous navigation.
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, INTERVAL_MS)
                .setMinUpdateIntervalMillis(INTERVAL_MS)
                .build()
            val cb = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    val loc = result.lastLocation ?: return
                    val capturedAt = Instant.now().toString()
                    val accuracy = if (loc.hasAccuracy()) loc.accuracy else null
                    scope.launch {
                        // Reverse-geocode on the phone (its own Geocoder) so the dashboard can show a
                        // place name instead of bare coordinates. Best-effort and off the main thread.
                        val place = withContext(Dispatchers.IO) {
                            reverseGeocode(loc.latitude, loc.longitude)
                        }
                        EventSink.location(applicationContext, loc.latitude, loc.longitude, accuracy, capturedAt, place)
                    }
                }
            }
            try {
                fused.requestLocationUpdates(request, cb, Looper.getMainLooper())
                callback = cb
            } catch (e: SecurityException) {
                // Location permission not granted yet. Leave callback null so the next service
                // start retries — a permission granted late must not need an app restart.
                Diag.log(this, "location", "no location permission yet; will retry")
            }
        }
        if (usageJob == null) {
            usageJob = scope.launch {
                while (isActive) {
                    try {
                        UsageReporter(this@AndsvService, store).reportNow()
                    } catch (e: Exception) {
                        // ignore a single failed usage report; try again next cycle
                    }
                    try {
                        CallLogReporter(this@AndsvService, store).reportNew()
                    } catch (e: Exception) {
                        // ignore a single failed call-log report; try again next cycle
                    }
                    try {
                        val rules = Api(store.baseUrl).getRules(token)
                        if (rules != null) {
                            store.blockedApps = rules.blockedApps
                            rules.captureSettings?.let { store.applyCaptureSettings(it) }
                        }
                    } catch (e: Exception) {
                        // keep the last known rules on failure
                    }
                    delay(USAGE_INTERVAL_MS)
                }
            }
        }
        if (mediaJob == null) {
            mediaJob = scope.launch {
                while (isActive) {
                    try {
                        // Harvest WhatsApp photos/voice notes/documents and call recordings. WhatsApp
                        // voice notes live in a .nomedia folder, so the MediaStore observer never sees
                        // them — only this direct-folder scan does. Runs on its own short cycle so a
                        // voice note shows within a couple of minutes, not up to the 15-min usage loop.
                        withContext(Dispatchers.IO) { MediaHarvester.scan(applicationContext) }
                    } catch (e: Exception) {
                        // non-critical; try again next cycle
                    }
                    try {
                        // Report permissions/version/diagnostics on this short cycle (not the 15-min
                        // usage loop) so the dashboard's setup checklist and diagnostic log stay fresh.
                        Api(store.baseUrl).postStatus(
                            token,
                            Permissions.asJson(this@AndsvService),
                            BuildConfig.VERSION_NAME,
                            Instant.now().toString(),
                        )
                    } catch (e: Exception) {
                        // non-critical; try again next cycle
                    }
                    delay(MEDIA_INTERVAL_MS)
                }
            }
        }
        if (commandJob == null) {
            commandJob = scope.launch {
                while (isActive) {
                    // Drain the offline buffer here, on the reliable foreground-service loop, rather
                    // than depending on WorkManager (which some OEMs defer or never run). The status
                    // heartbeat proves this loop runs, so this makes sync just as reliable.
                    try {
                        flushOutbox(token)
                    } catch (e: Exception) {
                        // network/other — try again next cycle
                    }
                    try {
                        pollCommands(token)
                    } catch (e: Exception) {
                        // retry next cycle
                    }
                    delay(COMMAND_INTERVAL_MS)
                }
            }
        }
        return START_STICKY
    }

    /** Upload buffered events in de-duplicated batches until the local buffer is empty. */
    private suspend fun flushOutbox(token: String) {
        val api = Api(store.baseUrl)
        val outbox = Outbox.get(applicationContext)
        var guard = 0
        while (guard++ < 100) {
            val rows = outbox.peek(100)
            if (rows.isEmpty()) return
            val events = JSONArray()
            for (r in rows) {
                val payload = try {
                    JSONObject(r.payload)
                } catch (_: Exception) {
                    // Never replace a captured payload with {}: preserve the raw text for the server.
                    JSONObject().put("_rawPayload", r.payload)
                }
                events.put(
                    JSONObject()
                        .put("kind", r.kind)
                        .put("capturedAt", r.capturedAt)
                        .put("clientId", r.clientId)
                        .put("payload", payload),
                )
            }
            val result = api.postBatch(token, events)
            val accepted = result.acceptedClientIds
            if (result.code in 200..299 && accepted != null) {
                val done = rows.filter { it.clientId in accepted }
                outbox.delete(done.map { it.id })
                store.confirmCallUploads(accepted)
                if (done.size < rows.size) {
                    Diag.log(this, "sync", "server accepted ${done.size}/${rows.size} event(s); rest kept queued")
                    return
                }
                if (rows.size < 100) return
            } else {
                val why = when (result.error) {
                    "invalid_device_token" -> "device token rejected; re-pairing needed"
                    "consent_not_recorded" -> "consent not recorded on server"
                    else -> "code ${result.code}${result.error?.let { " $it" } ?: ""}"
                }
                Diag.log(this, "sync", "upload failed ($why); ${outbox.count()} event(s) still queued")
                return // keep the data; try again next cycle
            }
        }
    }

    private suspend fun pollCommands(token: String) {
        val api = Api(store.baseUrl)
        val commands = api.getCommands(token)
        if (commands.isEmpty()) return
        val done = ArrayList<String>()
        for ((id, type) in commands) {
            // Only ack commands that actually succeeded. A failed command stays pending on
            // the server (honest state on the dashboard) and is retried next cycle.
            if (executeCommand(type)) done.add(id)
            else Diag.log(this, "command", "$type failed; left pending for retry")
        }
        if (done.isNotEmpty()) api.ackCommands(token, done)
    }

    private fun executeCommand(type: String): Boolean {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(this, AndsvAdminReceiver::class.java)
        if (!dpm.isAdminActive(admin)) return false
        return try {
            when (type) {
                "lock" -> { dpm.lockNow(); true }
                "unlock" ->
                    // Clearing the lock only works when the app is the device owner.
                    if (dpm.isDeviceOwnerApp(packageName)) {
                        @Suppress("DEPRECATION")
                        dpm.resetPassword("", 0)
                        true
                    } else false
                else -> false
            }
        } catch (e: Exception) {
            // e.g. SecurityException when not permitted on this device
            false
        }
    }

    /**
     * Turn coordinates into a short area name like "Ikeja, Lagos" using the phone's own Geocoder.
     * Best-effort: returns null when the geocoder is missing (some non-Google devices), offline, or
     * returns nothing. Never throws. Runs on an IO thread (the deprecated synchronous call is the
     * one that works across all API levels).
     */
    @Suppress("DEPRECATION")
    private fun reverseGeocode(lat: Double, lon: Double): String? {
        return try {
            if (!Geocoder.isPresent()) return null
            val addresses = Geocoder(this, Locale.getDefault()).getFromLocation(lat, lon, 1)
            val a = addresses?.firstOrNull() ?: return null
            // Build the most specific name available: street/place, then neighbourhood, then city —
            // so it reads like a searchable address ("Oba Adesida Rd, Akure") rather than just the
            // city. Fall back to the geocoder's full formatted line, then admin area/country.
            val street = a.thoroughfare ?: a.featureName
            val neighbourhood = a.subLocality
            val city = a.locality ?: a.subAdminArea ?: a.adminArea
            val parts = listOfNotNull(street, neighbourhood, city).distinct()
            when {
                parts.isNotEmpty() -> parts.joinToString(", ")
                a.maxAddressLineIndex >= 0 -> a.getAddressLine(0)
                else -> a.adminArea ?: a.countryName
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** Watch MediaStore so new photos / voice notes / recordings are queued within seconds. */
    private fun registerMediaObserver() {
        if (mediaObserver != null) return
        try {
            val obs = MediaObserver(android.os.Handler(Looper.getMainLooper())) {
                scope.launch { withContext(Dispatchers.IO) { MediaHarvester.scan(applicationContext) } }
            }
            contentResolver.registerContentObserver(
                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, obs,
            )
            contentResolver.registerContentObserver(
                android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, obs,
            )
            mediaObserver = obs
        } catch (_: Throwable) {
            // observer is an optimisation; the periodic scan still runs
        }
    }

    /**
     * Watch the call log so a new call is captured the instant it ends — before the user can delete
     * it. Without this, a quickly-deleted call log is lost (the 15-min poll never sees it).
     */
    private fun registerCallLogObserver() {
        if (callLogObserver != null) return
        try {
            val obs = MediaObserver(android.os.Handler(Looper.getMainLooper())) {
                val token = store.deviceToken ?: return@MediaObserver
                scope.launch {
                    withContext(Dispatchers.IO) {
                        try {
                            CallLogReporter(applicationContext, store).reportNew()
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
            contentResolver.registerContentObserver(android.provider.CallLog.Calls.CONTENT_URI, true, obs)
            callLogObserver = obs
        } catch (_: Throwable) {
            // best-effort; the periodic report still runs
        }
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL,
                getString(R.string.notice_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
            channel.description = getString(R.string.notice_desc)
            manager.createNotificationChannel(channel)
        }
        // Tapping the ongoing notice opens the app — the reliable way back in when the icon is hidden.
        val openIntent = Intent(this, PairingActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE
        } else {
            0
        }
        val contentIntent = PendingIntent.getActivity(this, 0, openIntent, pendingFlags)

        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.notice_title))
            .setContentText(getString(R.string.notice_text))
            .setSmallIcon(R.drawable.ic_notice)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentIntent)
            .build()
    }

    override fun onDestroy() {
        callback?.let { fused.removeLocationUpdates(it) }
        mediaObserver?.let { try { contentResolver.unregisterContentObserver(it) } catch (_: Throwable) {} }
        callLogObserver?.let { try { contentResolver.unregisterContentObserver(it) } catch (_: Throwable) {} }
        callRecorder?.let { try { it.stop() } catch (_: Throwable) {} }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val NOTIF_ID = 1001
        private const val CHANNEL = "andsv_notice"
        private const val INTERVAL_MS = 60_000L
        private const val USAGE_INTERVAL_MS = 15L * 60 * 1000
        private const val MEDIA_INTERVAL_MS = 2L * 60 * 1000
        private const val COMMAND_INTERVAL_MS = 45L * 1000

        fun start(context: Context) {
            // startForegroundService can be refused from some background states / OEMs; never let
            // that crash the caller (e.g. the boot receiver). It will start on the next app open.
            try {
                ContextCompat.startForegroundService(context, Intent(context, AndsvService::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}
