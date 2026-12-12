package com.andsv.child

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OutboxExportTest {

    /** The export must be copy-only: the original queue keeps every row and keeps uploading. */
    @Test
    fun exportCopiesBothQueuesWithoutClearingThem() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val primary = Outbox.get(ctx)
        val mirror = Outbox.getMirror(ctx)
        primary.delete(primary.peek(1000).map { it.id })
        mirror.delete(mirror.peek(1000).map { it.id })
        primary.enqueue("exp-1", "message", "2026-12-03T10:00:00Z", "{}")
        mirror.enqueue("exp-2", "message", "2026-12-03T11:00:00Z", "{}")

        val primaryBytes = ByteArrayOutputStream().also { primary.copyTo(it) }.toByteArray()
        val mirrorBytes = ByteArrayOutputStream().also { mirror.copyTo(it) }.toByteArray()

        // Originals untouched.
        assertEquals(1, primary.count())
        assertEquals(1, mirror.count())
        assertTrue(primaryBytes.isNotEmpty())
        assertTrue(mirrorBytes.isNotEmpty())

        // Each copy is a real SQLite file holding the same rows as its queue.
        assertEquals(listOf("exp-1"), readClientIds(primaryBytes))
        assertEquals(listOf("exp-2"), readClientIds(mirrorBytes))
    }

    @Test
    fun fileNamesUseClearDestinationLabels() {
        val date = LocalDate.of(2026, 12, 12)
        assertEquals("andsv-outbox-cloudflare-2026-12-12.db", OutboxExport.fileNameFor("cloudflare", date))
        assertEquals("andsv-outbox-aws-2026-12-12.db", OutboxExport.fileNameFor("aws", date))
    }

    private fun readClientIds(bytes: ByteArray): List<String> {
        val tmp = File.createTempFile("andsv-export-test", ".db")
        try {
            tmp.writeBytes(bytes)
            SQLiteDatabase.openDatabase(tmp.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val ids = ArrayList<String>()
                db.rawQuery("SELECT client_id FROM outbox ORDER BY id ASC", null).use { c ->
                    while (c.moveToNext()) ids.add(c.getString(0))
                }
                return ids
            }
        } finally {
            tmp.delete()
        }
    }
}
