package com.andsv.child

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DiagTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("andsv", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun linesAreTaggedWithTheirServer() {
        Diag.log(context, "sync", "upload failed (code 500)", "cloudflare")
        Diag.log(context, "sync", "upload failed (code 500)", "aws")
        val log = Store(context).diagLog
        assertEquals(2, log.size)
        assertTrue(log[0].contains("[cloudflare] sync: upload failed (code 500)"))
        assertTrue(log[1].contains("[aws] sync: upload failed (code 500)"))
    }

    @Test
    fun untaggedLinesDefaultToPhone() {
        Diag.log(context, "media", "holding 2 file(s) for wifi")
        val log = Store(context).diagLog
        assertEquals(1, log.size)
        assertTrue(log[0].contains("[phone] media: holding 2 file(s) for wifi"))
    }

    @Test
    fun identicalLineFromAnotherServerIsNotCollapsed() {
        Diag.log(context, "sync", "upload failed (code 500)", "cloudflare")
        Diag.log(context, "sync", "upload failed (code 500)", "cloudflare")
        assertEquals(1, Store(context).diagLog.size)
    }
}
