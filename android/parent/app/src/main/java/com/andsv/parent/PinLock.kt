package com.andsv.parent

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The parent app's 4-digit PIN lock.
 *
 * The PIN itself is never stored. What is stored is a SHA-256 hash of the PIN mixed with a
 * random 16-byte salt, in the app's private preferences. Checking a PIN means hashing what
 * was typed with the stored salt and comparing hashes in constant time, so a wrong PIN
 * reveals nothing and the stored value cannot be turned back into the PIN.
 *
 * The PIN is the only lock: there is no biometric unlock. Nothing in the app can be
 * reached without it — [LoginActivity] asks for it before showing the sign-in screen
 * or the device list, on every launch.
 */
object PinLock {
    /** A PIN is exactly 4 digits, nothing else. */
    fun isValidPin(pin: String): Boolean = pin.length == 4 && pin.all { it.isDigit() }

    fun generateSalt(): ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }

    /** SHA-256(salt + PIN). The salt is mixed in first so two parents with the same PIN do
     * not end up with the same stored hash. */
    fun hashPin(pin: String, salt: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        digest.update(pin.toByteArray(Charsets.UTF_8))
        return digest.digest()
    }

    fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun fromHex(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        return try {
            ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        } catch (e: NumberFormatException) {
            null
        }
    }

    /** True only when [pin] hashes to [hashHex] under [saltHex]. */
    fun verify(pin: String, saltHex: String, hashHex: String): Boolean {
        if (!isValidPin(pin)) return false
        val salt = fromHex(saltHex) ?: return false
        val expected = fromHex(hashHex) ?: return false
        return MessageDigest.isEqual(hashPin(pin, salt), expected)
    }
}

/** Where the PIN hash lives: the app's private preferences, in a separate file from the
 * sign-in tokens. The PIN itself is never written here, only its salt and hash. */
class PinStorage(context: Context) {
    private val prefs = context.getSharedPreferences("andsv_parent_pin", Context.MODE_PRIVATE)

    /** True once a PIN has been set. */
    val isSet: Boolean
        get() = prefs.contains(KEY_SALT) && prefs.contains(KEY_HASH)

    /** Save a new PIN. Returns false and saves nothing when the PIN is not 4 digits. */
    fun setPin(pin: String): Boolean {
        if (!PinLock.isValidPin(pin)) return false
        val salt = PinLock.generateSalt()
        prefs.edit()
            .putString(KEY_SALT, PinLock.toHex(salt))
            .putString(KEY_HASH, PinLock.toHex(PinLock.hashPin(pin, salt)))
            .apply()
        return true
    }

    /** True only when [pin] is the PIN that was set. */
    fun verify(pin: String): Boolean {
        val saltHex = prefs.getString(KEY_SALT, null) ?: return false
        val hashHex = prefs.getString(KEY_HASH, null) ?: return false
        return PinLock.verify(pin, saltHex, hashHex)
    }

    /** Erase the PIN entirely, for example when the parent signs out after forgetting it. */
    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val KEY_SALT = "pinSalt"
        private const val KEY_HASH = "pinHash"
    }
}
