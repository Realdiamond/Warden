package com.andsv.parent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLabelTest {

    @Test
    fun knownPackagesGetRealNames() {
        assertEquals("WhatsApp", AppLabel.label("com.whatsapp"))
        assertEquals("WhatsApp Business", AppLabel.label("com.whatsapp.w4b"))
        assertEquals("TikTok", AppLabel.label("com.zhiliaoapp.musically"))
        assertEquals("Messenger", AppLabel.label("com.facebook.orca"))
        assertEquals("Instagram", AppLabel.label("com.instagram.android"))
        assertEquals("Snapchat", AppLabel.label("com.snapchat.android"))
        assertEquals("Telegram", AppLabel.label("com.telegram.messenger"))
        assertEquals("Facebook", AppLabel.label("com.facebook.katana"))
    }

    @Test
    fun shortNamesAreNeverShownRaw() {
        // These are the values the parent used to see in the app picker.
        assertEquals("TikTok", AppLabel.label("musically"))
        assertEquals("Android system", AppLabel.label("android"))
        assertEquals("WhatsApp", AppLabel.label("whatsapp"))
        // "orca" is Messenger's package tail — it must never show as "Orca".
        assertEquals("Messenger", AppLabel.label("orca"))
        assertEquals("Messenger", AppLabel.label("com.facebook.orca"))
    }

    @Test
    fun unknownPackageShowsLastPartNotRawPackage() {
        assertEquals("Chat", AppLabel.label("com.example.chat"))
        assertEquals("Unknown app", AppLabel.label(""))
        assertEquals("Unknown app", AppLabel.label(null))
    }

    @Test
    fun pickerListsEveryKnownAppEvenWithNoSavedMessages() {
        val values = AppLabel.pickerValues(emptyList())
        assertTrue(values.contains("com.whatsapp"))
        assertTrue(values.contains("com.whatsapp.w4b"))
        assertTrue(values.contains("com.zhiliaoapp.musically"))
        assertTrue(values.contains("com.facebook.orca"))
        assertTrue(values.contains("com.instagram.android"))
        assertTrue(values.contains("com.snapchat.android"))
        assertEquals(AppLabel.KNOWN_APPS.size, values.size)
    }

    @Test
    fun pickerAddsOtherSavedApps() {
        val values = AppLabel.pickerValues(listOf("com.example.chat", "musically"))
        assertTrue(values.contains("com.example.chat"))
        // "musically" is already covered by the TikTok entry, so it is not added twice.
        assertEquals(AppLabel.KNOWN_APPS.size + 1, values.size)
    }
}
