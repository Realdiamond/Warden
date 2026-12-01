package com.andsv.child

import android.content.Context
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.Instant

/**
 * A tiny on-device diagnostic log. The app swallows most errors to stay crash-proof, which keeps it
 * alive but makes "why isn't X capturing on this phone?" hard to answer. This keeps the last ~40
 * notable events/problems (permission missing, upload rejected, no media found, …) so they can be
 * read on the phone's error screen AND reported to the dashboard — turning guesswork into a glance.
 *
 * Non-sensitive by design: log reasons and counts, never message text, file contents or numbers.
 */
object Diag {
    private const val MAX = 40
    private val lock = Any()
    private val fmt = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

    fun log(context: Context, tag: String, msg: String) {
        try {
            synchronized(lock) {
                val store = Store(context)
                val line = "${fmt.format(Instant.now())} $tag: ${msg.take(160)}"
                val cur = store.diagLog.toMutableList()
                cur.add(line)
                while (cur.size > MAX) cur.removeAt(0)
                store.diagLog = cur
            }
        } catch (_: Throwable) {
            // diagnostics must never cause a problem of their own
        }
    }
}
