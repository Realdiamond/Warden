package com.andsv.child

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.MessageDigest
import java.util.Base64

/**
 * Owner-signed server pipeline.
 *
 * The ONLY source of server destinations is a server list signed with the owner's
 * Ed25519 key (public half pinned below). Neither the parent dashboard, nor the
 * monitored phone, nor any server can add/remove/redirect a destination: a server
 * can only relay a list, and the phone applies it only if the signature verifies
 * and the version is newer than the cached one. The bundled v1 list below is the
 * floor — a fresh install (or a corrupt cache) starts from it.
 *
 * Canonical signed bytes are exactly
 * `JSON.stringify({version, servers})` with each server's keys in
 * id,name,url,role order and no spaces. The signature field itself is not signed.
 */
object ServerList {

    /** Raw 32-byte Ed25519 public key, base64. The private half never leaves the owner. */
    const val OWNER_PUBLIC_KEY_BASE64 = "DpacGyBxsOx53VzEUJQjgpV6/rY7m32BLTGfpqx+s1Q="

    /** Bundled signed list v1: Cloudflare main + AWS mirror. */
    const val BUNDLED_JSON =
        """{"version":1,"servers":[{"id":"cloudflare","name":"Cloudflare (main)","url":"https://andsv-api.homegoing.workers.dev","role":"main"},{"id":"aws","name":"AWS (mirror)","url":"https://d1yiq28wlvp26a.cloudfront.net","role":"mirror"}],"signature":"QOyIPAPJB6yH9eM6u/N90rqxeojggAvHAu0UBkkLv/hISCD2gVKnFE8vM1L3/8h3BUINJyQYHIRB59+ADqonAQ=="}"""

    const val ROLE_MAIN = "main"
    const val ROLE_MIRROR = "mirror"

    private const val MAX_SERVERS = 16
    private const val MAX_NAME_LENGTH = 80
    private val ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")

    data class Entry(
        val id: String,
        val name: String,
        val url: String,
        val role: String,
    ) {
        val isMain: Boolean get() = role == ROLE_MAIN
    }

    data class Parsed(
        val version: Int,
        val servers: List<Entry>,
        val signature: String,
    ) {
        val main: Entry get() = servers.first { it.isMain }
    }

    private val bundledParsed: Parsed? by lazy { parseAndVerify(BUNDLED_JSON) }

    /** The bundled list, verified against the pinned owner key. Null only if the APK is corrupt. */
    fun bundled(): Parsed? = bundledParsed

    /**
     * Parse and fully validate a signed list: strict shape, HTTPS-only URLs,
     * exactly one main, unique ids/URLs, and a valid owner signature over the
     * canonical bytes. Returns null on ANY problem — callers keep the cached list.
     * [publicKeyBase64] is injectable only so unit tests can sign test lists with
     * a test key; production always uses the pinned owner key.
     */
    fun parseAndVerify(raw: String, publicKeyBase64: String = OWNER_PUBLIC_KEY_BASE64): Parsed? {
        return try {
            val root = JSONObject(raw)
            if (keysOf(root) != setOf("version", "servers", "signature")) return null

            val versionValue = root.get("version")
            val version = when (versionValue) {
                is Int -> versionValue
                is Long -> if (versionValue in 1..Int.MAX_VALUE.toLong()) versionValue.toInt() else return null
                else -> return null
            }
            if (version < 1) return null

            val serversJson = root.get("servers") as? JSONArray ?: return null
            if (serversJson.length() !in 1..MAX_SERVERS) return null
            val servers = ArrayList<Entry>(serversJson.length())
            for (i in 0 until serversJson.length()) {
                val o = serversJson.optJSONObject(i) ?: return null
                if (keysOf(o) != setOf("id", "name", "url", "role")) return null
                val id = o.get("id") as? String ?: return null
                val name = o.get("name") as? String ?: return null
                val url = o.get("url") as? String ?: return null
                val role = o.get("role") as? String ?: return null
                if (!ID_PATTERN.matches(id)) return null
                // "primary" is the pre-pipeline synthetic destination id; allowing it
                // in a signed list would alias the legacy primary queue.
                if (id == Store.PRIMARY_DESTINATION_ID) return null
                if (name.isBlank() || name.length > MAX_NAME_LENGTH || name.any { it.isISOControl() }) return null
                if (role != ROLE_MAIN && role != ROLE_MIRROR) return null
                // HTTPS only, and the URL must already be in normalized form
                // (no trailing slash, no query/fragment/userinfo) so the address
                // the phone sends to is exactly the address the owner signed.
                val normalized = Store.normalizeHttpsUrl(url) ?: return null
                if (normalized != url) return null
                val parsedUrl = java.net.URL(url)
                if (parsedUrl.query != null || parsedUrl.ref != null) return null
                servers.add(Entry(id, name, url, role))
            }
            if (servers.count { it.isMain } != 1) return null
            if (servers.map { it.id }.toSet().size != servers.size) return null
            if (servers.map { it.url.lowercase() }.toSet().size != servers.size) return null

            val signature = root.get("signature") as? String ?: return null
            val signatureBytes = decodeBase64Strict(signature, 64) ?: return null
            val publicKey = decodeBase64Strict(publicKeyBase64, 32) ?: return null
            val canonical = canonicalBytes(version, servers)
            if (!Ed25519.verify(publicKey, canonical, signatureBytes)) return null
            Parsed(version, servers, signature)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Version gate against the cached list: strictly newer wins; the same version
     * is accepted only when the server set is identical (a re-served copy);
     * anything older, or same-version-but-different, is rejected.
     */
    fun accepts(candidate: Parsed, cached: Parsed): Boolean = when {
        candidate.version > cached.version -> true
        candidate.version == cached.version -> candidate.servers == cached.servers
        else -> false
    }

    /** Canonical signed bytes: JSON.stringify({version,servers}), keys id,name,url,role, no spaces. */
    internal fun canonicalBytes(version: Int, servers: List<Entry>): ByteArray {
        val sb = StringBuilder()
        sb.append("{\"version\":").append(version).append(",\"servers\":[")
        servers.forEachIndexed { index, s ->
            if (index > 0) sb.append(',')
            sb.append("{\"id\":").append(jsonString(s.id))
                .append(",\"name\":").append(jsonString(s.name))
                .append(",\"url\":").append(jsonString(s.url))
                .append(",\"role\":").append(jsonString(s.role))
                .append('}')
        }
        sb.append("]}")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    /** JSON.stringify-compatible string escaping for the values we allow (no control chars). */
    private fun jsonString(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) {
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun keysOf(obj: JSONObject): Set<String> {
        val keys = mutableSetOf<String>()
        val iterator = obj.keys()
        while (iterator.hasNext()) keys.add(iterator.next())
        return keys
    }

    /** Strict base64: exact decoded length and canonical re-encoding (no whitespace variants). */
    private fun decodeBase64Strict(value: String, expectedLength: Int): ByteArray? = try {
        val decoded = Base64.getDecoder().decode(value)
        if (decoded.size != expectedLength) {
            null
        } else if (Base64.getEncoder().encodeToString(decoded) != value) {
            null
        } else {
            decoded
        }
    } catch (_: Exception) {
        null
    }
}

/**
 * Pure-Kotlin Ed25519 verification (RFC 8032), BigInteger arithmetic in extended
 * twisted-Edwards coordinates. No new dependency and works on minSdk 26, where
 * the platform has no Ed25519. Verification only — there is deliberately no
 * signing code in the app. Equation: [S]B = R + [k]A with
 * k = SHA-512(R || A || M) mod L, S < L, and both points strictly decoded
 * (canonical y, on-curve, no x=0-with-sign-bit).
 */
internal object Ed25519 {

    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    internal val L: BigInteger = BigInteger.ONE.shiftLeft(252)
        .add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665)
        .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
    private val I: BigInteger = BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)
    private val TWO_D: BigInteger = D.shiftLeft(1).mod(P)

    internal data class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

    private val BASE: Point by lazy {
        val by = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P)
        val bx = recoverX(by, signBit = 0) ?: error("base point")
        Point(bx, by, BigInteger.ONE, bx.multiply(by).mod(P))
    }

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        val a = decodePoint(publicKey) ?: return false
        val rEncoded = signature.copyOfRange(0, 32)
        val r = decodePoint(rEncoded) ?: return false
        val s = littleEndianToBigInteger(signature.copyOfRange(32, 64))
        if (s >= L) return false
        val hash = MessageDigest.getInstance("SHA-512").apply {
            update(rEncoded)
            update(publicKey)
            update(message)
        }.digest()
        val k = littleEndianToBigInteger(hash).mod(L)
        val left = multiply(BASE, s)
        val right = add(r, multiply(a, k))
        return pointsEqual(left, right)
    }

    /** [scalar]B — exposed internally so unit tests can sign test vectors with a test key. */
    internal fun multiplyBase(scalar: BigInteger): Point = multiply(BASE, scalar)

    /** Canonical point encoding: little-endian y with the x sign bit on top. */
    internal fun encodePoint(point: Point): ByteArray {
        val zInv = point.z.modInverse(P)
        val x = point.x.multiply(zInv).mod(P)
        val y = point.y.multiply(zInv).mod(P)
        val out = bigIntegerToLittleEndian(y, 32)
        if (x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    private fun decodePoint(encoded: ByteArray): Point? {
        val signBit = (encoded[31].toInt() shr 7) and 1
        val yBytes = encoded.copyOf()
        yBytes[31] = (yBytes[31].toInt() and 0x7f).toByte()
        val y = littleEndianToBigInteger(yBytes)
        if (y >= P) return null // non-canonical
        val x = recoverX(y, signBit) ?: return null
        if (x.signum() == 0 && signBit == 1) return null
        return Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    /** x = sqrt((y^2-1)/(d*y^2+1)) for p = 5 (mod 8), adjusted to the sign bit. */
    private fun recoverX(y: BigInteger, signBit: Int): BigInteger? {
        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)
        val xx = u.multiply(v.modInverse(P)).mod(P)
        var x = xx.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (x.multiply(x).mod(P) != xx) {
            x = x.multiply(I).mod(P)
        }
        if (x.multiply(x).mod(P) != xx) return null
        // x = 0 has no sign; decodePoint rejects it with the sign bit set.
        if (x.signum() != 0 && x.testBit(0) != (signBit == 1)) x = P.subtract(x)
        return x
    }

    private fun add(p: Point, q: Point): Point {
        val a = p.y.subtract(p.x).multiply(q.y.subtract(q.x)).mod(P)
        val b = p.y.add(p.x).multiply(q.y.add(q.x)).mod(P)
        val c = TWO_D.multiply(p.t).multiply(q.t).mod(P)
        val d = p.z.multiply(q.z).shiftLeft(1).mod(P)
        val e = b.subtract(a).mod(P)
        val f = d.subtract(c).mod(P)
        val g = d.add(c).mod(P)
        val h = b.add(a).mod(P)
        return Point(
            e.multiply(f).mod(P),
            g.multiply(h).mod(P),
            f.multiply(g).mod(P),
            e.multiply(h).mod(P),
        )
    }

    private fun double(p: Point): Point {
        val a = p.x.multiply(p.x).mod(P)
        val b = p.y.multiply(p.y).mod(P)
        val c = p.z.multiply(p.z).shiftLeft(1).mod(P)
        val d = a.negate().mod(P)
        val e = p.x.add(p.y).let { it.multiply(it) }.subtract(a).subtract(b).mod(P)
        val g = d.add(b).mod(P)
        val f = g.subtract(c).mod(P)
        val h = d.subtract(b).mod(P)
        return Point(
            e.multiply(f).mod(P),
            g.multiply(h).mod(P),
            f.multiply(g).mod(P),
            e.multiply(h).mod(P),
        )
    }

    private fun multiply(point: Point, scalar: BigInteger): Point {
        var result = IDENTITY
        var addend = point
        var e = scalar
        while (e.signum() > 0) {
            if (e.testBit(0)) result = add(result, addend)
            addend = double(addend)
            e = e.shiftRight(1)
        }
        return result
    }

    private fun pointsEqual(p: Point, q: Point): Boolean =
        p.x.multiply(q.z).subtract(q.x.multiply(p.z)).mod(P).signum() == 0 &&
            p.y.multiply(q.z).subtract(q.y.multiply(p.z)).mod(P).signum() == 0

    internal fun littleEndianToBigInteger(bytes: ByteArray): BigInteger {
        val reversed = ByteArray(bytes.size + 1)
        for (i in bytes.indices) reversed[bytes.size - i] = bytes[i]
        return BigInteger(reversed)
    }

    internal fun bigIntegerToLittleEndian(value: BigInteger, length: Int): ByteArray {
        val bigEndian = value.toByteArray()
        val out = ByteArray(length)
        var i = 0
        while (i < length && i < bigEndian.size) {
            out[i] = bigEndian[bigEndian.size - 1 - i]
            i++
        }
        return out
    }
}
