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

    @Test
    fun mirrorQueueIsSeparateFromPrimary() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val primary = Outbox.get(ctx)
        val mirror = Outbox.getMirror(ctx)
        primary.delete(primary.peek(1000).map { it.id })
        mirror.delete(mirror.peek(1000).map { it.id })
        primary.enqueue("same-id", "message", "2026-12-06T10:00:00Z", "{}")
        mirror.enqueue("same-id", "message", "2026-12-06T10:00:00Z", "{}")
        // Draining one queue must not touch the other server's copy.
        primary.delete(primary.peek(10).map { it.id })
        assertEquals(0, primary.count())
        assertEquals(1, mirror.count())
        assertEquals(true, mirror.hasClientId("same-id"))
    }

    @Test
    fun signedDestinationQueuesMapToLegacyFilesAndOtherIdsAreSeparate() {
        assertEquals(
            "andsv_outbox.db",
            Outbox.dbNameFor(Destination("cloudflare", "Cloudflare (main)", "", role = "main")),
        )
        assertEquals(
            "andsv_mirror_outbox.db",
            Outbox.dbNameFor(Destination("aws", "AWS (mirror)", "")),
        )
        assertEquals(
            "andsv_dest_backup2.db",
            Outbox.dbNameFor(Destination("backup2", "Backup", "")),
        )

        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val backup = Outbox.getFor(ctx, Destination("backup2", "Backup", ""))
        backup.delete(backup.peek(1000).map { it.id })
        backup.enqueue("only-backup", "message", "2026-12-06T10:00:00Z", "{}")
        assertEquals(1, backup.count())
        assertEquals(false, Outbox.get(ctx).hasClientId("only-backup"))
        assertEquals(false, Outbox.getMirror(ctx).hasClientId("only-backup"))
        backup.delete(backup.peek(10).map { it.id })
    }
}
