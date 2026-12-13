package com.andsv.parent

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A conversation groups its messages under day separators, like the web thread. */
@RunWith(RobolectricTestRunner::class)
class ThreadDayTest {

    // Date-relative, not hard-coded to Dec 12: group() labels days against
    // today, so hard-coded Dec 12 dates stopped being "Today" on Dec 13
    // and this test failed for the calendar, not for the code.
    private val today = LocalDate.now()

    private fun event(id: String, at: String) = LocalDb.StoredEvent(
        server = "aws",
        deviceId = "d1",
        id = id,
        kind = "message",
        source = "chat",
        app = "com.whatsapp",
        conversation = "Preshy",
        sender = "Preshy",
        text = "hi",
        direction = "in",
        capturedAt = at,
        receivedAt = at,
    )

    @Test
    fun emptyStaysEmpty() {
        assertEquals(emptyList<ChatItem>(), MessageAdapter.group(emptyList()))
    }

    @Test
    fun oneDayGetsOneSeparator() {
        val day = "${today}T10:00:00Z"
        val later = "${today}T11:00:00Z"
        val items = MessageAdapter.group(
            listOf(
                event("1", day),
                event("2", later),
            ),
        )
        assertEquals(3, items.size)
        assertEquals(ChatItem.Day("Today"), items[0])
        assertEquals(ChatItem.Msg(event("1", day)), items[1])
        assertEquals(ChatItem.Msg(event("2", later)), items[2])
    }

    @Test
    fun twoDaysGetTwoSeparators() {
        val yesterday = "${today.minusDays(1)}T10:00:00Z"
        val day = "${today}T10:00:00Z"
        val items = MessageAdapter.group(
            listOf(
                event("1", yesterday),
                event("2", day),
            ),
        )
        assertEquals(4, items.size)
        assertEquals(ChatItem.Day("Yesterday"), items[0])
        assertEquals(ChatItem.Day("Today"), items[2])
    }

    @Test
    fun olderDaysUseWeekdayAndDate() {
        assertEquals(
            "Thu, Dec 10",
            MessageAdapter.dayLabel("2026-12-10T10:00:00Z", today),
        )
    }

    @Test
    fun unparseableTimestampFallsBackToDatePart() {
        assertEquals("2026-12-10", MessageAdapter.dayLabel("2026-12-10", today))
    }
}
