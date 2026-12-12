package com.andsv.parent

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class ChatSyncTest {
    private lateinit var db: LocalDb

    private fun item(
        id: String,
        capturedAt: String = "2026-12-10T10:00:00Z",
        app: String = "com.whatsapp",
    ) = MessageItem(
        id = id,
        app = app,
        conversation = "Preshy",
        sender = "Preshy",
        text = "msg $id",
        source = "chat",
        direction = "in",
        capturedAt = capturedAt,
        receivedAt = "2026-12-10T10:00:01Z",
    )

    private fun page(events: List<MessageItem>, nextBefore: String?, nextBeforeId: String?) =
        EventPage(events, nextBefore, nextBeforeId)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.deleteDatabase("andsv_parent.db")
        db = LocalDb(context)
    }

    @Test
    fun loadAllStoresEveryPageAndReachesEnd() = runBlocking {
        val pages = listOf(
            page(listOf(item("1"), item("2")), "2026-12-10T10:00:00Z", "2"),
            page(listOf(item("3")), null, null),
        )
        var calls = 0
        val sync = ChatSync(
            fetchPage = { _, _ -> pages[calls++] },
            db = db, server = "aws", deviceId = "device-g",
        )
        val result = sync.loadAll(dayStart = null)
        assertEquals(3L, result.loadedTotal)
        assertEquals(2, result.batches)
        assertTrue(result.endReached)
        assertFalse(result.stoppedEarly)
        assertEquals(3L, db.countEvents("aws", "device-g", "message"))
    }

    @Test
    fun samePageTwiceStoresOnce() = runBlocking {
        val same = page(listOf(item("1"), item("2")), null, null)
        val sync = ChatSync(
            fetchPage = { _, _ -> same },
            db = db, server = "aws", deviceId = "device-g",
        )
        sync.loadAll(dayStart = null)
        sync.loadAll(dayStart = null)
        assertEquals(2L, db.countEvents("aws", "device-g", "message"))
    }

    @Test
    fun resumesFromSavedCursorAfterError() = runBlocking {
        var firstRunCalls = 0
        val failing = ChatSync(
            fetchPage = { _, _ ->
                firstRunCalls++
                if (firstRunCalls == 1) {
                    page(listOf(item("1")), "2026-12-10T10:00:00Z", "1")
                } else {
                    throw RuntimeException("network down")
                }
            },
            db = db, server = "aws", deviceId = "device-g",
        )
        val first = failing.loadAll(dayStart = null)
        assertEquals("network down", first.error)
        assertEquals(1L, db.countEvents("aws", "device-g", "message"))
        // The cursor was saved, so the second run continues from page two, not page one.
        var secondRunCalls = 0
        val resuming = ChatSync(
            fetchPage = { before, _ ->
                secondRunCalls++
                check(before == "2026-12-10T10:00:00Z") { "resumed from $before, not the saved cursor" }
                page(listOf(item("2")), null, null)
            },
            db = db, server = "aws", deviceId = "device-g",
        )
        val second = resuming.loadAll(dayStart = null)
        assertTrue(second.endReached)
        assertEquals(2L, db.countEvents("aws", "device-g", "message"))
    }

    @Test
    fun stopsAtDayBound() = runBlocking {
        var calls = 0
        val sync = ChatSync(
            fetchPage = { _, _ ->
                calls++
                if (calls == 1) {
                    page(
                        listOf(
                            item("1", "2026-12-10T10:00:00Z"),
                            item("2", "2026-12-09T23:00:00Z"),
                        ),
                        "2026-12-09T23:00:00Z", "2",
                    )
                } else {
                    page(listOf(item("3", "2026-12-08T10:00:00Z")), null, null)
                }
            },
            db = db, server = "aws", deviceId = "device-g",
        )
        val result = sync.loadAll(dayStart = Instant.parse("2026-12-10T00:00:00Z"))
        assertEquals(1, calls)
        assertFalse(result.endReached)
        assertEquals(2L, db.countEvents("aws", "device-g", "message"))
    }

    @Test
    fun cancelledMidRunKeepsWhatWasSaved() = runBlocking {
        // A fetcher that keeps returning the same page: cancelling must keep page one.
        // Wait for the first page to actually be saved (via onProgress) before
        // cancelling — a fixed wall-clock delay is not proof a page was saved,
        // and on a slow runner the first fetch can still be in flight.
        val firstPageSaved = CompletableDeferred<Unit>()
        val hanging = ChatSync(
            fetchPage = { _, _ ->
                delay(50)
                page(listOf(item("1")), "2026-12-10T10:00:00Z", "1")
            },
            db = db, server = "aws", deviceId = "device-g",
        )
        val job = launch {
            hanging.loadAll(dayStart = null) { _, batches, _ ->
                if (batches >= 1) firstPageSaved.complete(Unit)
            }
        }
        withTimeout(10_000) { firstPageSaved.await() }
        job.cancel()
        job.join()
        assertEquals(1L, db.countEvents("aws", "device-g", "message"))
        val state = db.getSyncState("aws", "device-g", "message", "chat")
        assertTrue(state != null && !state.done)
        assertEquals("2026-12-10T10:00:00Z", state!!.nextBefore)
    }

    @Test
    fun notificationSyncKeepsSeparateStateFromChat() = runBlocking {
        val chatSync = ChatSync(
            fetchPage = { _, _ -> page(listOf(item("c1")), null, null) },
            db = db, server = "aws", deviceId = "device-g",
        )
        val alertSync = ChatSync(
            fetchPage = { _, _ ->
                page(listOf(item("a1").copy(source = "notification")), null, null)
            },
            db = db, server = "aws", deviceId = "device-g", source = "notification",
        )
        chatSync.loadAll(dayStart = null)
        alertSync.loadAll(dayStart = null)
        assertEquals(1L, db.countEvents("aws", "device-g", "message", "chat"))
        assertEquals(1L, db.countEvents("aws", "device-g", "message", "notification"))
        assertEquals(2L, db.countEvents("aws", "device-g", "message"))
        // The Chats list still shows only the chat; the Alerts feed only the alert.
        assertEquals(1, db.conversations("aws", "device-g", null, null, null).size)
        val alerts = db.alertMessages("aws", "device-g", null, null)
        assertEquals(1, alerts.size)
        assertEquals("a1", alerts[0].id)
        // Each sync has its own saved cursor.
        assertTrue(db.getSyncState("aws", "device-g", "message", "chat")!!.done)
        assertTrue(db.getSyncState("aws", "device-g", "message", "notification")!!.done)
    }
}
