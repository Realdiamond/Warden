package com.andsv.child

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.MessageDigest
import java.util.Base64

/**
 * Test-only Ed25519 signer (RFC 8032) so tests can produce validly signed
 * lists with a test key. Production code contains verification only.
 */
object TestSigner {
    private val seed = ByteArray(32) { (it + 1).toByte() }
    private val hash = MessageDigest.getInstance("SHA-512").digest(seed)
    private val scalarBytes = hash.copyOfRange(0, 32).also {
        it[0] = (it[0].toInt() and 248).toByte()
        it[31] = ((it[31].toInt() and 63) or 64).toByte()
    }
    private val scalar = Ed25519.littleEndianToBigInteger(scalarBytes)
    private val prefix = hash.copyOfRange(32, 64)
    private val publicKeyBytes = Ed25519.encodePoint(Ed25519.multiplyBase(scalar))
    val publicKeyBase64: String = Base64.getEncoder().encodeToString(publicKeyBytes)

    fun signedJson(version: Int, servers: List<ServerList.Entry>): String {
        val message = ServerList.canonicalBytes(version, servers)
        val r = Ed25519.littleEndianToBigInteger(
            MessageDigest.getInstance("SHA-512").apply {
                update(prefix)
                update(message)
            }.digest(),
        ).mod(Ed25519.L)
        val rEncoded = Ed25519.encodePoint(Ed25519.multiplyBase(r))
        val k = Ed25519.littleEndianToBigInteger(
            MessageDigest.getInstance("SHA-512").apply {
                update(rEncoded)
                update(publicKeyBytes)
                update(message)
            }.digest(),
        ).mod(Ed25519.L)
        val s = r.add(k.multiply(scalar)).mod(Ed25519.L)
        val signature = rEncoded + Ed25519.bigIntegerToLittleEndian(s, 32)
        val canonical = String(message, Charsets.UTF_8)
        return canonical.dropLast(1) +
            ",\"signature\":\"" + Base64.getEncoder().encodeToString(signature) + "\"}"
    }
}

@RunWith(RobolectricTestRunner::class)
class ServerListTest {

    private val cloudflare = ServerList.Entry(
        "cloudflare", "Cloudflare (main)", "https://andsv-api.homegoing.workers.dev", "main",
    )
    private val aws = ServerList.Entry(
        "aws", "AWS (mirror)", "https://d1yiq28wlvp26a.cloudfront.net", "mirror",
    )

    @Test
    fun bundledV1VerifiesAgainstOwnerKey() {
        val parsed = ServerList.parseAndVerify(ServerList.BUNDLED_JSON)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.version)
        assertEquals(listOf(cloudflare, aws), parsed.servers)
        assertEquals(cloudflare, parsed.main)
        assertNotNull(ServerList.bundled())
    }

    @Test
    fun canonicalBytesMatchJsonStringifyForm() {
        val canonical = String(ServerList.canonicalBytes(1, listOf(cloudflare, aws)), Charsets.UTF_8)
        assertEquals(
            "{\"version\":1,\"servers\":[" +
                "{\"id\":\"cloudflare\",\"name\":\"Cloudflare (main)\"," +
                "\"url\":\"https://andsv-api.homegoing.workers.dev\",\"role\":\"main\"}," +
                "{\"id\":\"aws\",\"name\":\"AWS (mirror)\"," +
                "\"url\":\"https://d1yiq28wlvp26a.cloudfront.net\",\"role\":\"mirror\"}]}",
            canonical,
        )
    }

    @Test
    fun tamperedBundledListIsRejected() {
        // Redirecting the mirror, renaming, bumping the version, or flipping the
        // signature all break verification.
        assertNull(
            ServerList.parseAndVerify(
                ServerList.BUNDLED_JSON.replace("d1yiq28wlvp26a.cloudfront.net", "evil.example.com"),
            ),
        )
        assertNull(ServerList.parseAndVerify(ServerList.BUNDLED_JSON.replace("AWS (mirror)", "AWS (evil)")))
        assertNull(ServerList.parseAndVerify(ServerList.BUNDLED_JSON.replace("\"version\":1", "\"version\":99")))
        assertNull(ServerList.parseAndVerify(ServerList.BUNDLED_JSON.replace("\"signature\":\"Q", "\"signature\":\"R")))
        assertNull(ServerList.parseAndVerify("not json"))
        assertNull(ServerList.parseAndVerify("{}"))
    }

    @Test
    fun listSignedByAnotherKeyIsRejectedByOwnerKey() {
        val raw = TestSigner.signedJson(2, listOf(cloudflare))
        assertNull(ServerList.parseAndVerify(raw))
        assertNotNull(ServerList.parseAndVerify(raw, TestSigner.publicKeyBase64))
    }

    @Test
    fun structuralRulesAreEnforcedEvenWithValidSignature() {
        fun rejected(servers: List<ServerList.Entry>) {
            val raw = TestSigner.signedJson(2, servers)
            assertNull(raw, ServerList.parseAndVerify(raw, TestSigner.publicKeyBase64))
        }
        // Non-HTTPS and non-normalized URLs.
        rejected(listOf(cloudflare.copy(url = "http://andsv-api.homegoing.workers.dev")))
        rejected(listOf(cloudflare.copy(url = "https://andsv-api.homegoing.workers.dev/")))
        rejected(listOf(cloudflare.copy(url = "https://andsv-api.homegoing.workers.dev?x=1")))
        // Exactly one main.
        rejected(listOf(cloudflare, aws.copy(role = "main")))
        rejected(listOf(cloudflare.copy(role = "mirror"), aws))
        rejected(listOf(cloudflare.copy(role = "owner")))
        // Unique ids and URLs.
        rejected(listOf(cloudflare, aws.copy(id = "cloudflare")))
        rejected(listOf(cloudflare, aws.copy(url = cloudflare.url)))
        // Reserved legacy id and malformed ids.
        rejected(listOf(cloudflare.copy(id = "primary")))
        rejected(listOf(cloudflare.copy(id = "bad id!")))
    }

    @Test
    fun extraUnsignedFieldsAreRejected() {
        val raw = TestSigner.signedJson(2, listOf(cloudflare))
            .replace("\"signature\"", "\"extra\":1,\"signature\"")
        assertNull(ServerList.parseAndVerify(raw, TestSigner.publicKeyBase64))
    }

    @Test
    fun versionGateRejectsOldAndSameVersionDifferent() {
        val v1 = ServerList.Parsed(1, listOf(cloudflare, aws), "")
        val v1Different = ServerList.Parsed(1, listOf(cloudflare), "")
        val v2 = ServerList.Parsed(2, listOf(cloudflare), "")
        assertTrue(ServerList.accepts(v2, v1))
        assertTrue(ServerList.accepts(v1, v1))
        assertFalse(ServerList.accepts(v1Different, v1))
        assertFalse(ServerList.accepts(v1, v2))
    }
}
