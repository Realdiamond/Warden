package com.andsv.parent

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PinLockTest {

    private lateinit var pinStorage: PinStorage

    @Before
    fun setUp() {
        pinStorage = PinStorage(ApplicationProvider.getApplicationContext())
        pinStorage.clear()
    }

    @Test
    fun noPinSetAtFirst() {
        assertFalse(pinStorage.isSet)
        assertFalse(pinStorage.verify("1234"))
    }

    @Test
    fun setValidPinThenOnlyThatPinVerifies() {
        assertTrue(pinStorage.setPin("1234"))
        assertTrue(pinStorage.isSet)
        assertTrue(pinStorage.verify("1234"))
        assertFalse(pinStorage.verify("1235"))
        assertFalse(pinStorage.verify("0000"))
        assertFalse(pinStorage.verify("4321"))
    }

    @Test
    fun invalidPinsAreRejectedAndNothingIsSaved() {
        for (bad in listOf("", "123", "12345", "12a4", "abcd", " 123", "123 ")) {
            assertFalse("should reject '$bad'", pinStorage.setPin(bad))
        }
        assertFalse(pinStorage.isSet)
        assertFalse(PinLock.isValidPin("123"))
        assertFalse(PinLock.isValidPin("12345"))
        assertFalse(PinLock.isValidPin("12a4"))
        assertTrue(PinLock.isValidPin("0000"))
    }

    @Test
    fun changingPinMakesTheOldOneStopWorking() {
        pinStorage.setPin("1234")
        assertTrue(pinStorage.setPin("9876"))
        assertFalse(pinStorage.verify("1234"))
        assertTrue(pinStorage.verify("9876"))
    }

    @Test
    fun clearRemovesThePin() {
        pinStorage.setPin("1234")
        pinStorage.clear()
        assertFalse(pinStorage.isSet)
        assertFalse(pinStorage.verify("1234"))
    }

    @Test
    fun storedValueIsAHashNotThePinItself() {
        pinStorage.setPin("1234")
        val prefs = ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSharedPreferences("andsv_parent_pin", android.content.Context.MODE_PRIVATE)
        val hash = prefs.getString("pinHash", null)
        val salt = prefs.getString("pinSalt", null)
        assertNotNull(hash)
        assertNotNull(salt)
        assertNotEquals("1234", hash)
        assertEquals(64, hash!!.length)
        assertEquals(32, salt!!.length)
    }

    @Test
    fun samePinWithDifferentSaltsHashesDifferently() {
        val first = PinLock.toHex(PinLock.hashPin("1234", PinLock.generateSalt()))
        val second = PinLock.toHex(PinLock.hashPin("1234", PinLock.generateSalt()))
        assertNotEquals(first, second)
    }

    @Test
    fun verifyAcceptsOnlyTheMatchingHash() {
        val salt = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16)
        val saltHex = PinLock.toHex(salt)
        val hashHex = PinLock.toHex(PinLock.hashPin("2468", salt))
        assertTrue(PinLock.verify("2468", saltHex, hashHex))
        assertFalse(PinLock.verify("2469", saltHex, hashHex))
        assertFalse(PinLock.verify("2468", saltHex, PinLock.toHex(PinLock.hashPin("1357", salt))))
        assertFalse(PinLock.verify("2468", "zz", hashHex))
        assertFalse(PinLock.verify("2468", saltHex, "zz"))
        assertNull(PinLock.fromHex("zz"))
        assertNull(PinLock.fromHex("abc"))
    }
}
