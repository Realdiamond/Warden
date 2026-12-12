package com.andsv.parent

import org.junit.Assert.assertEquals
import org.junit.Test

/** Media filters: every server media type lands in the right bucket. */
class MediaFilterTest {

    @Test
    fun serverMediaTypesMapToFilters() {
        assertEquals(MediaFilter.Kind.PHOTO, MediaFilter.kindOf("photo", "image/jpeg"))
        assertEquals(MediaFilter.Kind.VOICE, MediaFilter.kindOf("voice", "audio/ogg"))
        assertEquals(MediaFilter.Kind.CALL, MediaFilter.kindOf("call", "audio/mp4"))
        assertEquals(MediaFilter.Kind.DOCUMENT, MediaFilter.kindOf("file", "application/pdf"))
    }

    @Test
    fun fileTypeFallsBackToContentType() {
        assertEquals(MediaFilter.Kind.PHOTO, MediaFilter.kindOf("file", "image/png"))
        assertEquals(MediaFilter.Kind.VOICE, MediaFilter.kindOf("file", "audio/mpeg"))
        assertEquals(MediaFilter.Kind.DOCUMENT, MediaFilter.kindOf("file", null))
        assertEquals(MediaFilter.Kind.DOCUMENT, MediaFilter.kindOf(null, null))
    }

    @Test
    fun displayNameFallsBackToKind() {
        assertEquals("IMG-20261212.jpg", MediaFilter.displayName("IMG-20261212.jpg", MediaFilter.Kind.PHOTO))
        assertEquals("Photo", MediaFilter.displayName("", MediaFilter.Kind.PHOTO))
        assertEquals("Voice note", MediaFilter.displayName(null, MediaFilter.Kind.VOICE))
        assertEquals("Call recording", MediaFilter.displayName("  ", MediaFilter.Kind.CALL))
        assertEquals("Document", MediaFilter.displayName(null, MediaFilter.Kind.DOCUMENT))
    }

    @Test
    fun humanSizes() {
        assertEquals("500 B", MediaFilter.humanSize(500))
        assertEquals("2 KB", MediaFilter.humanSize(2048))
        assertEquals("1.5 MB", MediaFilter.humanSize(1_572_864))
    }
}
