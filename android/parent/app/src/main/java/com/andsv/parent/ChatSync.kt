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
        /** Safety cap on pages per run, so one tap cannot loop forever. Tap again to carry on. */
        const val MAX_PAGES_PER_RUN = 250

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
     * null means All days. The walk pages across all apps (the server pages newest-first
     * across apps), so loading with one app picked still saves the other apps' messages
     * in those pages — nothing is lost by loading one app first, and the app filter only
     * decides what is shown, not what is saved.
     * Calls [onProgress] after each finished page with (savedSoFar, batches, endReached).
     */
    suspend fun loadAll(
        dayStart: Instant?,
        onProgress: (savedSoFar: Long, batches: Int, endReached: Boolean) -> Unit = { _, _, _ -> },
    ): Result {
        val saved = db.getSyncState(server, deviceId, "message", source)
        if (saved?.done == true) {
            val total = db.countEvents(server, deviceId, "message", source)
            onProgress(total, 0, true)
            return Result(total, 0, endReached = true, stoppedEarly = false)
        }
        var before = saved?.nextBefore
        var beforeId = saved?.nextBeforeId
        var batches = 0
        var endReached = false
        var stoppedEarly = false
        var error: String? = null
        try {
            while (batches < MAX_PAGES_PER_RUN) {
                if (!coroutineContext.isActive) {
                    stoppedEarly = true
                    break
                }
                val page = fetchPage(before, beforeId)
                val kept = page.events.map { it.toStored(server, deviceId) }
                db.upsertEvents(kept)
                batches++
                // Day bound: stop once a page reaches older than the chosen first day.
                val oldest = page.events.mapNotNull { parseOrNull(it.capturedAt) }.minOrNull()
                val pastDay = dayStart != null && oldest != null && oldest < dayStart
                // The server sets nextBefore only when more rows exist, so a null cursor
                // is the end of the list — a short page alone does not prove it.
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
            return Result(db.countEvents(server, deviceId, "message", source), 0, true, false)
        }
        val page = fetchPage(saved?.nextBefore, saved?.nextBeforeId)
        val kept = page.events.map { it.toStored(server, deviceId) }
        db.upsertEvents(kept)
        val exhausted = page.nextBefore == null
        db.putSyncState(
            server, deviceId, "message", source,
            LocalDb.SyncState(page.nextBefore, page.nextBeforeId, exhausted),
        )
        return Result(db.countEvents(server, deviceId, "message", source), 1, exhausted, false)
    }

    /** Fetch the newest page, so messages that arrived since the last load appear. */
    suspend fun syncNew(): Result {
        val page = fetchPage(null, null)
        val kept = page.events.map { it.toStored(server, deviceId) }
        db.upsertEvents(kept)
        return Result(db.countEvents(server, deviceId, "message", source), 1, false, false)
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
