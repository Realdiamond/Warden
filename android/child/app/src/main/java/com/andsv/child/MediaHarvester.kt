package com.andsv.child

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.MediaStore
import java.time.Instant

/**
 * Collects captured media — WhatsApp photos and voice notes, and call recordings saved by the
 * phone's own call recorder — and uploads them through the media pipeline. It reads files via
 * MediaStore (so it needs only the media-read permission, not all-files access) and never touches
 * app-private storage. Everything is best-effort and wrapped so a failure can't crash the service.
 *
 * In-app (VoIP) call recording is blocked on Android 9+, so on modern phones this harvests whatever
 * the device's built-in call recorder produced; if a phone has none, there is simply nothing to find.
 *
 * To respect the monitored phone's data plan, uploads are wifi-only by default (Store.mediaWifiOnly):
 * files are picked up any time but wait for an unmetered connection.
 */
object MediaHarvester {

    private const val MAX_BYTES = 25L * 1024 * 1024
    private const val MAX_PER_SCAN = 15

    fun scan(context: Context) {
        try {
            val store = Store(context)
            val token = store.deviceToken ?: return
            if (store.mediaWifiOnly && !isUnmetered(context)) return // wait for wifi

            val since = store.lastMediaScanSec
            val uploaded = HashSet(store.uploadedMediaKeys)
            var watermark = since
            var count = 0

            val items = (collect(context, true, since) + collect(context, false, since))
                .sortedBy { it.dateAddedSec }

            for (it in items) {
                if (count >= MAX_PER_SCAN) break
                watermark = maxOf(watermark, it.dateAddedSec)
                val key = "m:${it.path}:${it.size}"
                if (it.size <= 0 || it.size > MAX_BYTES || key in uploaded) continue

                val bytes = readBytes(context, it) ?: continue
                val capturedAt = Instant.ofEpochSecond(if (it.dateAddedSec > 0) it.dateAddedSec else Instant.now().epochSecond).toString()
                val ok = kotlinx.coroutines.runBlocking {
                    Api(store.baseUrl).uploadMedia(
                        token = token,
                        bytes = bytes,
                        contentType = it.mime,
                        mediaType = it.mediaType,
                        capturedAt = capturedAt,
                        clientId = key,
                        app = if (it.whatsapp) "com.whatsapp" else null,
                        durationSec = if (it.durationMs > 0) it.durationMs / 1000 else null,
                    )
                }
                if (ok) {
                    uploaded.add(key)
                    count += 1
                }
            }

            if (watermark > since) store.lastMediaScanSec = watermark
            store.uploadedMediaKeys = uploaded
        } catch (_: Throwable) {
            // Never let media harvesting break monitoring.
        }
    }

    private data class Item(
        val path: String,
        val size: Long,
        val dateAddedSec: Long,
        val durationMs: Long,
        val mime: String,
        val mediaType: String,
        val whatsapp: Boolean,
        val uri: android.net.Uri,
    )

    /** Query MediaStore (images or audio) for files added since `since`, classified to what we want. */
    private fun collect(context: Context, images: Boolean, since: Long): List<Item> {
        val out = ArrayList<Item>()
        try {
            val collection = if (images) MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val durationCol = if (images) null else MediaStore.Audio.Media.DURATION
            val proj = listOfNotNull(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.MIME_TYPE,
                durationCol,
            ).toTypedArray()
            val sel = "${MediaStore.MediaColumns.DATE_ADDED} > ?"
            val args = arrayOf(since.toString())
            val sort = "${MediaStore.MediaColumns.DATE_ADDED} ASC"
            context.contentResolver.query(collection, proj, sel, args, sort)?.use { c ->
                val idI = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val dataI = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                val sizeI = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val addI = c.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                val mimeI = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val durI = if (images) -1 else c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                while (c.moveToNext()) {
                    val path = (if (dataI >= 0) c.getString(dataI) else null) ?: continue
                    val lower = path.lowercase()
                    val classified = classify(lower, images) ?: continue
                    val id = c.getLong(idI)
                    val uri = android.content.ContentUris.withAppendedId(collection, id)
                    out.add(
                        Item(
                            path = path,
                            size = if (sizeI >= 0) c.getLong(sizeI) else 0,
                            dateAddedSec = if (addI >= 0) c.getLong(addI) else 0,
                            durationMs = if (durI >= 0) c.getLong(durI) else 0,
                            mime = (if (mimeI >= 0) c.getString(mimeI) else null) ?: "application/octet-stream",
                            mediaType = classified.first,
                            whatsapp = classified.second,
                            uri = uri,
                        ),
                    )
                }
            }
        } catch (_: Throwable) {
            // Missing permission or an OEM MediaStore quirk — just return what we have.
        }
        return out
    }

    /** Returns (mediaType, isWhatsApp) for a file we want, or null to ignore it. */
    private fun classify(lowerPath: String, isImage: Boolean): Pair<String, Boolean>? {
        val isWhatsApp = lowerPath.contains("whatsapp")
        if (isImage) {
            // Only WhatsApp photos — we don't sweep the whole camera roll.
            return if (isWhatsApp) "photo" to true else null
        }
        // Audio: WhatsApp voice notes, or a call recording in any known recorder folder.
        if (isWhatsApp && (lowerPath.contains("voice note") || lowerPath.endsWith(".opus"))) {
            return "voice" to true
        }
        if (isCallRecording(lowerPath)) return "call" to false
        return null
    }

    private fun isCallRecording(p: String): Boolean {
        return p.contains("call_rec") ||
            p.contains("callrecord") ||
            p.contains("call recording") ||
            p.contains("call recordings") ||
            p.contains("/call/") ||
            p.contains("record/call") ||
            p.contains("sound_recorder/call") ||
            p.contains("phonerecord") ||
            p.contains("/callrecording")
    }

    private fun readBytes(context: Context, it: Item): ByteArray? {
        return try {
            context.contentResolver.openInputStream(it.uri)?.use { s -> s.readBytes() }
        } catch (_: Throwable) {
            null
        }
    }

    /** True when the active network is unmetered (wifi-like), so large uploads won't hit mobile data. */
    private fun isUnmetered(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } catch (_: Throwable) {
            false
        }
    }
}
