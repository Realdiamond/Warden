package com.andsv.child

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import java.io.File

/**
 * Direct in-call recording, for Android 8.1 and below ONLY. From Android 9 the OS blocks apps from
 * capturing the call audio, so on 9+ this does nothing and the native-recorder harvester (in
 * MediaHarvester) is the path instead.
 *
 * On a supported phone it listens for the call going off-hook, records to a temp file, and on hang-up
 * hands the file to the media pipeline. Needs the microphone (RECORD_AUDIO) permission. Entirely
 * best-effort and wrapped so nothing here can crash the service — if the audio source is unavailable
 * on a given phone, it simply records nothing.
 */
class CallRecorder(private val context: Context) {

    private var telephony: TelephonyManager? = null
    private var listener: PhoneStateListener? = null
    private var recorder: MediaRecorder? = null
    private var outFile: File? = null
    private var currentNumber: String? = null
    private var started = false

    /** Whether this phone can record calls in-app (Android <= 8.1). */
    fun isSupported(): Boolean = Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1

    fun start() {
        if (started || !isSupported()) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            @Suppress("DEPRECATION")
            val l = object : PhoneStateListener() {
                override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                    try {
                        when (state) {
                            TelephonyManager.CALL_STATE_RINGING ->
                                if (!phoneNumber.isNullOrBlank()) currentNumber = phoneNumber
                            TelephonyManager.CALL_STATE_OFFHOOK -> {
                                if (!phoneNumber.isNullOrBlank()) currentNumber = phoneNumber
                                startRecording()
                            }
                            TelephonyManager.CALL_STATE_IDLE -> stopRecording()
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
            @Suppress("DEPRECATION")
            tm.listen(l, PhoneStateListener.LISTEN_CALL_STATE)
            telephony = tm
            listener = l
            started = true
        } catch (_: Throwable) {
        }
    }

    private fun startRecording() {
        if (recorder != null) return
        if (!Store(context).captureCalls) {
            Diag.log(context, "call", "call capture is off; not recording")
            return
        }
        val f = File(context.cacheDir, "call_${System.currentTimeMillis()}.m4a")
        // Prefer the actual call audio, degrading to communication/mic if the OEM blocks it.
        for (src in intArrayOf(
            MediaRecorder.AudioSource.VOICE_CALL,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC,
        )) {
            try {
                @Suppress("DEPRECATION")
                val r = MediaRecorder()
                r.setAudioSource(src)
                r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setOutputFile(f.absolutePath)
                r.prepare()
                r.start()
                recorder = r
                outFile = f
                Diag.log(context, "call", "recording started (audio source $src)")
                return
            } catch (_: Throwable) {
                // try the next source
            }
        }
        Diag.log(context, "call", "could not start recording (no usable audio source on this phone)")
    }

    private fun stopRecording() {
        val r = recorder ?: return
        val f = outFile
        recorder = null
        outFile = null
        try {
            r.stop()
        } catch (_: Throwable) {
        }
        try {
            r.release()
        } catch (_: Throwable) {
        }
        val number = currentNumber
        currentNumber = null
        if (f != null && f.exists() && f.length() > 0) {
            MediaHarvester.enqueueFile(context, f, "call", "audio/mp4", number, null)
            try {
                f.delete()
            } catch (_: Throwable) {
            }
        }
    }

    fun stop() {
        try {
            @Suppress("DEPRECATION")
            listener?.let { telephony?.listen(it, PhoneStateListener.LISTEN_NONE) }
        } catch (_: Throwable) {
        }
        stopRecording()
        started = false
        listener = null
        telephony = null
    }
}
