package com.andsv.parent

/**
 * Media kinds, the way the server stores them: a media event's payload has a
 * `mediaType` of "photo", "voice", "call" or "file" (see
 * workers/api/src/index.ts, POST /v1/media), plus a `contentType` and a
 * `name`. The Media screen filters on these — Photos, Voice notes, Call
 * recordings, Documents — instead of showing a list of bare file ids.
 *
 * Pure functions, so the tests can pin down exactly which server value lands
 * in which filter bucket.
 */
object MediaFilter {

    enum class Kind(val label: String) {
        PHOTO("Photos"),
        VOICE("Voice notes"),
        CALL("Call recordings"),
        DOCUMENT("Documents"),
    }

    /** The filter bucket for one media item, from its server mediaType. */
    fun kindOf(mediaType: String?, contentType: String?): Kind {
        return when (mediaType?.trim()?.lowercase()) {
            "photo" -> Kind.PHOTO
            "voice" -> Kind.VOICE
            "call" -> Kind.CALL
            "file" -> when {
                contentType?.startsWith("image/") == true -> Kind.PHOTO
                contentType?.startsWith("audio/") == true -> Kind.VOICE
                else -> Kind.DOCUMENT
            }
            else -> when {
                contentType?.startsWith("image/") == true -> Kind.PHOTO
                contentType?.startsWith("audio/") == true -> Kind.VOICE
                else -> Kind.DOCUMENT
            }
        }
    }

    /** A short human label for a media item: its name, or its kind when unnamed. */
    fun displayName(name: String?, kind: Kind): String {
        val clean = name?.trim().orEmpty()
        if (clean.isNotEmpty()) return clean
        return when (kind) {
            Kind.PHOTO -> "Photo"
            Kind.VOICE -> "Voice note"
            Kind.CALL -> "Call recording"
            Kind.DOCUMENT -> "Document"
        }
    }

    /** "1.2 MB", "340 KB" — the size shown under a media item. */
    fun humanSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        if (bytes < 1024 * 1024) return "%.0f KB".format(bytes / 1024.0)
        return "%.1f MB".format(bytes / (1024.0 * 1024.0))
    }
}
