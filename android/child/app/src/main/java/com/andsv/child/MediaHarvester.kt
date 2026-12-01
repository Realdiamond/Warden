package com.andsv.child

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.MediaStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.time.Instant

/**
 * Collects captured media — WhatsApp photos and voice notes, and call recordings the phone's own
 * recorder saved — and uploads them through the media pipeline.
 *
 * Two phases, deliberately separated:
 *  1. CAPTURE (always, no network): new files are found via MediaStore and copied into Andsv's own
 *     private storage immediately. This uses no mobile data and, crucially, means a photo that the
 *     child views and deletes "for everyone" is already safe with us — and a file captured while
 *     offline survives until a connection returns.
 *  2. UPLOAD (when allowed): the private queue is drained to the server; each copy is deleted only
 *     after the server confirms it. Wifi-only by default (parent-controlled) so big files never hit
 *     the mobile-data plan.
 *
 * Reads go through MediaStore (needs only the media-read permission, never all-files access) and
 * never touch app-private storage of other apps. Everything is best-effort and wrapped so a failure
 * can never crash monitoring. In-app call recording is blocked on Android 9+, so on modern phones
 * this harvests the native recorder's output; a phone without one simply yields nothing.
 */
object MediaHarvester {

    private const val MAX_PER_SCAN = 25
    private const val QUEUE_MAX_FILES = 200
    private const val QUEUE_DIR = "mediaq"

    fun scan(context: Context) {
        try {
            if (!Store(context).isPaired) return
            capture(context)
            drain(context)
        } catch (_: Throwable) {
            // Never let media harvesting break monitoring.
        }
    }

    // --- Phase 1: copy new matching files into our private queue (no network) -------------------

    private const val HARD_CAP_BYTES = 100L * 1024 * 1024 // system ceiling, matches the server

    private fun capture(context: Context) {
        val store = Store(context)
        // When the size limit is off, fall back to the system hard cap (so an absurd file still can't
        // be uploaded), otherwise use the parent's MB cap.
        val maxBytes = if (store.limitMediaSize) store.maxMediaMb.toLong() * 1024 * 1024 else HARD_CAP_BYTES
        val since = store.lastMediaScanSec
        val seen = HashSet(store.uploadedMediaKeys)
        val queueDir = File(context.filesDir, QUEUE_DIR).apply { mkdirs() }
        var watermark = since
        var count = 0

        // If the native recorder saves to a non-standard folder, a recording still lands as a new
        // audio file right after a call — so we also treat any new audio within ~2 min of the last
        // call as a recording, regardless of its folder.
        val lastCallSec = store.lastCallMillis / 1000
        val items = (collect(context, true, since, lastCallSec) + collect(context, false, since, lastCallSec))
            .sortedBy { it.dateAddedSec }
        for (it in items) {
            if (count >= MAX_PER_SCAN) break
            watermark = maxOf(watermark, it.dateAddedSec)
            if (!wantType(store, it.mediaType)) continue
            val key = "m_${it.size}_${sanitize(it.path)}"
            if (it.size <= 0 || it.size > maxBytes || key in seen) continue
            if (queueDir.listFiles()?.size ?: 0 >= QUEUE_MAX_FILES) break

            val bytes = try {
                context.contentResolver.openInputStream(it.uri)?.use { s -> s.readBytes() }
            } catch (_: Throwable) {
                null
            } ?: continue

            try {
                File(queueDir, "$key.bin").writeBytes(bytes)
                val meta = JSONObject()
                    .put("mediaType", it.mediaType)
                    .put("mime", it.mime)
                    .put("capturedAt", Instant.ofEpochSecond(if (it.dateAddedSec > 0) it.dateAddedSec else Instant.now().epochSecond).toString())
                    .put("clientId", key)
                if (it.appPkg != null) meta.put("app", it.appPkg)
                if (it.durationMs > 0) meta.put("durationSec", it.durationMs / 1000)
                File(queueDir, "$key.json").writeText(meta.toString())
                seen.add(key)
                count += 1
            } catch (_: Throwable) {
                // out of space or IO error — skip this one
            }
        }
        if (watermark > since) store.lastMediaScanSec = watermark
        store.uploadedMediaKeys = seen
    }

    // --- Phase 2: upload the private queue when a connection is allowed --------------------------

    private fun drain(context: Context) {
        val store = Store(context)
        val token = store.deviceToken ?: return
        if (store.mediaWifiOnly && !isUnmetered(context)) return // hold until wifi
        val queueDir = File(context.filesDir, QUEUE_DIR)
        val bins = queueDir.listFiles { f -> f.name.endsWith(".bin") } ?: return
        val api = Api(store.baseUrl)
        for (bin in bins.sortedBy { it.lastModified() }) {
            val base = bin.name.removeSuffix(".bin")
            val metaFile = File(queueDir, "$base.json")
            val meta = try {
                JSONObject(metaFile.readText())
            } catch (_: Throwable) {
                bin.delete(); metaFile.delete(); continue
            }
            val bytes = try {
                bin.readBytes()
            } catch (_: Throwable) {
                continue
            }
            val ok = try {
                runBlocking {
                    api.uploadMedia(
                        token = token,
                        bytes = bytes,
                        contentType = meta.optString("mime", "application/octet-stream"),
                        mediaType = meta.optString("mediaType", "file"),
                        capturedAt = meta.optString("capturedAt", Instant.now().toString()),
                        clientId = meta.optString("clientId", base),
                        app = meta.optString("app").ifBlank { null },
                        durationSec = if (meta.has("durationSec")) meta.optLong("durationSec") else null,
                    )
                }
            } catch (_: Throwable) {
                false
            }
            if (ok) {
                bin.delete()
                metaFile.delete()
            } else {
                break // network trouble — stop, try again next cycle
            }
        }
    }

    /** Queue a file we captured ourselves (e.g. a direct call recording), for the same upload path. */
    fun enqueueFile(context: Context, file: File, mediaType: String, mime: String, name: String?, durationSec: Long?) {
        try {
            if (!file.exists()) return
            val queueDir = File(context.filesDir, QUEUE_DIR).apply { mkdirs() }
            val key = "self_${file.length()}_${sanitize(file.name)}"
            file.copyTo(File(queueDir, "$key.bin"), overwrite = true)
            val meta = JSONObject()
                .put("mediaType", mediaType)
                .put("mime", mime)
                .put("capturedAt", Instant.now().toString())
                .put("clientId", key)
            if (name != null) meta.put("name", name)
            if (durationSec != null && durationSec > 0) meta.put("durationSec", durationSec)
            File(queueDir, "$key.json").writeText(meta.toString())
            // Drain off the caller's thread (this may be a phone-state callback on the main thread).
            Thread {
                try {
                    scan(context)
                } catch (_: Throwable) {
                }
            }.start()
        } catch (_: Throwable) {
        }
    }

    private fun wantType(store: Store, mediaType: String): Boolean = when (mediaType) {
        "photo" -> store.capturePhotos
        "voice" -> store.captureVoice
        "call" -> store.captureCalls
        else -> true
    }

    private data class Item(
        val path: String,
        val size: Long,
        val dateAddedSec: Long,
        val durationMs: Long,
        val mime: String,
        val mediaType: String,
        val appPkg: String?,
        val uri: android.net.Uri,
    )

    private fun collect(context: Context, images: Boolean, since: Long, lastCallSec: Long): List<Item> {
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
                    val added = if (addI >= 0) c.getLong(addI) else 0
                    var classified = classify(path.lowercase(), images)
                    // Correlate: new audio within ~2 min after a call is very likely its recording,
                    // even if the recorder's folder isn't one we recognise.
                    if (classified == null && !images && lastCallSec > 0 &&
                        added in lastCallSec..(lastCallSec + 120)
                    ) {
                        classified = "call" to null
                    }
                    if (classified == null) continue
                    val id = c.getLong(idI)
                    out.add(
                        Item(
                            path = path,
                            size = if (sizeI >= 0) c.getLong(sizeI) else 0,
                            dateAddedSec = if (addI >= 0) c.getLong(addI) else 0,
                            durationMs = if (durI >= 0) c.getLong(durI) else 0,
                            mime = (if (mimeI >= 0) c.getString(mimeI) else null) ?: "application/octet-stream",
                            mediaType = classified.first,
                            appPkg = classified.second,
                            uri = android.content.ContentUris.withAppendedId(collection, id),
                        ),
                    )
                }
            }
        } catch (_: Throwable) {
            // missing permission or OEM MediaStore quirk
        }
        return out
    }

    /** Returns (mediaType, appPackage?) for a file we want, or null to ignore it. */
    private fun classify(lowerPath: String, isImage: Boolean): Pair<String, String?>? {
        val wa = whatsAppPkg(lowerPath)
        if (isImage) return if (wa != null) "photo" to wa else null
        if (wa != null && (lowerPath.contains("voice note") || lowerPath.endsWith(".opus"))) return "voice" to wa
        if (isCallRecording(lowerPath)) return "call" to null
        return null
    }

    /** Which WhatsApp a media path belongs to, or null if it isn't WhatsApp media. */
    private fun whatsAppPkg(lowerPath: String): String? = when {
        lowerPath.contains("whatsapp business") || lowerPath.contains("com.whatsapp.w4b") -> "com.whatsapp.w4b"
        lowerPath.contains("whatsapp") -> "com.whatsapp"
        else -> null
    }

    private fun isCallRecording(p: String): Boolean =
        p.contains("call_rec") || p.contains("callrecord") || p.contains("call recording") ||
            p.contains("call recordings") || p.contains("/call/") || p.contains("record/call") ||
            p.contains("sound_recorder/call") || p.contains("phonerecord") || p.contains("/callrecording")

    private fun sanitize(s: String): String = s.replace(Regex("[^a-zA-Z0-9]"), "_").takeLast(48)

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
