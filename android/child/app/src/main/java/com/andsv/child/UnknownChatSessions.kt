package com.andsv.child

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Sessions for on-screen chats whose conversation title the reader could not find.
 *
 * The reader used to drop a whole screen when it could not name the conversation — that one
 * gate lost a full night of WhatsApp chats. Now an untitled screen is saved under a session
 * label instead ("Unknown chat · 7 Dec 03:02"), so nothing is silently lost. Sessions split
 * when the app changes or nothing is captured for over [SESSION_GAP_MS], so two different
 * chats do not mix into one pile (a rapid switch between two chats inside one session still
 * can — without a title there is nothing to tell them apart).
 *
 * No guessing: an untitled capture is never filed under the last known title, so a message
 * can never be attributed to the wrong person. It stays unknown until a real title is seen.
 *
 * The de-dup key for an untitled line uses a fixed placeholder instead of the session label,
 * so the same visible screen re-read after a session rolls over is not sent twice. The
 * session label itself is only what the dashboard groups by.
 */
class UnknownChatSessions(
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private var lastPkg: String? = null
    private var lastEventMs: Long = 0L
    private var sessionLabel: String? = null

    private val labelFmt = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH).withZone(zone)

    /**
     * The conversation label for an untitled capture in [pkg] at [nowMs], starting a new
     * session when the app changed or nothing was captured for over [SESSION_GAP_MS].
     */
    fun labelFor(pkg: String, nowMs: Long): String {
        val cur = sessionLabel
        if (cur != null && pkg == lastPkg && nowMs - lastEventMs <= SESSION_GAP_MS) {
            lastEventMs = nowMs
            return cur
        }
        lastPkg = pkg
        lastEventMs = nowMs
        val label = "Unknown chat · ${labelFmt.format(Instant.ofEpochMilli(nowMs))}"
        sessionLabel = label
        return label
    }

    companion object {
        /** A gap longer than this with no reader events starts a new unknown session. */
        const val SESSION_GAP_MS = 5 * 60 * 1000L
        /** Minimum on-screen lines before an untitled screen is worth saving. */
        const val MIN_LINES = 4
        /** Fixed stand-in for the conversation name in de-dup keys of untitled lines. */
        const val UNKNOWN_KEY = "Unknown chat"

        /**
         * Save an untitled screen only when it looks like an open conversation: a message
         * composer at the bottom of the screen and more than a couple of lines. Without the
         * composer the screen is a chat list, feed or settings page, whose rows are not
         * messages — saving those was the junk the title gate used to keep out.
         */
        fun shouldSaveUnknown(hasComposer: Boolean, lineCount: Int): Boolean =
            hasComposer && lineCount >= MIN_LINES

        /**
         * The de-dup key for one captured line: same text + same in-app time + same chat =
         * the same message. Kept here so the rule is tested in one place and the titled
         * path never drifts from it. Untitled lines pass [UNKNOWN_KEY] as the chat name.
         */
        fun dedupBaseKey(
            pkg: String,
            chatName: String,
            direction: String,
            lineKey: String,
            appTime: String?,
        ): String = "$pkg|$chatName|$direction|$lineKey|${appTime ?: ""}"
    }
}
