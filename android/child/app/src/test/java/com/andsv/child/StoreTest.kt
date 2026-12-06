package com.andsv.child

import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        store.deviceToken = null
    }

    @Test
    fun defaultsPointAtDeployedApiAndUnpaired() {
        assertEquals("https://andsv-api.homegoing.workers.dev", store.baseUrl)
        assertFalse(store.isPaired)
        store.deviceToken = "token-123"
        assertTrue(store.isPaired)
    }

    @Test
    fun captureSettingsDefaultOn() {
        assertTrue(store.mediaWifiOnly)
        assertTrue(store.capturePhotos)
        assertTrue(store.captureVoice)
        assertTrue(store.captureCalls)
        assertTrue(store.captureDocuments)
        assertEquals(20, store.maxMediaMb)
    }

    @Test
    fun partialCaptureUpdateKeepsOtherValues() {
        store.applyCaptureSettings(JSONObject("""{"capturePhotos":false,"maxMediaMb":5}"""))
        store.applyCaptureSettings(JSONObject("""{"captureCalls":false}"""))
        assertFalse(store.capturePhotos)
        assertFalse(store.captureCalls)
        assertTrue(store.captureVoice)
        assertEquals(5, store.maxMediaMb)
    }

    @Test
    fun maxMediaMbIsClamped() {
        store.maxMediaMb = 500
        assertEquals(100, store.maxMediaMb)
        store.maxMediaMb = 0
        assertEquals(1, store.maxMediaMb)
    }

    @Test
    fun essentialAppsCanNeverBeBlocked() {
        store.blockedApps = setOf("com.whatsapp", "com.android.settings", "com.android.dialer", "com.android.systemui")
        assertEquals(setOf("com.whatsapp"), store.blockedApps)
    }

    @Test
    fun uploadedMediaKeysAreBounded() {
        store.uploadedMediaKeys = (1..600).map { "key-$it" }.toSet()
        assertEquals(500, store.uploadedMediaKeys.size)
    }

    @Test
    fun callMarkerOnlyAdvancesAfterServerConfirmation() {
        store.lastCallMillis = 1000L
        store.addPendingCalls(listOf("calllog:1:2000", "calllog:2:3000"), 3000L)
        assertEquals(1000L, store.lastCallMillis)
        store.confirmCallUploads(listOf("calllog:1:2000"))
        assertEquals(1000L, store.lastCallMillis)
        assertEquals(setOf("calllog:2:3000"), store.pendingCallIds())
        store.confirmCallUploads(listOf("calllog:2:3000"))
        assertEquals(3000L, store.lastCallMillis)
        assertTrue(store.pendingCallIds().isEmpty())
        assertTrue("calllog:2:3000" in store.confirmedCallIds())
    }
}
