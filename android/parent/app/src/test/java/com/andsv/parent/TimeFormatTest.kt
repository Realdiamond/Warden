package com.andsv.parent

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

/** Human time everywhere: no raw ISO timestamp may ever reach the parent's eye. */
class TimeFormatTest {

    private val zone = ZoneId.of("UTC")
    private val now = Instant.parse("2026-12-12T14:00:00Z")

    @Test
    fun todayShowsTodayAndTime() {
        assertEquals(
            "Today, 4:09 PM",
            TimeFormat.formatDayTime("2026-12-12T16:09:43.519Z", now, zone),
        )
    }

    @Test
    fun yesterdayShowsYesterdayAndTime() {
        assertEquals(
            "Yesterday, 10:00 AM",
            TimeFormat.formatDayTime("2026-12-11T10:00:00Z", now, zone),
        )
    }

    @Test
    fun olderShowsWeekdayMonthDayAndTime() {
        assertEquals(
            "Thu, Dec 10, 4:51 PM",
            TimeFormat.formatDayTime("2026-12-10T16:51:46Z", now, zone),
        )
    }

    @Test
    fun timeOnlyShowsTimeOnly() {
        assertEquals("11:59 AM", TimeFormat.timeOnly("2026-12-12T11:59:45.033Z", zone))
        assertEquals("1:02 PM", TimeFormat.timeOnly("2026-12-12T13:02:00Z", zone))
        assertEquals("12:00 AM", TimeFormat.timeOnly("2026-12-12T00:00:00Z", zone))
    }

    @Test
    fun dayLabelsMatchTheWeb() {
        assertEquals("Today", TimeFormat.dayLabel("2026-12-12T06:10:00Z", now, zone))
        assertEquals("Yesterday", TimeFormat.dayLabel("2026-12-11T20:20:00Z", now, zone))
        assertEquals("Thu, Dec 10", TimeFormat.dayLabel("2026-12-10T16:51:46Z", now, zone))
    }

    @Test
    fun unparseableValuesAreReturnedAsIs() {
        assertEquals("not-a-time", TimeFormat.formatDayTime("not-a-time", now, zone))
        assertEquals("not-a-time", TimeFormat.timeOnly("not-a-time", zone))
        assertEquals("", TimeFormat.timeOnly(null, zone))
    }

    @Test
    fun midnightAndNoon() {
        assertEquals("12:00 PM", TimeFormat.timeOnly("2026-12-12T12:00:00Z", zone))
        assertEquals("12:30 AM", TimeFormat.timeOnly("2026-12-12T00:30:00Z", zone))
    }
}
