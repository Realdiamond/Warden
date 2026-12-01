package com.andsv.child

import android.database.ContentObserver
import android.net.Uri
import android.os.Handler

/**
 * Fires the moment new media is indexed, so a captured file is copied into our private queue within
 * seconds instead of waiting for the next periodic scan — shrinking the window in which a quickly
 * deleted photo could slip past. Debounced, and the heavy work runs on a caller-provided launcher.
 */
class MediaObserver(handler: Handler, private val onChanged: () -> Unit) : ContentObserver(handler) {

    @Volatile
    private var lastRunMs = 0L

    override fun onChange(selfChange: Boolean, uri: Uri?) {
        val now = System.currentTimeMillis()
        if (now - lastRunMs < DEBOUNCE_MS) return
        lastRunMs = now
        try {
            onChanged()
        } catch (_: Throwable) {
            // never throw from a system callback
        }
    }

    companion object {
        private const val DEBOUNCE_MS = 4000L
    }
}
