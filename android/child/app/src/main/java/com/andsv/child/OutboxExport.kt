package com.andsv.child

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Copy-only export of the per-server outbox queues, so a phone's waiting
 * messages can be read offline without touching the upload path.
 *
 * The queue files live in the app's private folder, which a file manager
 * cannot see — so this saves a copy of each queue into Downloads, where it
 * can be shared from the phone. The export never deletes or clears anything:
 * every event stays queued and keeps uploading to its server exactly as before.
 */
object OutboxExport {

    data class Result(val destinationName: String, val fileName: String, val events: Int)

    /** Clear, dated file name per destination, e.g. andsv-outbox-cloudflare-2026-12-12.db */
    fun fileNameFor(destinationId: String, date: LocalDate = LocalDate.now()): String {
        val label = when (destinationId) {
            Store.PRIMARY_DESTINATION_ID, Store.CLOUDFLARE_DESTINATION_ID -> "cloudflare"
            Store.AWS_DESTINATION_ID -> "aws"
            else -> destinationId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        }
        return "andsv-outbox-$label-${date.format(DateTimeFormatter.ISO_LOCAL_DATE)}.db"
    }

    /** Export every paired destination's queue to Downloads. Returns one result per queue. */
    fun exportAll(context: Context): List<Result> {
        val results = ArrayList<Result>()
        for (destination in Store(context).destinations()) {
            val outbox = Outbox.getFor(context, destination)
            val count = try {
                outbox.count()
            } catch (_: Exception) {
                0
            }
            val name = fileNameFor(destination.id)
            writeToDownloads(context, name) { out -> outbox.copyTo(out) }
            results.add(Result(destination.name, name, count))
        }
        return results
    }

    private fun writeToDownloads(context: Context, fileName: String, write: (OutputStream) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10+: an app can write its own files to Downloads with no permission.
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/x-sqlite3")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values,
            ) ?: throw IllegalStateException("Could not create $fileName in Downloads")
            context.contentResolver.openOutputStream(uri)?.use { write(it) }
                ?: throw IllegalStateException("Could not open $fileName in Downloads")
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            FileOutputStream(File(dir, fileName)).use { write(it) }
        }
    }
}
