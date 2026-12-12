package com.andsv.parent

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

/** The device list shows "Active 2 min ago" instead of a raw timestamp. */
class TimeAgoTest {

    private val now = Instant.parse("2026-12-12T14:00:00Z")

    @Test
    fun justNow() {
        assertEquals("Active just now", relativeTimeLabel("2026-12-12T13:59:30Z", now))
    }

    @Test
    fun minutesAgo() {
        assertEquals("Active 2 min ago", relativeTimeLabel("2026-12-12T13:58:00Z", now))
    }

    @Test
    fun hoursAgo() {
        assertEquals("Active 3h ago", relativeTimeLabel("2026-12-12T11:00:00Z", now))
    }

    @Test
    fun daysAgo() {
        assertEquals("Active 2d ago", relativeTimeLabel("2026-12-10T14:00:00Z", now))
    }

    @Test
    fun unparseableIsReturnedAsIs() {
        assertEquals("not-a-time", relativeTimeLabel("not-a-time", now))
    }
}
