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

    // App packages the parent has chosen to block on this device.
    var blockedApps: Set<String>
        get() = prefs.getStringSet(KEY_BLOCKED, emptySet()) ?: emptySet()
        set(value) {
            prefs.edit().putStringSet(KEY_BLOCKED, value).apply()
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

    companion object {
        private const val KEY_BASE_URL = "baseUrl"
        private const val KEY_TOKEN = "deviceToken"
        private const val KEY_CONSENT = "consentAcceptedAt"
        private const val KEY_LAST_CALL = "lastCallMillis"
        private const val KEY_BLOCKED = "blockedApps"
        private const val KEY_CRASH = "lastCrash"
        private const val KEY_ICON_HIDDEN = "iconHidden"
        private const val KEY_CRASH_SEEN = "crashSeen"
        private const val KEY_MEDIA_WIFI_ONLY = "mediaWifiOnly"
        private const val KEY_MEDIA_SCAN = "lastMediaScanSec"
        private const val KEY_MEDIA_KEYS = "uploadedMediaKeys"

        // The deployed API. Overridable on the pairing screen during testing.
        const val DEFAULT_BASE_URL = "https://andsv-api.homegoing.workers.dev"
    }
}
