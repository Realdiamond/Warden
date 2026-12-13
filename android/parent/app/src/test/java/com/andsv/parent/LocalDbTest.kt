package com.andsv.parent

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class LocalDbTest {
    private lateinit var db: LocalDb

    private fun event(
        id: String,
        app: String = "com.whatsapp",
        conversation: String = "Preshy",
        sender: String = "Preshy",
        text: String = "hello",
        capturedAt: String = "2026-12-10T16:51:46Z",
        deviceId: String = "device-g",
        server: String = "aws",
        source: String = "chat",
    ) = LocalDb.StoredEvent(
        server = server,
        deviceId = deviceId,
        id = id,
        kind = "message",
        source = source,
        app = app,
        conversation = conversation,
        sender = sender,
        text = text,
        direction = "in",
        capturedAt = capturedAt,
        receivedAt = "2026-12-10T17:02:30Z",
    )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.deleteDatabase("andsv_parent.db")
        db = LocalDb(context)
    }

    @Test
    fun insertAndCountRoundTrip() {
        db.upsertEvents(listOf(event("1"), event("2")))
        assertEquals(2L, db.countEvents("aws", "device-g", "message"))
    }

    @Test
    fun sameEventStoredOnce() {
        db.upsertEvents(listOf(event("1"), event("1"), event("1")))
        assertEquals(1L, db.countEvents("aws", "device-g", "message"))
    }

    @Test
    fun conversationsGroupedNewestFirst() {
        db.upsertEvents(
            listOf(
                event("1", conversation = "Preshy", capturedAt = "2026-12-10T16:51:46Z"),
                event("2", conversation = "Preshy", capturedAt = "2026-12-10T16:51:50Z"),
                event("3", conversation = "Mum", capturedAt = "2026-12-09T10:00:00Z"),
            ),
        )
        val rows = db.conversations("aws", "device-g", null, null, null)
        assertEquals(2, rows.size)
        assertEquals("Preshy", rows[0].conversation)
        assertEquals(2L, rows[0].count)
        assertEquals("Mum", rows[1].conversation)
    }

    @Test
    fun conversationsPagedPast500() {
        // The old hard cap of 500 hid every older conversation with no way
        // past it. The list is paged now: 501 conversations come back as
        // 500 + 1, and the count says 501.
        val base = Instant.parse("2026-12-10T00:00:00Z")
        val events = (0..500).map { i ->
            event(
                id = "c$i",
                conversation = "Conv-%03d".format(i),
                capturedAt = base.plusSeconds(i.toLong()).toString(),
            )
        }
        db.upsertEvents(events)
        assertEquals(501L, db.countConversationsForApps("aws", "device-g", null, null, null))
        val page1 = db.conversations("aws", "device-g", null, null, null, limit = 500, offset = 0)
        assertEquals(500, page1.size)
        assertEquals("Conv-500", page1[0].conversation)
        val page2 = db.conversations("aws", "device-g", null, null, null, limit = 500, offset = 500)
        assertEquals(1, page2.size)
        assertEquals("Conv-000", page2[0].conversation)
    }

    @Test
    fun allMessengerMessagesRowFirstAndThreadShowsAll() {
        // Messenger chats saved under junk screen labels are still listed
        // separately underneath, and the combined row on top gathers them
        // all together — without merging the saved data.
        db.upsertEvents(
            listOf(
                event("m1", app = "com.facebook.orca", conversation = "Close conversation", sender = "Close conversation", text = "first", capturedAt = "2026-12-10T10:00:00Z"),
                event("m2", app = "com.facebook.orca", conversation = "Thread details", sender = "Thread details", text = "second", capturedAt = "2026-12-10T11:00:00Z"),
                event("m3", app = "com.facebook.orca", conversation = "Close conversation", sender = "Close conversation", text = "third", capturedAt = "2026-12-10T12:00:00Z"),
                event("w1", app = "com.whatsapp", conversation = "Preshy", sender = "Preshy", text = "hi", capturedAt = "2026-12-10T13:00:00Z"),
            ),
        )
        val rows = db.conversations("aws", "device-g", null, null, null)
        assertEquals(4, rows.size)
        assertEquals(LocalDb.ALL_MESSENGER_CONVERSATION, rows[0].conversation)
        assertEquals(3L, rows[0].count)
        assertEquals("2026-12-10T12:00:00Z", rows[0].lastCapturedAt)
        assertEquals("third", rows[0].lastText)
        // The junk-named conversations are still there, separate.
        assertEquals("Preshy", rows[1].conversation)
        assertEquals("Close conversation", rows[2].conversation)
        assertEquals(2L, rows[2].count)
        assertEquals("Thread details", rows[3].conversation)
        assertEquals(4L, db.countConversationsForApps("aws", "device-g", null, null, null))
        // Opening the combined row shows every Messenger message, oldest first.
        val thread = db.messages("aws", "device-g", "com.facebook.orca", LocalDb.ALL_MESSENGER_CONVERSATION, null, null, null)
        assertEquals(3, thread.size)
        assertEquals("first", thread[2].text)
        assertEquals("second", thread[1].text)
        assertEquals("third", thread[0].text)
    }

    @Test
    fun allMessengerMessagesRowAbsentWithoutMessenger() {
        db.upsertEvents(listOf(event("1", conversation = "Preshy")))
        val rows = db.conversations("aws", "device-g", null, null, null)
        assertEquals(1, rows.size)
        assertEquals("Preshy", rows[0].conversation)
        assertEquals(1L, db.countConversationsForApps("aws", "device-g", null, null, null))
    }

    @Test
    fun lastMessageRespectsDayFilterAndSearch() {
        // The row's time and preview must come from the same message: with a
        // day filter they come from the newest message inside the filter, and
        // with a search word from the newest message matching the word — not
        // from the newest message overall.
        db.upsertEvents(
            listOf(
                event("1", text = "old text", capturedAt = "2026-12-02T10:00:00Z"),
                event("2", text = "new text", capturedAt = "2026-12-10T10:00:00Z"),
            ),
        )
        val today = db.conversations("aws", "device-g", null, "2026-12-10T00:00:00Z", null)
        assertEquals(1, today.size)
        assertEquals("2026-12-10T10:00:00Z", today[0].lastCapturedAt)
        assertEquals("new text", today[0].lastText)
        val searched = db.conversations("aws", "device-g", null, null, "old text")
        assertEquals(1, searched.size)
        assertEquals("2026-12-02T10:00:00Z", searched[0].lastCapturedAt)
        assertEquals("old text", searched[0].lastText)
    }

    @Test
    fun oldestSavedEventReturnsOldest() {
        assertNull(db.oldestSavedEvent("aws", "device-g", "message", "chat"))
        db.upsertEvents(
            listOf(
                event("1", capturedAt = "2026-12-10T12:00:00Z"),
                event("2", capturedAt = "2026-12-09T10:00:00Z"),
                event("3", capturedAt = "2026-12-10T09:00:00Z"),
            ),
        )
        val oldest = db.oldestSavedEvent("aws", "device-g", "message", "chat")
        assertEquals(Pair("2026-12-09T10:00:00Z", "2"), oldest)
    }

    @Test
    fun searchFindsTextSenderAndConversation() {
        db.upsertEvents(
            listOf(
                event("1", conversation = "Preshy", sender = "Preshy", text = "see you soon"),
                event("2", conversation = "Mum", sender = "Mum", text = "call me"),
                event("3", conversation = "Group", sender = "Ada", text = "Preshy is coming"),
            ),
        )
        assertEquals(2, db.conversations("aws", "device-g", null, null, "Preshy").size)
        assertEquals(1, db.conversations("aws", "device-g", null, null, "call me").size)
        assertEquals(0, db.conversations("aws", "device-g", null, null, "nope-not-there").size)
    }

    @Test
    fun searchRespectsAppFilter() {
        db.upsertEvents(
            listOf(
                event("1", app = "com.whatsapp", conversation = "Preshy"),
                event("2", app = "com.zhiliaoapp.musically", conversation = "Preshy"),
            ),
        )
        assertEquals(
            1,
            db.conversations("aws", "device-g", "com.whatsapp", null, "Preshy").size,
        )
        assertEquals(
            2,
            db.conversations("aws", "device-g", null, null, "Preshy").size,
        )
    }

    @Test
    fun inChatSearchIgnoresDayFilter() {
        db.upsertEvents(
            listOf(
                event("1", text = "birthday cake", capturedAt = "2026-12-02T10:00:00Z"),
                event("2", text = "hello", capturedAt = "2026-12-10T10:00:00Z"),
            ),
        )
        val found = db.messages(
            "aws", "device-g", "com.whatsapp", "Preshy",
            dayStart = "2026-12-10T00:00:00Z", query = "birthday", before = null,
        )
        assertEquals(1, found.size)
        assertEquals("1", found[0].id)
    }

    @Test
    fun searchWordKeptPerApp() {
        db.putSearchWord("aws", "device-g", "com.whatsapp", "Preshy")
        db.putSearchWord("aws", "device-g", "com.zhiliaoapp.musically", "odk")
        assertEquals("Preshy", db.searchWordFor("aws", "device-g", "com.whatsapp"))
        assertEquals("odk", db.searchWordFor("aws", "device-g", "com.zhiliaoapp.musically"))
        assertEquals("", db.searchWordFor("aws", "device-g", "com.telegram"))
    }

    @Test
    fun hasEventFindsSavedEventOnly() {
        db.upsertEvents(listOf(event("1")))
        assertTrue(db.hasEvent("aws", "device-g", "1"))
        assertFalse(db.hasEvent("aws", "device-g", "2"))
        assertFalse(db.hasEvent("cloudflare", "device-g", "1"))
    }

    @Test
    fun clearSyncStateForgetsCursorAndDone() {
        db.putSyncState(
            "aws", "device-g", "message", "chat",
            LocalDb.SyncState("2026-12-09T00:00:00Z", "evt-9", true),
        )
        db.clearSyncState("aws", "device-g", "message", "chat")
        assertNull(db.getSyncState("aws", "device-g", "message", "chat"))
    }

    @Test
    fun clearSyncStateForKindClearsChatAndAlerts() {
        db.putSyncState(
            "aws", "device-g", "message", "chat",
            LocalDb.SyncState("2026-12-09T00:00:00Z", "evt-9", true),
        )
        db.putSyncState(
            "aws", "device-g", "message", "notification",
            LocalDb.SyncState("2026-12-09T00:00:00Z", "evt-9", true),
        )
        db.clearSyncStateForKind("aws", "device-g", "message")
        assertNull(db.getSyncState("aws", "device-g", "message", "chat"))
        assertNull(db.getSyncState("aws", "device-g", "message", "notification"))
    }

    @Test
    fun syncStateRoundTrip() {
        assertNull(db.getSyncState("aws", "device-g", "message", "chat"))
        db.putSyncState(
            "aws", "device-g", "message", "chat",
            LocalDb.SyncState("2026-12-09T00:00:00Z", "evt-9", false),
        )
        val state = db.getSyncState("aws", "device-g", "message", "chat")
        assertNotNull(state)
        assertEquals("2026-12-09T00:00:00Z", state!!.nextBefore)
        assertEquals("evt-9", state.nextBeforeId)
        assertFalse(state.done)
    }

    @Test
    fun eraseRemovesOnlyThatServerAndDevice() {
        db.upsertEvents(
            listOf(
                event("1", deviceId = "device-g", server = "aws"),
                event("2", deviceId = "device-a", server = "aws"),
                event("3", deviceId = "device-g", server = "cloudflare"),
            ),
        )
        db.putSearchWord("aws", "device-g", "com.whatsapp", "Preshy")
        db.erase("aws", "device-g")
        assertEquals(0L, db.countEvents("aws", "device-g"))
        assertEquals(1L, db.countEvents("aws", "device-a"))
        assertEquals(1L, db.countEvents("cloudflare", "device-g"))
        assertEquals("", db.searchWordFor("aws", "device-g", "com.whatsapp"))
    }

    @Test
    fun signOutDoesNotDeleteSavedCopy() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = Store(context)
        db.upsertEvents(listOf(event("1"), event("2")))
        store.token = "jwt-123"
        store.signOut()
        assertNull(store.token)
        assertFalse(store.isLoggedIn)
        assertEquals(2L, db.countEvents("aws", "device-g", "message"))
    }

    @Test
    fun messagesPageNewestFirstAndOlder() {        db.upsertEvents(
            listOf(
                event("1", capturedAt = "2026-12-10T10:00:00Z"),
                event("2", capturedAt = "2026-12-10T11:00:00Z"),
                event("3", capturedAt = "2026-12-10T12:00:00Z"),
            ),
        )
        val page1 = db.messages(
            "aws", "device-g", "com.whatsapp", "Preshy", null, null, null, limit = 2,
        )
        assertEquals(listOf("3", "2"), page1.map { it.id })
        val oldest = page1.last()
        val page2 = db.messages(
            "aws", "device-g", "com.whatsapp", "Preshy", null, null,
            before = "${oldest.capturedAt}|${oldest.id}", limit = 2,
        )
        assertEquals(listOf("1"), page2.map { it.id })
    }

    @Test
    fun countEventsRespectsSource() {
        db.upsertEvents(
            listOf(
                event("1", source = "chat"),
                event("2", source = "notification"),
                event("3", source = "notification"),
            ),
        )
        assertEquals(1L, db.countEvents("aws", "device-g", "message", "chat"))
        assertEquals(2L, db.countEvents("aws", "device-g", "message", "notification"))
        assertEquals(3L, db.countEvents("aws", "device-g", "message"))
    }

    @Test
    fun countSinceCountsOnlyFromThatDay() {
        db.upsertEvents(
            listOf(
                event("1", source = "chat", capturedAt = "2026-12-09T23:00:00Z"),
                event("2", source = "chat", capturedAt = "2026-12-10T00:00:00Z"),
                event("3", source = "chat", capturedAt = "2026-12-10T10:00:00Z"),
            ),
        )
        assertEquals(2L, db.countSince("aws", "device-g", "message", "chat", "2026-12-10T00:00:00Z"))
        assertEquals(
            0L,
            db.countSince("aws", "device-g", "message", "notification", "2026-12-10T00:00:00Z"),
        )
    }

    @Test
    fun alertMessagesReturnsOnlyNotificationsNewestFirst() {
        db.upsertEvents(
            listOf(
                event("1", source = "chat", text = "chat hello", capturedAt = "2026-12-10T10:00:00Z"),
                event("2", source = "notification", text = "alert one", capturedAt = "2026-12-10T11:00:00Z"),
                event("3", source = "notification", text = "alert two", capturedAt = "2026-12-10T12:00:00Z"),
            ),
        )
        val rows = db.alertMessages("aws", "device-g", null, null)
        assertEquals(listOf("3", "2"), rows.map { it.id })
        assertEquals(1, db.alertMessages("aws", "device-g", "alert one", null).size)
        assertEquals(0, db.alertMessages("aws", "device-g", "chat hello", null).size)
        val page1 = db.alertMessages("aws", "device-g", null, null, limit = 1)
        assertEquals(listOf("3"), page1.map { it.id })
        val oldest = page1.last()
        val page2 = db.alertMessages(
            "aws", "device-g", null, "${oldest.capturedAt}|${oldest.id}", limit = 1,
        )
        assertEquals(listOf("2"), page2.map { it.id })
    }
}
