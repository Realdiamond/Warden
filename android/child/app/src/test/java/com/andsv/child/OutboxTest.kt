package com.andsv.child

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OutboxTest {
    @Test
    fun peekReturnsOldestFirstSoOfflineBacklogCannotStarve() {
        val outbox = Outbox.get(ApplicationProvider.getApplicationContext<android.content.Context>())
        outbox.delete(outbox.peek(1000).map { it.id })
        outbox.enqueue("c1", "message", "2026-12-05T10:00:00Z", "{}")
        outbox.enqueue("c2", "message", "2026-12-05T11:00:00Z", "{}")
        outbox.enqueue("c3", "message", "2026-12-06T09:00:00Z", "{}")
        assertEquals(listOf("c1", "c2", "c3"), outbox.peek(10).map { it.clientId })
        assertEquals(3, outbox.count())
        assertNotNull(outbox.oldestCreatedAt())
        assertEquals(true, outbox.hasClientId("c2"))
        assertEquals(false, outbox.hasClientId("missing"))
    }
}
