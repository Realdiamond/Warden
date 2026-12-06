package com.andsv.parent

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StoreTest {
    private lateinit var store: Store

    @Before
    fun setUp() {
        store = Store(ApplicationProvider.getApplicationContext())
        store.signOut()
    }

    @Test
    fun defaultsPointAtDeployedApiAndLoggedOut() {
        assertEquals("https://andsv-api.homegoing.workers.dev", store.baseUrl)
        assertFalse(store.isLoggedIn)
    }

    @Test
    fun signInThenSignOutClearsToken() {
        store.token = "jwt-123"
        assertTrue(store.isLoggedIn)
        store.signOut()
        assertNull(store.token)
        assertFalse(store.isLoggedIn)
    }
}
