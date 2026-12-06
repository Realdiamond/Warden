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
    private const val MAX = 60
    /** Maximum entries any single tag can occupy, so a noisy tag can't drown out the rest. */
    private const val TAG_CAP = 8
    private val lock = Any()
    private val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
    /** Everything after the "yyyy-MM-dd HH:mm:ss " timestamp, including the "[server]" marker
     *  when present ("[aws] sync: …"). Old lines without a marker return the bare "tag: …". */
    private fun afterTimestamp(line: String): String = line.substringAfter(' ').substringAfter(' ')

    /** Server this line belongs to: a signed-list server id ("cloudflare"/"aws") or "phone"
     *  for on-device lines that aren't tied to one server. The dashboard splits the log
     *  by this marker, so a Cloudflare failure never hides among AWS lines. */
    fun log(context: Context, tag: String, msg: String, server: String = "phone") {
        try {
            synchronized(lock) {
                val store = Store(context)
                val body = msg.take(160)
                val line = "${fmt.format(Instant.now())} [$server] $tag: $body"
                val cur = store.diagLog.toMutableList()
                // Collapse an identical earlier line (same server + tag + text) into this fresh
                // one, so a repeating heartbeat (e.g. "scan: found=0 …" every cycle) just
                // refreshes its time instead of filling the log with copies.
                val suffix = "[$server] $tag: $body"
                cur.removeAll { afterTimestamp(it) == suffix }
                cur.add(line)
                // Evict oldest entries of THIS server+tag first when it's over its per-tag cap,
                // keeping diversity — a chatty tag (e.g. "chat: no title") no longer drowns
                // media/crash lines.
                val tagPrefix = "[$server] $tag:"
                val tagCount = cur.count { afterTimestamp(it).startsWith(tagPrefix) }
                if (tagCount > TAG_CAP) {
                    val iter = cur.iterator()
                    var removed = 0
                    val excess = tagCount - TAG_CAP
                    while (iter.hasNext() && removed < excess) {
                        if (afterTimestamp(iter.next()).startsWith(tagPrefix)) {
                            iter.remove(); removed++
                        }
                    }
                }
                // Then the global cap as before.
                while (cur.size > MAX) cur.removeAt(0)
                store.diagLog = cur
            }
        } catch (_: Throwable) {
            // diagnostics must never cause a problem of their own
        }
    }
}
