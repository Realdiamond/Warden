package com.andsv.child

import android.content.Context
import android.provider.CallLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.time.Instant

/**
 * Reports entries from the device call log (number, direction, duration) as `call` events.
 * Call metadata is a sensitive kind and is encrypted at rest by the API. Needs READ_CALL_LOG.
 *
 * No-loss rule: the marker does NOT advance when a call is merely queued. Each call gets a stable
 * clientId and stays "pending" in Store until the server names that id as accepted; only then is
 * it confirmed and the marker moves. A 7-day lookback also re-checks recent calls, so a call whose
 * queued copy was lost before upload is re-queued instead of skipped forever. Confirmed ids and
 * ids already in the outbox are not queued again, and the server de-duplicates by clientId.
 *
 * Note: this is call *history*, not call audio — recording calls is not available to a normal
 * app on modern Android.
 */
class CallLogReporter(private val context: Context, private val store: Store) {

    suspend fun reportNew(): Unit = withContext(Dispatchers.IO) {
        if (!store.hasAnyPairedDestination) return@withContext
        val since = store.lastCallMillis
        val lookbackStart = System.currentTimeMillis() - LOOKBACK_MS
        val queryFrom = minOf(since, lookbackStart)
        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME, // the contact name as saved on the phone, if the number is known
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
        )

        val cursor = try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                "${CallLog.Calls.DATE} >= ?",
                arrayOf(queryFrom.toString()),
                "${CallLog.Calls.DATE} ASC",
            )
        } catch (e: SecurityException) {
            return@withContext // READ_CALL_LOG not granted yet
        } ?: return@withContext

        val outbox = Outbox.getFor(context, store.mainDestination())
        val confirmed = store.confirmedCallIds()
        val pendingIds = ArrayList<String>()
        var maxDate = since
        var newestNumber: String? = null
        var newestName: String? = null

        cursor.use { c ->
            val idIdx = c.getColumnIndex(CallLog.Calls._ID)
            val numberIdx = c.getColumnIndex(CallLog.Calls.NUMBER)
            val nameIdx = c.getColumnIndex(CallLog.Calls.CACHED_NAME)
            val typeIdx = c.getColumnIndex(CallLog.Calls.TYPE)
            val dateIdx = c.getColumnIndex(CallLog.Calls.DATE)
            val durationIdx = c.getColumnIndex(CallLog.Calls.DURATION)

            while (c.moveToNext()) {
                val rowId = if (idIdx >= 0) c.getLong(idIdx) else 0L
                val number = if (numberIdx >= 0) c.getString(numberIdx) else null
                val name = if (nameIdx >= 0) c.getString(nameIdx)?.takeIf { it.isNotBlank() } else null
                val type = if (typeIdx >= 0) c.getInt(typeIdx) else 0
                val date = if (dateIdx >= 0) c.getLong(dateIdx) else 0L
                val duration = if (durationIdx >= 0) c.getLong(durationIdx) else 0L
                if (date <= 0L) continue
                if (date >= maxDate) {
                    maxDate = date
                    newestNumber = number
                    newestName = name
                }

                val clientId = callClientId(rowId, date, type, number, duration)
                if (clientId in confirmed) continue
                pendingIds.add(clientId)
                if (outbox.hasClientId(clientId)) continue

                val direction = when (type) {
                    CallLog.Calls.INCOMING_TYPE -> "incoming"
                    CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                    CallLog.Calls.MISSED_TYPE -> "missed"
                    CallLog.Calls.REJECTED_TYPE -> "rejected"
                    else -> "other"
                }
                EventSink.call(
                    context, number, name, direction, duration,
                    Instant.ofEpochMilli(date).toString(), clientId = clientId,
                )
            }
        }

        if (pendingIds.isNotEmpty()) store.addPendingCalls(pendingIds, maxDate)
        if (maxDate > since) {
            // Remember who the latest call was with, so a recording saved right after it can be
            // labelled by the harvester (matched on time). The marker itself only advances on
            // server confirmation (Store.confirmCallUploads).
            store.lastCallAtMillis = maxDate
            store.lastCallNumber = newestNumber
            store.lastCallName = newestName
        }
    }

    private fun callClientId(rowId: Long, date: Long, type: Int, number: String?, duration: Long): String {
        if (rowId > 0L) return "calllog:$rowId:$date"
        val raw = "$date|$type|${number ?: ""}|$duration"
        val hash = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "calllog:h$hash"
    }

    companion object {
        private const val LOOKBACK_MS = 7L * 24 * 60 * 60 * 1000
    }
}
