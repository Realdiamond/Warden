package com.andsv.child

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The unknown-chat safety net: a missing conversation title must never lose messages again.
 * These tests cover the pure session/label rules; the Android-side wiring (composer detection
 * in the accessibility tree) is exercised on a real device, not here.
 */
class UnknownChatTest {
    // 2026-12-07 03:02 / 03:03 / 03:08 Africa/Lagos, as epoch millis.
    private val t0302 = 1796608920L * 1000
    private val t0303 = 1796608980L * 1000
    private val t0308 = 1796609280L * 1000
    private val lagos = ZoneId.of("Africa/Lagos")

    @Test
    fun unknownLabelIncludesDateAndTime() {
        val sessions = UnknownChatSessions(lagos)
        assertEquals("Unknown chat · 7 Dec 03:02", sessions.labelFor("com.whatsapp", t0302))
    }

    @Test
    fun unknownLabelStaysStableWithinAGap() {
        val sessions = UnknownChatSessions(lagos)
        val first = sessions.labelFor("com.whatsapp", t0302)
        assertEquals(first, sessions.labelFor("com.whatsapp", t0303))
    }

    @Test
    fun unknownLabelSplitsAfterFiveMinuteGap() {
        val sessions = UnknownChatSessions(lagos)
        val first = sessions.labelFor("com.whatsapp", t0302)
        val second = sessions.labelFor("com.whatsapp", t0308)
        assertNotEquals(first, second)
        assertEquals("Unknown chat · 7 Dec 03:08", second)
    }

    @Test
    fun unknownLabelSplitsOnAppChange() {
        val sessions = UnknownChatSessions(lagos)
        val first = sessions.labelFor("com.whatsapp", t0302)
        val second = sessions.labelFor("com.facebook.orca", t0303)
        assertNotEquals(first, second)
    }

    @Test
    fun shouldSaveUnknownNeedsComposerAndLines() {
        assertTrue(UnknownChatSessions.shouldSaveUnknown(hasComposer = true, lineCount = 5))
        // No composer: a chat list, feed or settings page — its rows are not messages.
        assertFalse(UnknownChatSessions.shouldSaveUnknown(hasComposer = false, lineCount = 20))
        // Barely any lines: nothing worth saving, even with a composer.
        assertFalse(UnknownChatSessions.shouldSaveUnknown(hasComposer = true, lineCount = 3))
        assertFalse(UnknownChatSessions.shouldSaveUnknown(hasComposer = false, lineCount = 0))
    }

    @Test
    fun titledDedupKeyIsUnchanged() {
        // The titled path must keep the exact key it always had: same text + same in-app
        // time + same chat = the same message.
        assertEquals(
            "com.whatsapp|Ada|in|hello|12:43 p.m.",
            UnknownChatSessions.dedupBaseKey("com.whatsapp", "Ada", "in", "hello", "12:43 p.m."),
        )
        assertEquals(
            "com.whatsapp|Ada|out|ok|",
            UnknownChatSessions.dedupBaseKey("com.whatsapp", "Ada", "out", "ok", null),
        )
    }

    @Test
    fun unknownDedupKeyIgnoresSessionLabel() {
        // The same visible screen re-read after a session rolls over must not be sent twice:
        // untitled lines key on a fixed placeholder, not the session label.
        val first = UnknownChatSessions.dedupBaseKey(
            "com.whatsapp", UnknownChatSessions.UNKNOWN_KEY, "in", "hello", "12:43 p.m.",
        )
        val second = UnknownChatSessions.dedupBaseKey(
            "com.whatsapp", UnknownChatSessions.UNKNOWN_KEY, "in", "hello", "12:43 p.m.",
        )
        assertEquals(first, second)
        // ...while two different titled chats still stay distinct.
        assertNotEquals(
            first,
            UnknownChatSessions.dedupBaseKey("com.whatsapp", "Ada", "in", "hello", "12:43 p.m."),
        )
    }

    @Test
    fun unknownAndTitledKeysDifferForSameMessage() {
        // Documents the known gap the server merge will close: a message first saved as
        // unknown and later re-read with its real title has a different de-dup key, so the
        // phone sends it again and the server stores a second copy until the merge lands.
        val unknown = UnknownChatSessions.dedupBaseKey(
            "com.whatsapp", UnknownChatSessions.UNKNOWN_KEY, "in", "hello", "12:43 p.m.",
        )
        val titled = UnknownChatSessions.dedupBaseKey(
            "com.whatsapp", "Ada", "in", "hello", "12:43 p.m.",
        )
        assertNotEquals(unknown, titled)
    }
}
