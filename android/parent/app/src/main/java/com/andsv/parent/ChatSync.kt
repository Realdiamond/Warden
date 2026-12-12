package com.andsv.parent

import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.yield
import kotlin.coroutines.coroutineContext

/**
 * Loads chat messages from one server into the phone's local database, a page at a time,
 * and keeps going until the server has nothing more — the native version of the dashboard's
 * "Load all messages" button. Each finished page is saved before the next one starts, and
 * the paging cursor is saved with it, so leaving the app, reloading, or stopping and
 * tapping again resumes where it stopped instead of starting over.
 *
 * The saved copy is keyed by server + device, so the Cloudflare copy and the AWS copy
 * never mix: each server can only keep its own list.
 *
 * There is deliberately NO page cap and NO storage cap here. The phone's own storage
 * is the only limit, and nothing else is allowed to stop a load early: "All days"
 * means everything on the server for this device, however many pages that takes.
 *
 * Why the old version stopped at 11,500 and said "end of the list": Api.eventsPage
 * used to return an empty page with a null cursor on any failed request, and this
 * class treated a null cursor as "the server is exhausted" and saved done = true.
 * One failed page — a network drop, a timeout, a server 503 — poisoned the saved
 * state forever, and every later Load all trusted it at once. That is fixed three
 * ways: Api.eventsPage now throws on a failed request instead of faking an empty
 * page; a saved "done" is never trusted without first probing the newest page to
 * see whether anything new has arrived; and an empty page that still carries a
 * cursor is treated as suspicious, never as the end.
 */
class ChatSync(
    /** Fetches one page of chat messages, newest first. Defaults to the live API. */
    private val fetchPage: suspend (before: String?, beforeId: String?) -> EventPage,
    private val db: LocalDb,
    private val server: String,
    private val deviceId: String,
    /**
     * Which messages this sync owns: "chat" for on-screen chats, "notification" for
     * alerts. The paging cursor is saved under (kind, source), so the two syncs never
     * share a cursor and never mix — each keeps its own list in the same table.
     */
    private val source: String = "chat",
) {
    data class Result(
        val loadedTotal: Long,
        val batches: Int,
        /** True when the server was exhausted — "this is the end of the list". */
        val endReached: Boolean,
        /** True when the parent stopped it part-way (Stop button). */
        val stoppedEarly: Boolean,
        val error: String? = null,
    )

    companion object {
        const val PAGE_SIZE = 500
        /**
         * How many empty pages in a row (a page with no events that still carries a
         * cursor) are tolerated before the run stops with an error. An empty page
         * with a cursor is not the end of the list — it is a server hiccup — so it
         * must never be saved as "done".
         */
        const val MAX_EMPTY_PAGES = 10

        fun fromApi(api: Api, db: LocalDb, server: String, deviceId: String): ChatSync =
            fromApiForSource(api, db, server, deviceId, "chat")

        /** A sync that owns one message source — "chat" for chats, "notification" for alerts. */
        fun fromApiForSource(
            api: Api,
            db: LocalDb,
            server: String,
            deviceId: String,
            source: String,
        ): ChatSync =
            ChatSync(
                fetchPage = { before, beforeId ->
                    api.eventsPage(deviceId, source = source, limit = PAGE_SIZE, before, beforeId)
                },
                db = db,
                server = server,
                deviceId = deviceId,
                source = source,
            )
    }

    /**
     * Load every chat message from the server into the local database.
     * [dayStart] is an ISO instant: the walk stops once a page reaches older than it;
     * null means All days — everything on the server, no cap. The walk pages across
     * all apps (the server pages newest-first across apps), so loading with one app
     * picked still saves the other apps' messages in those pages — nothing is lost
     * by loading one app first, and the app filter only decides what is shown,
     * not what is saved.
     * Calls [onProgress] after each finished page with (savedSoFar, batches, endReached).
     */
    suspend fun loadAll(
        dayStart: Instant?,
        onProgress: (savedSoFar: Long, batches: Int, endReached: Boolean) -> Unit = { _, _, _ -> },
    ): Result {
        val saved = db.getSyncState(server, deviceId, "message", source)
        if (saved?.done == true) {
            // Never trust a saved "done" on its own: probe the newest page first.
            // If it holds anything not already saved, the old "done" was poisoned
            // (a failed page once faked the end of the list) — clear the state and
            // walk from the start. Only when the probe holds nothing new is the
            // list really at its end.
            val probe = try {
                fetchPage(null, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return Result(
                    db.countEvents(server, deviceId, "message", source),
                    0, endReached = false, stoppedEarly = false,
                    error = e.message ?: "load_failed",
                )
            }
            val hasNew = probe.events.any { !db.hasEvent(server, deviceId, it.id) }
            if (!hasNew) {
                val total = db.countEvents(server, deviceId, "message", source)
                onProgress(total, 0, true)
                return Result(total, 0, endReached = true, stoppedEarly = false)
            }
            db.clearSyncState(server, deviceId, "message", source)
        }
        var before = db.getSyncState(server, deviceId, "message", source)?.nextBefore
        var beforeId = db.getSyncState(server, deviceId, "message", source)?.nextBeforeId
        var batches = 0
        var endReached = false
        var stoppedEarly = false
        var error: String? = null
        var emptyStreak = 0
        try {
            while (true) {
                if (!coroutineContext.isActive) {
                    stoppedEarly = true
                    break
                }
                val page = fetchPage(before, beforeId)
                val kept = page.events.map { it.toStored(server, deviceId) }
                db.upsertEvents(kept)
                batches++
                if (page.events.isEmpty() && page.nextBefore != null) {
                    // An empty page that still says "there is more" is a hiccup,
                    // not the end. Count them; too many in a row is an error.
                    emptyStreak++
                    if (emptyStreak > MAX_EMPTY_PAGES) {
                        error = "empty_pages"
                        break
                    }
                } else {
                    emptyStreak = 0
                }
                // Day bound: stop once a page reaches older than the chosen first day.
                val oldest = page.events.mapNotNull { parseOrNull(it.capturedAt) }.minOrNull()
                val pastDay = dayStart != null && oldest != null && oldest < dayStart
                // The server sets nextBefore only when more rows exist, so a null
                // cursor is the end of the list. A failed request cannot fake this
                // any more — Api.eventsPage throws on a non-2xx response — and if a
                // "done" ever does get saved wrongly, the probe at the top of the
                // next Load all catches it by checking the newest page first.
                val exhausted = page.nextBefore == null
                if (exhausted) endReached = true
                db.putSyncState(
                    server, deviceId, "message", source,
                    LocalDb.SyncState(
                        nextBefore = page.nextBefore,
                        nextBeforeId = page.nextBeforeId,
                        done = exhausted,
                    ),
                )
                onProgress(db.countEvents(server, deviceId, "message", source), batches, endReached)
                if (exhausted || pastDay) break
                // The cursor must move forward every page. If the server hands back
                // the cursor we just used, it is looping — stop with an error
                // instead of paging the same page forever.
                if (page.nextBefore == before && page.nextBeforeId == beforeId) {
                    error = "repeated_cursor"
                    break
                }
                before = page.nextBefore
                beforeId = page.nextBeforeId
                yield()
            }
        } catch (e: CancellationException) {
            stoppedEarly = true
            throw e
        } catch (e: Exception) {
            error = e.message ?: "load_failed"
        }
        val total = db.countEvents(server, deviceId, "message", source)
        return Result(total, batches, endReached, stoppedEarly, error)
    }

    /** One page from where the last load stopped — the native "Load more messages". */
    suspend fun loadMore(): Result {
        val saved = db.getSyncState(server, deviceId, "message", source)
        if (saved?.done == true) {
            // Same probe as loadAll: a saved "done" is only believed after the
            // newest page proves nothing new has arrived.
            val probe = try {
                fetchPage(null, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return Result(
                    db.countEvents(server, deviceId, "message", source),
                    0, endReached = false, stoppedEarly = false,
                    error = e.message ?: "load_failed",
                )
            }
            if (probe.events.any { !db.hasEvent(server, deviceId, it.id) }) {
                db.clearSyncState(server, deviceId, "message", source)
            } else {
                return Result(db.countEvents(server, deviceId, "message", source), 0, true, false)
            }
        }
        val state = db.getSyncState(server, deviceId, "message", source)
        val page = fetchPage(state?.nextBefore, state?.nextBeforeId)
        val kept = page.events.map { it.toStored(server, deviceId) }
        db.upsertEvents(kept)
        val exhausted = page.nextBefore == null
        db.putSyncState(
            server, deviceId, "message", source,
            LocalDb.SyncState(page.nextBefore, page.nextBeforeId, exhausted),
        )
        return Result(db.countEvents(server, deviceId, "message", source), 1, exhausted, false)
    }

    /**
     * Fetch the newest page, so messages that arrived since the last load appear.
     * If it saves anything genuinely new while the saved state said "done", that
     * "done" was poisoned — clear it (keeping the cursor) so the next Load all
     * walks the whole list again instead of trusting it.
     */
    suspend fun syncNew(): Result {
        val saved = db.getSyncState(server, deviceId, "message", source)
        val page = fetchPage(null, null)
        val anyNew = page.events.any { !db.hasEvent(server, deviceId, it.id) }
        val kept = page.events.map { it.toStored(server, deviceId) }
        db.upsertEvents(kept)
        if (anyNew && saved?.done == true) {
            db.putSyncState(
                server, deviceId, "message", source,
                LocalDb.SyncState(saved.nextBefore, saved.nextBeforeId, done = false),
            )
        }
        return Result(db.countEvents(server, deviceId, "message", source), 1, false, false)
    }

    /** Forget where loading got to, so the next Load all walks from the newest page. */
    fun resetSync() {
        db.clearSyncState(server, deviceId, "message", source)
    }

    private fun parseOrNull(text: String): Instant? =
        try {
            Instant.parse(text)
        } catch (e: Exception) {
            null
        }
}

private fun MessageItem.toStored(server: String, deviceId: String): LocalDb.StoredEvent =
    LocalDb.StoredEvent(
        server = server,
        deviceId = deviceId,
        id = id,
        kind = "message",
        source = source ?: "chat",
        app = app,
        conversation = conversation ?: sender ?: "Unknown",
        sender = sender,
        text = text,
        direction = direction,
        capturedAt = capturedAt,
        receivedAt = receivedAt,
    )
