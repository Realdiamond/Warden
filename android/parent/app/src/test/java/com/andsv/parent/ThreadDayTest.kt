package com.andsv.parent

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A conversation groups its messages under day separators, like the web thread. */
@RunWith(RobolectricTestRunner::class)
class ThreadDayTest {

    private val today = LocalDate.of(2026, 12, 12)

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
        val items = MessageAdapter.group(
            listOf(
                event("1", "2026-12-12T10:00:00Z"),
                event("2", "2026-12-12T11:00:00Z"),
            ),
        )
        assertEquals(3, items.size)
        assertEquals(ChatItem.Day("Today"), items[0])
        assertEquals(ChatItem.Msg(event("1", "2026-12-12T10:00:00Z")), items[1])
        assertEquals(ChatItem.Msg(event("2", "2026-12-12T11:00:00Z")), items[2])
    }

    @Test
    fun twoDaysGetTwoSeparators() {
        val items = MessageAdapter.group(
            listOf(
                event("1", "2026-12-11T10:00:00Z"),
                event("2", "2026-12-12T10:00:00Z"),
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
