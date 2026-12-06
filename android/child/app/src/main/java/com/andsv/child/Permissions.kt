package com.andsv.child

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.TimeZone

/**
 * A snapshot of which phone-side permissions Andsv currently holds. Reported to the server as a
 * `status` event so the parent dashboard can show a "finish setup" checklist — the dashboard can't
 * read the phone's settings directly, and can't turn these on remotely (Android only lets the phone
 * do that), so this status is how it knows what's still missing.
 */
object Permissions {
    fun location(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun usage(ctx: Context): Boolean = UsageReporter.hasUsageAccess(ctx)

    fun notifications(ctx: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

    fun accessibility(ctx: Context): Boolean {
        val enabled = Settings.Secure.getString(
            ctx.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        return enabled.split(":").any { it.startsWith("${ctx.packageName}/") }
    }

    fun deviceAdmin(ctx: Context): Boolean {
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(ComponentName(ctx, AndsvAdminReceiver::class.java))
    }

    /** Whether the OS is letting Andsv run freely in the background (not battery-restricted). */
    fun batteryUnrestricted(ctx: Context): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    /**
     * Whether the app can read all files, which is needed to reach WhatsApp media that the gallery
     * index can't see (WhatsApp hides it with a .nomedia marker by default). On Android 11+ this is
     * the "All files access" special permission; on older versions, plain storage read covers it.
     */
    fun allFilesAccess(ctx: Context): Boolean {
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            android.os.Environment.isExternalStorageManager()
        } else {
            @Suppress("DEPRECATION")
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    /** Whether media read is granted (needed to harvest photos, voice notes and call recordings). */
    fun mediaAccess(ctx: Context): Boolean {
        val perms = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            @Suppress("DEPRECATION")
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        return perms.any { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
    }

    /**
     * All permission states plus whether the capture services are actually running, for the `status`
     * event. `accessibility`/`notifications` report the granted permission; `*Running` report whether
     * the service is really bound (Samsung can kill it while the permission still shows "on").
     */
    fun asJson(ctx: Context): JSONObject = JSONObject()
        .put("location", location(ctx))
        .put("usage", usage(ctx))
        .put("notifications", notifications(ctx))
        .put("accessibility", accessibility(ctx))
        .put("deviceAdmin", deviceAdmin(ctx))
        .put("accessibilityRunning", ChatReaderService.instance != null)
        .put("notificationsRunning", MessageListener.alive)
        .put("batteryUnrestricted", batteryUnrestricted(ctx))
        .put("mediaAccess", mediaAccess(ctx))
        .put("allFilesAccess", allFilesAccess(ctx))
        // Recent diagnostic lines, so the parent (and support) can see WHY something isn't capturing
        // without holding the phone. Non-sensitive: reasons and counts only.
        .put("diag", org.json.JSONArray(Store(ctx).diagLog.takeLast(15)))
        // Offline queue visibility: how much captured data is still waiting on the phone, and
        // since when — so "missing" data can be told apart from "still queued".
        .put("outboxCount", Outbox.getFor(ctx, Store(ctx).mainDestination()).count())
        .put(
            "outboxOldestAt",
            Outbox.getFor(ctx, Store(ctx).mainDestination()).oldestCreatedAt()
                ?.let { java.time.Instant.ofEpochMilli(it).toString() } ?: JSONObject.NULL,
        )
        .put("mirrorPaired", Store(ctx).isMirrorPaired)
        .put(
            "mirrorOutboxCount",
            Store(ctx).destinations().firstOrNull { it.id == Store.AWS_DESTINATION_ID }
                ?.let { Outbox.getFor(ctx, it).count() } ?: 0,
        )
        .put("serverListVersion", Store(ctx).serverList().version)
        // Signed pipeline visibility: every destination, paired state and queue size.
        .put(
            "destinations",
            org.json.JSONArray(
                Store(ctx).destinations().map { d ->
                    org.json.JSONObject()
                        .put("id", d.id)
                        .put("name", d.name)
                        .put("role", d.role)
                        .put("primary", d.primary)
                        .put("paired", d.isPaired)
                        .put("outboxCount", Outbox.getFor(ctx, d).count())
                },
            ),
        )
        // Device locale, so the dashboard can show the phone's own local time instead of UTC.
        .put("timeZone", TimeZone.getDefault().id)
        .put("utcOffsetMinutes", TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000)
        .put("country", countryOf(ctx))

    /** The device's country (SIM network first, then the configured locale), or "" if unknown. */
    private fun countryOf(ctx: Context): String {
        try {
            val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
            val sim = tm?.networkCountryIso ?: tm?.simCountryIso
            if (!sim.isNullOrBlank()) return sim.uppercase()
        } catch (_: Throwable) {
        }
        return try {
            ctx.resources.configuration.locales.get(0).country
        } catch (_: Throwable) {
            ""
        }
    }
}
