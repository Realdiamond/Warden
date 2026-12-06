package com.andsv.child

import android.content.Context

/**
 * Local settings for the monitored device: where the API lives, the device token issued at
 * pairing, and the recorded consent timestamp.
 *
 * The device token is this device's own credential; the monitored person has consented, so plain
 * SharedPreferences is acceptable for now. Moving to EncryptedSharedPreferences is a hardening
 * follow-up tracked in docs/milestones.md.
 */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("andsv", Context.MODE_PRIVATE)

    var baseUrl: String
        get() = prefs.getString(KEY_BASE_URL, DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL
        set(value) {
            prefs.edit().putString(KEY_BASE_URL, value).apply()
        }

    var deviceToken: String?
        get() = prefs.getString(KEY_TOKEN, null)
        set(value) {
            prefs.edit().putString(KEY_TOKEN, value).apply()
        }

    var consentAcceptedAt: String?
        get() = prefs.getString(KEY_CONSENT, null)
        set(value) {
            prefs.edit().putString(KEY_CONSENT, value).apply()
        }

    // Only calls newer than this have been reported (epoch millis). Defaults to a week back so the
    // first report picks up recent history.
    var lastCallMillis: Long
        get() = prefs.getLong(KEY_LAST_CALL, System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000)
        set(value) {
            prefs.edit().putLong(KEY_LAST_CALL, value).apply()
        }

    // Newest call time seen, updated immediately for recording labelling. Separate from the
    // confirmed marker below, which must not move until the server accepts the call event.
    var lastCallAtMillis: Long
        get() = prefs.getLong(KEY_LAST_CALL_AT, 0L)
        set(value) { prefs.edit().putLong(KEY_LAST_CALL_AT, value).apply() }

    // Call-log no-loss tracking. A call is "pending" from queueing until the server names its
    // clientId as accepted; only then is it "confirmed" and the marker may move past it. If the
    // outbox is lost before confirmation, the reporter re-queues pending calls instead of the
    // marker having already skipped them forever.
    fun pendingCallIds(): Set<String> = synchronized(CALL_LOCK) {
        prefs.getString(KEY_PENDING_CALLS, "")?.split("\n")?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
    }

    fun confirmedCallIds(): Set<String> = synchronized(CALL_LOCK) {
        prefs.getString(KEY_CONFIRMED_CALLS, "")?.split("\n")?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
    }

    fun addPendingCalls(ids: Collection<String>, maxCallMillis: Long) {
        if (ids.isEmpty()) return
        synchronized(CALL_LOCK) {
            val pending = (pendingCallIds() + ids).toList()
            val oldMax = prefs.getLong(KEY_PENDING_CALL_MAX, 0L)
            prefs.edit()
                .putString(KEY_PENDING_CALLS, pending.joinToString("\n"))
                .putLong(KEY_PENDING_CALL_MAX, maxOf(oldMax, maxCallMillis))
                .apply()
        }
    }

    /** Server accepted these clientIds: confirm call-log ids and advance the marker when clear. */
    fun confirmCallUploads(acceptedClientIds: Collection<String>) {
        val callIds = acceptedClientIds.filter { it.startsWith("calllog:") }
        if (callIds.isEmpty()) return
        synchronized(CALL_LOCK) {
            val confirmed = (confirmedCallIds() + callIds).toList().takeLast(2000)
            val pending = pendingCallIds() - callIds.toSet()
            val editor = prefs.edit()
                .putString(KEY_CONFIRMED_CALLS, confirmed.joinToString("\n"))
                .putString(KEY_PENDING_CALLS, pending.joinToString("\n"))
            if (pending.isEmpty()) {
                val pendingMax = prefs.getLong(KEY_PENDING_CALL_MAX, 0L)
                if (pendingMax > lastCallMillis) editor.putLong(KEY_LAST_CALL, pendingMax)
                editor.putLong(KEY_PENDING_CALL_MAX, 0L)
            }
            editor.apply()
        }
    }

    // The most recent call's number and contact name, so a recording captured right after can be
    // labelled with who the call was with (matched by time).
    var lastCallNumber: String?
        get() = prefs.getString(KEY_LAST_CALL_NUMBER, null)
        set(value) { prefs.edit().putString(KEY_LAST_CALL_NUMBER, value).apply() }
    var lastCallName: String?
        get() = prefs.getString(KEY_LAST_CALL_NAME, null)
        set(value) { prefs.edit().putString(KEY_LAST_CALL_NAME, value).apply() }

    // App packages the parent has chosen to block on this device.
    var blockedApps: Set<String>
        // Safety allowlist: essential system apps can never be blocked, whatever the
        // dashboard sends — blocking the dialer/launcher/Settings could lock the user out.
        get() = (prefs.getStringSet(KEY_BLOCKED, emptySet()) ?: emptySet()) - NEVER_BLOCK
        set(value) {
            prefs.edit().putStringSet(KEY_BLOCKED, value - NEVER_BLOCK).apply()
        }

    // The most recent uncaught-crash stack trace, captured by AndsvApp and surfaced on next launch
    // so it can be screenshotted for diagnosis (no logcat access on the phone).
    var lastCrash: String?
        get() = prefs.getString(KEY_CRASH, null)
        set(value) {
            prefs.edit().putString(KEY_CRASH, value).apply()
        }

    // Whether the launcher icon is currently hidden from the app drawer.
    var iconHidden: Boolean
        get() = prefs.getBoolean(KEY_ICON_HIDDEN, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ICON_HIDDEN, value).apply()
        }

    // Whether the stored crash has already been auto-shown once (so it isn't shown every launch).
    var crashSeen: Boolean
        get() = prefs.getBoolean(KEY_CRASH_SEEN, false)
        set(value) {
            prefs.edit().putBoolean(KEY_CRASH_SEEN, value).apply()
        }

    val isPaired: Boolean
        get() = !deviceToken.isNullOrEmpty()

    // Rolling diagnostic log (newest last), for the on-phone error screen and the dashboard.
    var diagLog: List<String>
        get() = prefs.getString(KEY_DIAG, "")?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()
        set(value) {
            prefs.edit().putString(KEY_DIAG, value.joinToString("\n")).apply()
        }

    // Only upload captured media (photos, voice notes, recordings) over wifi, to protect the
    // phone's mobile-data plan. Defaults on; the big files wait for wifi, small text keeps flowing.
    var mediaWifiOnly: Boolean
        get() = prefs.getBoolean(KEY_MEDIA_WIFI_ONLY, true)
        set(value) {
            prefs.edit().putBoolean(KEY_MEDIA_WIFI_ONLY, value).apply()
        }

    // Epoch seconds of the newest media file the harvester has seen, so each scan only picks up
    // files added since last time.
    var lastMediaScanSec: Long
        get() = prefs.getLong(KEY_MEDIA_SCAN, 0L)
        set(value) {
            prefs.edit().putLong(KEY_MEDIA_SCAN, value).apply()
        }

    // Keys of files already uploaded (bounded), so an overlapping scan never re-reads/re-sends them.
    var uploadedMediaKeys: Set<String>
        get() = prefs.getStringSet(KEY_MEDIA_KEYS, emptySet()) ?: emptySet()
        set(value) {
            // Keep the most recent ~500 to bound the preference size.
            val trimmed = if (value.size > 500) value.toList().takeLast(500).toSet() else value
            prefs.edit().putStringSet(KEY_MEDIA_KEYS, trimmed).apply()
        }

    // Which media types the parent wants captured, and the size cap (mirrors the dashboard toggles).
    var capturePhotos: Boolean
        get() = prefs.getBoolean(KEY_CAP_PHOTOS, true)
        set(value) { prefs.edit().putBoolean(KEY_CAP_PHOTOS, value).apply() }
    var captureVoice: Boolean
        get() = prefs.getBoolean(KEY_CAP_VOICE, true)
        set(value) { prefs.edit().putBoolean(KEY_CAP_VOICE, value).apply() }
    var captureCalls: Boolean
        get() = prefs.getBoolean(KEY_CAP_CALLS, true)
        set(value) { prefs.edit().putBoolean(KEY_CAP_CALLS, value).apply() }
    var captureDocuments: Boolean
        get() = prefs.getBoolean(KEY_CAP_DOCS, true)
        set(value) { prefs.edit().putBoolean(KEY_CAP_DOCS, value).apply() }
    var limitMediaSize: Boolean
        get() = prefs.getBoolean(KEY_CAP_LIMIT_SIZE, true)
        set(value) { prefs.edit().putBoolean(KEY_CAP_LIMIT_SIZE, value).apply() }
    var maxMediaMb: Int
        get() = prefs.getInt(KEY_CAP_MAX_MB, 20)
        set(value) { prefs.edit().putInt(KEY_CAP_MAX_MB, value.coerceIn(1, 100)).apply() }

    /** Adopt capture settings pushed from the parent (via /v1/rules). Missing fields keep current. */
    fun applyCaptureSettings(json: org.json.JSONObject) {
        if (json.has("mediaWifiOnly")) mediaWifiOnly = json.optBoolean("mediaWifiOnly", mediaWifiOnly)
        if (json.has("capturePhotos")) capturePhotos = json.optBoolean("capturePhotos", capturePhotos)
        if (json.has("captureVoice")) captureVoice = json.optBoolean("captureVoice", captureVoice)
        if (json.has("captureCalls")) captureCalls = json.optBoolean("captureCalls", captureCalls)
        if (json.has("captureDocuments")) captureDocuments = json.optBoolean("captureDocuments", captureDocuments)
        if (json.has("limitMediaSize")) limitMediaSize = json.optBoolean("limitMediaSize", limitMediaSize)
        if (json.has("maxMediaMb")) maxMediaMb = json.optInt("maxMediaMb", maxMediaMb)
    }

    companion object {
        private const val KEY_BASE_URL = "baseUrl"
        private const val KEY_TOKEN = "deviceToken"
        private const val KEY_CONSENT = "consentAcceptedAt"
        private const val KEY_LAST_CALL = "lastCallMillis"
        private const val KEY_LAST_CALL_NUMBER = "lastCallNumber"
        private const val KEY_LAST_CALL_NAME = "lastCallName"
        private const val KEY_LAST_CALL_AT = "lastCallAtMillis"
        private const val KEY_PENDING_CALLS = "pendingCallIds"
        private const val KEY_PENDING_CALL_MAX = "pendingCallMaxMillis"
        private const val KEY_CONFIRMED_CALLS = "confirmedCallIds"
        private val CALL_LOCK = Any()
        private const val KEY_BLOCKED = "blockedApps"
        private val NEVER_BLOCK = setOf(
            "com.android.systemui",
            "com.android.settings",
            "com.android.dialer",
            "com.google.android.dialer",
            "com.samsung.android.dialer",
            "com.android.launcher",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher",
            "com.sec.android.app.launcher",
            "com.android.emergency",
            "com.android.phone",
            "com.android.server.telecom",
        )
        private const val KEY_CRASH = "lastCrash"
        private const val KEY_ICON_HIDDEN = "iconHidden"
        private const val KEY_CRASH_SEEN = "crashSeen"
        private const val KEY_DIAG = "diagLog"
        private const val KEY_MEDIA_WIFI_ONLY = "mediaWifiOnly"
        private const val KEY_MEDIA_SCAN = "lastMediaScanSec"
        private const val KEY_MEDIA_KEYS = "uploadedMediaKeys"
        private const val KEY_CAP_PHOTOS = "capturePhotos"
        private const val KEY_CAP_VOICE = "captureVoice"
        private const val KEY_CAP_CALLS = "captureCalls"
        private const val KEY_CAP_DOCS = "captureDocuments"
        private const val KEY_CAP_LIMIT_SIZE = "limitMediaSize"
        private const val KEY_CAP_MAX_MB = "maxMediaMb"

        // The deployed API. Overridable on the pairing screen during testing.
        const val DEFAULT_BASE_URL = "https://andsv-api.homegoing.workers.dev"
    }
}
