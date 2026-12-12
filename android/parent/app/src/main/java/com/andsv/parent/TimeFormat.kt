package com.andsv.parent

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Human time, the way the web dashboard shows it — never a raw ISO string like
 * "2026-12-12T16:09:43.519Z". The parent sees "Today, 4:09 PM", "Yesterday,
 * 4:09 PM", or "Thu, Dec 10, 4:09 PM", all in the phone's own timezone, the
 * same words the web uses (see web/dashboard/src/lib/format.ts: shortTime
 * and dayLabel). Alerts show the time only — "4:09 PM" — because the day is
 * already known from the Today/Yesterday grouping around them.
 *
 * Every function is pure (the clock and the timezone are parameters) so the
 * tests can pin them down exactly.
 */
object TimeFormat {

    private val TIME_ONLY: DateTimeFormatter =
        DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val DAY_TIME: DateTimeFormatter =
        DateTimeFormatter.ofPattern("EEE, MMM d, h:mm a", Locale.US)

    /** Parse an ISO instant, or null when the stored value is not a time at all. */
    fun parse(iso: String?): Instant? {
        if (iso.isNullOrBlank()) return null
        return try {
            Instant.parse(iso.trim())
        } catch (e: Exception) {
            null
        }
    }

    /**
     * "4:09 PM" in the phone's timezone. When the value is not a time at all,
     * it is returned as-is instead of crashing — a bad stored value must never
     * take the whole list down with it.
     */
    fun timeOnly(iso: String?, zone: ZoneId = ZoneId.systemDefault()): String {
        val instant = parse(iso) ?: return iso.orEmpty()
        return TIME_ONLY.format(instant.atZone(zone))
    }

    /** "Today", "Yesterday", or "Thu, Dec 10" for an ISO timestamp. */
    fun dayLabel(
        iso: String?,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val instant = parse(iso) ?: return iso.orEmpty()
        val date = instant.atZone(zone).toLocalDate()
        val today = now.atZone(zone).toLocalDate()
        return when (date) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> date.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US))
        }
    }

    /**
     * "Today, 4:09 PM", "Yesterday, 4:09 PM", or "Thu, Dec 10, 4:09 PM" — the
     * full human time used for conversation rows, calls, locations, and
     * message meta lines.
     */
    fun formatDayTime(
        iso: String?,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val instant = parse(iso) ?: return iso.orEmpty()
        val date = instant.atZone(zone).toLocalDate()
        val today = now.atZone(zone).toLocalDate()
        return when (date) {
            today -> "Today, ${timeOnly(iso, zone)}"
            today.minusDays(1) -> "Yesterday, ${timeOnly(iso, zone)}"
            else -> DAY_TIME.format(instant.atZone(zone))
        }
    }
}
