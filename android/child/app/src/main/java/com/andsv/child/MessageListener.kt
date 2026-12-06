package com.andsv.child

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.Collections

/**
 * Captures incoming message notifications (sender + text) from common messaging apps and reports
 * them as `message` events. This is the realistic on-device technique for "see messages": it reads
 * notifications as they arrive, not full chat history or outgoing messages. Message text is a
 * sensitive kind and is encrypted at rest by the API.
 *
 * Requires the user to grant "Notification access" (the pairing screen links to it).
 */
class MessageListener : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var store: Store

    // Bounded set of recently-sent fingerprints so re-posted notifications aren't duplicated.
    private val recent: MutableSet<String> = Collections.newSetFromMap(
        object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
                size > 300
        },
    )

    // Notification keys for calls we've already logged. A call's notification updates in place
    // (ringing -> ongoing) under one key, so we log it once; when the call ends the notification is
    // removed (onNotificationRemoved) and the key is cleared, so the next call logs again.
    private val callSeen: MutableSet<String> = Collections.newSetFromMap(
        object : LinkedHashMap<String, Boolean>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
                size > 200
        },
    )

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        alive = true
    }

    override fun onListenerDisconnected() {
        alive = false
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        alive = false
        scope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // A system callback: any uncaught exception here would crash the whole app, so never throw.
        try {
            if (!store.hasAnyPairedDestination) return
            val pkg = sbn.packageName ?: return
            if (pkg == packageName || pkg !in MESSAGING_APPS) return

            // Skip WhatsApp's "N new messages" roll-up summary notifications.
            if ((sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

            val extras = sbn.notification.extras ?: return
            val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            // Messenger and others use MessagingStyle: the real messages live in EXTRA_MESSAGES,
            // while EXTRA_TEXT may be empty or a summary. Capture each styled message with its
            // own sender and timestamp (timestamp in the dedup key keeps legitimate repeats).
            val styled = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            if (!styled.isNullOrEmpty()) {
                for (item in styled) {
                    val b = item as? android.os.Bundle ?: continue
                    val mText = b.getCharSequence("text")?.toString()?.trim()
                    if (mText.isNullOrBlank() || NOISE.matches(mText)) continue
                    val mSender = b.getCharSequence("sender")?.toString() ?: sender
                    val mTime = b.getLong("time", sbn.postTime)
                    val isNew = synchronized(recent) { recent.add("$pkg|$mSender|$mText|$mTime") }
                    if (!isNew) continue
                    lastCaptureAtMs = System.currentTimeMillis()
                    val capturedAt = Instant.ofEpochMilli(if (mTime > 0) mTime else System.currentTimeMillis()).toString()
                    scope.launch {
                        EventSink.message(applicationContext, pkg, mSender, mText, capturedAt, source = "notification")
                    }
                }
                return
            }
            val text = (extras.getCharSequence(Notification.EXTRA_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString()?.trim()

            // In-app (VoIP) calls — WhatsApp, Messenger, etc. — never reach Android's system call log,
            // so the only way to log them is from their notifications. Detect and record them as
            // `call` events (tagged with the app), before the message path. Logged once per call via
            // the notification key, cleared when the call notification is removed (call ended).
            val dir = callDirection(sbn.notification.category, text)
            if (dir != null) {
                val key = sbn.key ?: "$pkg|$sender|$dir"
                synchronized(callSeen) { if (!callSeen.add(key)) return }
                val capturedAt = Instant.now().toString()
                lastCaptureAtMs = System.currentTimeMillis()
                scope.launch {
                    EventSink.call(applicationContext, null, sender, dir, 0, capturedAt, app = pkg)
                }
                return
            }

            if (text.isNullOrBlank() || NOISE.matches(text)) return

            // De-duplicate: WhatsApp re-posts the same notification as a chat updates.
            synchronized(recent) {
                if (!recent.add("$pkg|$sender|$text|${sbn.postTime}")) return
            }

            val capturedAt = Instant.now().toString()
            lastCaptureAtMs = System.currentTimeMillis()
            scope.launch {
                EventSink.message(applicationContext, pkg, sender, text, capturedAt, source = "notification")
            }
        } catch (_: Throwable) {
            // Ignore a single odd notification rather than crashing.
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        try {
            synchronized(callSeen) { callSeen.remove(sbn.key) }
        } catch (_: Throwable) {
            // ignore
        }
        super.onNotificationRemoved(sbn)
    }

    /**
     * If this notification is an in-app call, return its direction ("missed"/"in"/"out"); otherwise
     * null. Ringing-only ("Incoming…") notifications return null so we wait for the terminal state
     * (Missed, or Ongoing when answered) and don't double-log. Text matching is best-effort across
     * app/locale wording and is refined against real devices.
     */
    private fun callDirection(category: String?, text: String?): String? {
        val t = text?.lowercase()?.trim() ?: ""
        val isCall = category == Notification.CATEGORY_CALL || CALL_RE.containsMatchIn(t)
        if (!isCall) return null
        return when {
            t.contains("missed") -> "missed"
            t.contains("incoming") -> null // ringing; wait for the terminal state
            t.isEmpty() && category == Notification.CATEGORY_CALL -> null // ringing, no text yet
            t.contains("outgoing") -> "outgoing"
            else -> "incoming" // ongoing / answered / generic call notification
        }
    }

    companion object {
        // Whether the notification listener is actually bound and running (Samsung can kill it while
        // the permission still shows "on"), and when it last captured something.
        @Volatile
        var alive = false

        // Call-notification wording we recognise (voice/video/missed/ongoing call, "calling…").
        private val CALL_RE = Regex(
            "(voice call|video call|missed call|incoming call|ongoing call|calling)",
            RegexOption.IGNORE_CASE,
        )

        @Volatile
        var lastCaptureAtMs = 0L

        // WhatsApp/others post summary texts like "3 new messages" — not real content.
        private val NOISE = Regex(
            "^(\\d+ new messages?|\\d+ messages? from \\d+ chats?|checking for new messages\\.?|you have new messages|new message)$",
            RegexOption.IGNORE_CASE,
        )

        private val MESSAGING_APPS = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "com.facebook.orca",
            "com.instagram.android",
            "com.google.android.apps.messaging",
            "com.android.messaging",
            "com.android.mms",
            "com.snapchat.android",
            "com.discord",
            "com.viber.voip",
        )
    }
}
