package com.andsv.child

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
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
    private lateinit var context: Context
    private lateinit var store: Store

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        for (id in listOf("cloudflare", "aws", "backup2", "extra1", "primary")) {
            Outbox.deleteFor(context, Destination(id, "", ""))
        }
        context.getSharedPreferences("andsv", Context.MODE_PRIVATE).edit().clear().commit()
        store = Store(context)
    }

    private fun testKeyStore() = Store(context, TestSigner.publicKeyBase64)

    private fun entry(id: String, name: String, url: String, role: String) =
        ServerList.Entry(id, name, url, role)

    private val cloudflareEntry = entry(
        "cloudflare", "Cloudflare (main)", "https://andsv-api.homegoing.workers.dev", "main",
    )
    private val awsEntry = entry(
        "aws", "AWS (mirror)", "https://d1yiq28wlvp26a.cloudfront.net", "mirror",
    )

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

    @Test
    fun mirrorDefaultsToAwsAndPairsIndependently() {
        assertEquals("https://d1yiq28wlvp26a.cloudfront.net", store.mirrorBaseUrl)
        assertFalse(store.isMirrorPaired)
        store.mirrorDeviceToken = "mirror-token"
        store.mirrorDeviceId = "mirror-device"
        assertTrue(store.isMirrorPaired)
        assertFalse(store.isPaired)
    }

    @Test
    fun destinationsComeFromBundledSignedListAndCannotBeEditedLocally() {
        val destinations = store.destinations()
        assertEquals(listOf("cloudflare", "aws"), destinations.map { it.id })
        assertEquals("main", destinations[0].role)
        assertEquals("mirror", destinations[1].role)
        assertFalse(destinations.any { it.isPaired })
        assertEquals(1, store.serverList().version)

        // Manual server edits are ignored: only the owner-signed list governs.
        store.baseUrl = "https://evil.example.com"
        store.mirrorBaseUrl = "https://evil.example.com"
        assertEquals("https://andsv-api.homegoing.workers.dev", store.baseUrl)
        assertEquals("https://d1yiq28wlvp26a.cloudfront.net", store.mirrorBaseUrl)
    }

    @Test
    fun legacyTokensAndQueuesSurviveMigrationAndUnsignedExtrasAreRemoved() {
        val prefs = context.getSharedPreferences("andsv", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("baseUrl", "https://andsv-api.homegoing.workers.dev")
            .putString("deviceToken", "legacy-main-token")
            .putString("mirrorBaseUrl", "https://d1yiq28wlvp26a.cloudfront.net")
            .putString("mirrorDeviceToken", "legacy-aws-token")
            .putString("mirrorDeviceId", "legacy-aws-device")
            .putString(
                "mirrorDestinations",
                "[{\"id\":\"extra1\",\"name\":\"Extra\"," +
                    "\"baseUrl\":\"https://extra.example.com\"," +
                    "\"deviceToken\":\"extra-token\",\"deviceId\":\"extra-device\"}]",
            )
            .commit()
        Outbox.get(context).enqueue("main-1", "message", "2026-12-06T10:00:00Z", "{}")
        Outbox.getMirror(context).enqueue("aws-1", "message", "2026-12-06T10:00:00Z", "{}")
        val extra = Destination("extra1", "Extra", "https://extra.example.com")
        Outbox.getFor(context, extra).enqueue("extra-1", "message", "2026-12-06T10:00:00Z", "{}")

        val destinations = store.destinations()
        assertEquals(listOf("cloudflare", "aws"), destinations.map { it.id })
        assertEquals("legacy-main-token", destinations[0].deviceToken)
        assertEquals("legacy-aws-token", destinations[1].deviceToken)
        assertEquals("legacy-aws-device", destinations[1].deviceId)
        assertTrue(store.isPaired)
        assertTrue(store.isMirrorPaired)
        // Legacy queues preserved; the unsigned extra's queue is deleted.
        assertEquals(1, Outbox.getFor(context, destinations[0]).count())
        assertEquals(1, Outbox.getFor(context, destinations[1]).count())
        assertFalse(context.getDatabasePath(Outbox.dbNameFor(extra)).exists())
    }

    @Test
    fun tamperedListIsRejectedAndIdenticalListIsUnchanged() {
        store.destinations()
        val tampered = ServerList.BUNDLED_JSON.replace("cloudfront.net", "evil.example.com")
        assertEquals(Store.ApplyResult.REJECTED, store.applyServerList(tampered))
        assertEquals(Store.ApplyResult.UNCHANGED, store.applyServerList(ServerList.BUNDLED_JSON))
        assertEquals(1, store.serverList().version)
        assertEquals(listOf("cloudflare", "aws"), store.destinations().map { it.id })
    }

    @Test
    fun removalDeletesOnlyThatQueueAndDropsItsToken() {
        val testStore = testKeyStore()
        testStore.updateDestinationCredentials("cloudflare", "cf-device", "cf-token")
        testStore.updateDestinationCredentials("aws", "aws-device", "aws-token")
        for (destination in testStore.destinations()) {
            Outbox.getFor(context, destination)
                .enqueue("row-${destination.id}", "message", "2026-12-06T10:00:00Z", "{}")
        }
        val awsDestination = testStore.destinations().first { it.id == "aws" }

        val v2 = TestSigner.signedJson(2, listOf(cloudflareEntry))
        assertEquals(Store.ApplyResult.APPLIED, testStore.applyServerList(v2))

        val destinations = testStore.destinations()
        assertEquals(listOf("cloudflare"), destinations.map { it.id })
        assertEquals("cf-token", destinations[0].deviceToken)
        assertEquals("cf-token", testStore.deviceToken)
        assertNull(testStore.mirrorDeviceToken)
        assertEquals(1, Outbox.getFor(context, destinations[0]).count())
        assertFalse(context.getDatabasePath(Outbox.dbNameFor(awsDestination)).exists())
    }

    @Test
    fun olderSignedListIsRejectedAfterNewerApplied() {
        val testStore = testKeyStore()
        testStore.destinations()
        assertEquals(
            Store.ApplyResult.APPLIED,
            testStore.applyServerList(TestSigner.signedJson(2, listOf(cloudflareEntry))),
        )
        assertEquals(
            Store.ApplyResult.REJECTED,
            testStore.applyServerList(TestSigner.signedJson(1, listOf(cloudflareEntry, awsEntry))),
        )
        assertEquals(2, testStore.serverList().version)
        assertEquals(listOf("cloudflare"), testStore.destinations().map { it.id })
    }

    @Test
    fun addedDestinationStartsUnpairedWithItsOwnQueue() {
        val testStore = testKeyStore()
        testStore.updateDestinationCredentials("cloudflare", "cf-device", "cf-token")
        val backup = entry("backup2", "Backup", "https://backup.example.com", "mirror")
        val v2 = TestSigner.signedJson(2, listOf(cloudflareEntry, awsEntry, backup))
        assertEquals(Store.ApplyResult.APPLIED, testStore.applyServerList(v2))

        val destinations = testStore.destinations()
        assertEquals(listOf("cloudflare", "aws", "backup2"), destinations.map { it.id })
        val added = destinations.first { it.id == "backup2" }
        assertFalse(added.isPaired)
        assertEquals(0, Outbox.getFor(context, added).count())

        // Queue separation: same clientId in each queue, draining one keeps others.
        for (destination in destinations) {
            Outbox.getFor(context, destination).enqueue("same", "message", "2026-12-06T10:00:00Z", "{}")
        }
        val mainQueue = Outbox.getFor(context, destinations[0])
        mainQueue.delete(mainQueue.peek(10).map { it.id })
        assertEquals(0, mainQueue.count())
        assertEquals(1, Outbox.getFor(context, destinations[1]).count())
        assertEquals(1, Outbox.getFor(context, added).count())
    }

    @Test
    fun mainRoleSwapPreservesTokensAndQueuesAndLegacyFieldsFollow() {
        val testStore = testKeyStore()
        testStore.updateDestinationCredentials("cloudflare", "cf-device", "cf-token")
        testStore.updateDestinationCredentials("aws", "aws-device", "aws-token")
        for (destination in testStore.destinations()) {
            Outbox.getFor(context, destination)
                .enqueue("row-${destination.id}", "message", "2026-12-06T10:00:00Z", "{}")
        }
        val v2 = TestSigner.signedJson(
            2,
            listOf(cloudflareEntry.copy(role = "mirror"), awsEntry.copy(role = "main")),
        )
        assertEquals(Store.ApplyResult.APPLIED, testStore.applyServerList(v2))

        assertEquals("aws", testStore.mainDestination().id)
        assertEquals("https://d1yiq28wlvp26a.cloudfront.net", testStore.baseUrl)
        assertEquals("aws-token", testStore.deviceToken)
        val cloudflare = testStore.destinations().first { it.id == "cloudflare" }
        assertEquals("cf-token", cloudflare.deviceToken)
        assertEquals(1, Outbox.getFor(context, cloudflare).count())
        assertEquals(1, Outbox.getFor(context, testStore.mainDestination()).count())
    }

    @Test
    fun enrollFailureBacksOffAndSuccessClearsIt() {
        store.destinations()
        val firstNext = store.recordEnrollFailure("aws", now = 1_000_000L)
        assertEquals(1_060_000L, firstNext)
        var aws = store.destinations().first { it.id == "aws" }
        assertEquals(1, aws.enrollFailures)
        assertEquals(firstNext, aws.nextEnrollAttemptAt)

        val secondNext = store.recordEnrollFailure("aws", now = firstNext)
        assertEquals(firstNext + 120_000L, secondNext)

        store.updateDestinationCredentials("aws", "aws-device", "aws-token")
        aws = store.destinations().first { it.id == "aws" }
        assertTrue(aws.isPaired)
        assertEquals(0, aws.enrollFailures)
        assertEquals(0L, aws.nextEnrollAttemptAt)
    }
}
