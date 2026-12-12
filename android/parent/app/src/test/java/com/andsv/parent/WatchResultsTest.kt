package com.andsv.parent

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Watchlist results saved on the phone: a search result is kept under its
 * term, shows again on the next visit, and is wiped with the rest of the
 * saved copy when the parent erases it.
 */
@RunWith(RobolectricTestRunner::class)
class WatchResultsTest {

    private lateinit var db: LocalDb

    @Before
    fun setUp() {
        db = LocalDb(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun savedResultShowsAgainOnNextVisit() {
        db.putWatchResults("aws", "device-g", "odk", """{"totalMatches": 3}""")
        assertEquals("""{"totalMatches": 3}""", db.getWatchResults("aws", "device-g", "odk"))
        assertNotNull(db.watchResultsFetchedAt("aws", "device-g", "odk"))
    }

    @Test
    fun allTermsAndOneTermAreSeparateSavedCopies() {
        db.putWatchResults("aws", "device-g", "", """{"totalMatches": 9}""")
        db.putWatchResults("aws", "device-g", "odk", """{"totalMatches": 3}""")
        assertEquals("""{"totalMatches": 9}""", db.getWatchResults("aws", "device-g", ""))
        assertEquals("""{"totalMatches": 3}""", db.getWatchResults("aws", "device-g", "odk"))
    }

    @Test
    fun neverSearchedTermHasNoSavedCopy() {
        assertNull(db.getWatchResults("aws", "device-g", "never-searched"))
        assertNull(db.watchResultsFetchedAt("aws", "device-g", "never-searched"))
    }

    @Test
    fun newSearchReplacesTheSavedCopy() {
        db.putWatchResults("aws", "device-g", "odk", """{"totalMatches": 3}""")
        db.putWatchResults("aws", "device-g", "odk", """{"totalMatches": 4}""")
        assertEquals("""{"totalMatches": 4}""", db.getWatchResults("aws", "device-g", "odk"))
    }

    @Test
    fun eraseWipesSavedWatchResultsToo() {
        db.putWatchResults("aws", "device-g", "odk", """{"totalMatches": 3}""")
        db.erase("aws", "device-g")
        assertNull(db.getWatchResults("aws", "device-g", "odk"))
    }
}
