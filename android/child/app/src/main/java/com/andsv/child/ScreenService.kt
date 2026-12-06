package com.andsv.child

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Captures the screen (MediaProjection) and streams JPEG frames to the relay while a parent is
 * watching. Also receives tap commands and performs them through the accessibility service
 * (remote control). A permanent notice stays up while this runs.
 */
class ScreenService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var ws: WebSocket? = null

    @Volatile private var viewers = 0
    @Volatile private var hadViewer = false
    // Frames are throttled to this interval. Idle (just watching) stays low to save battery and
    // bandwidth; while a parent is actively controlling, the viewer asks us to speed up so taps and
    // scrolls feel responsive.
    @Volatile private var frameIntervalMs = FRAME_INTERVAL_IDLE
    private var lastSent = 0L
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    // When the last viewer leaves we stop sharing shortly after, so the screen-share indicator and
    // notification go away on the phone (a brief grace tolerates a page reload / reconnect).
    private val stopWhenUnwatched = Runnable { stopSharing() }
    // Armed but never watched: stop after a timeout so screen sharing cannot stay on
    // indefinitely waiting for a viewer who never comes.
    private val stopWhenNeverWatched = Runnable {
        if (!hadViewer) {
            Diag.log(this, "screen", "no viewer connected; stopping screen share")
            stopSharing()
        }
    }
    @Volatile private var stopping = false
    private lateinit var store: Store
    private var screenW = 0
    private var screenH = 0
    private var capW = 0
    private var capH = 0

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Becoming a foreground service can itself fail on some OEMs (MIUI restrictions, missing
        // notification permission). If it throws, stop cleanly instead of crashing the app.
        try {
            startInForeground()
        } catch (t: Throwable) {
            stopSelf()
            return START_NOT_STICKY
        }
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (code == 0 || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        // MediaProjection APIs are strict on newer Android versions and vary by OEM; a failure here
        // must stop the service cleanly, not crash the app.
        try {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            screenW = metrics.widthPixels
            screenH = metrics.heightPixels
            val scale = minOf(1f, MAX_WIDTH.toFloat() / screenW)
            capW = (screenW * scale).toInt().coerceAtLeast(1)
            capH = (screenH * scale).toInt().coerceAtLeast(1)

            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = manager.getMediaProjection(code, data)
            if (proj == null) {
                cleanup()
                stopSelf()
                return START_NOT_STICKY
            }
            projection = proj
            // Android 14+ requires a registered callback before createVirtualDisplay.
            proj.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    cleanup()
                    stopSelf()
                }
            }, null)

            val imageReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
            reader = imageReader
            virtualDisplay = proj.createVirtualDisplay(
                "andsv-screen",
                capW,
                capH,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.surface,
                null,
                null,
            )
            imageReader.setOnImageAvailableListener({ r -> onFrame(r) }, null)
            mainHandler.postDelayed(stopWhenNeverWatched, ARMED_TIMEOUT_MS)
            connect()
            return START_STICKY
        } catch (t: Throwable) {
            cleanup()
            stopSelf()
            return START_NOT_STICKY
        }
    }

    private fun connect() {
        // Live screen goes to the signed main destination only (legacy fields follow it).
        val token = store.deviceToken ?: return
        val base = store.baseUrl.replace("https://", "wss://").replace("http://", "ws://")
        val request = Request.Builder().url("$base/v1/stream/source?token=$token").build()
        ws = OkHttpClient().newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(JSONObject().put("type", "meta").put("w", screenW).put("h", screenH).toString())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    try {
                        val j = JSONObject(text)
                        when (j.optString("type")) {
                            "viewers" -> {
                                viewers = j.optInt("count", 0)
                                if (viewers > 0) {
                                    hadViewer = true
                                    mainHandler.removeCallbacks(stopWhenNeverWatched)
                                    mainHandler.removeCallbacks(stopWhenUnwatched)
                                } else {
                                    frameIntervalMs = FRAME_INTERVAL_IDLE
                                    // Only stop once a viewer has actually connected and then left —
                                    // not while first armed and waiting for the parent to open it.
                                    if (hadViewer) {
                                        mainHandler.removeCallbacks(stopWhenUnwatched)
                                        mainHandler.postDelayed(stopWhenUnwatched, VIEWER_GONE_GRACE_MS)
                                    }
                                }
                            }
                            // The viewer pressed Stop: end sharing right away (no grace delay).
                            "stopshare" -> mainHandler.post { stopSharing() }
                            // The viewer toggled Control: speed up while on, slow down when off.
                            "control" -> frameIntervalMs =
                                if (j.optBoolean("on")) FRAME_INTERVAL_ACTIVE else FRAME_INTERVAL_IDLE
                            "tap" -> ChatReaderService.instance?.tap(
                                j.optDouble("x").toFloat(),
                                j.optDouble("y").toFloat(),
                            )
                            "swipe" -> ChatReaderService.instance?.swipe(
                                j.optDouble("x1").toFloat(),
                                j.optDouble("y1").toFloat(),
                                j.optDouble("x2").toFloat(),
                                j.optDouble("y2").toFloat(),
                                j.optLong("ms", 200),
                            )
                            "longpress" -> ChatReaderService.instance?.longPress(
                                j.optDouble("x").toFloat(),
                                j.optDouble("y").toFloat(),
                            )
                            "text" -> ChatReaderService.instance?.typeText(j.optString("text"))
                            "key" -> ChatReaderService.instance?.globalKey(j.optString("key"))
                        }
                    } catch (e: Exception) {
                        // ignore malformed control message
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    // Connection lost: end sharing cleanly instead of staying armed forever.
                    if (!stopping) {
                        Diag.log(this@ScreenService, "screen", "connection failed; stopping screen share")
                        mainHandler.post { stopSharing() }
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!stopping) mainHandler.post { stopSharing() }
                }
            },
        )
    }

    private fun onFrame(r: ImageReader) {
        val image = try {
            r.acquireLatestImage()
        } catch (e: Exception) {
            null
        } ?: return
        try {
            if (viewers <= 0) return
            val now = System.currentTimeMillis()
            if (now - lastSent < frameIntervalMs) return
            lastSent = now

            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * capW
            val bmp = Bitmap.createBitmap(capW + rowPadding / pixelStride, capH, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(plane.buffer)
            val out = if (rowPadding == 0) bmp else Bitmap.createBitmap(bmp, 0, 0, capW, capH)

            val baos = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, 40, baos)
            ws?.send(baos.toByteArray().toByteString())

            if (out !== bmp) bmp.recycle()
            out.recycle()
        } catch (e: Exception) {
            // skip this frame
        } finally {
            image.close()
        }
    }

    private fun startInForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.screen_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.screen_notice_title))
            .setContentText(getString(R.string.screen_notice_text))
            .setSmallIcon(R.drawable.ic_notice)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun cleanup() {
        try {
            ws?.close(1000, null)
        } catch (e: Exception) {
            // ignore
        }
        virtualDisplay?.release()
        reader?.close()
        projection?.stop()
        ws = null
        virtualDisplay = null
        reader = null
        projection = null
    }

    /** End screen sharing fully: release the projection (removes the system indicator) and stop. */
    private fun stopSharing() {
        stopping = true
        mainHandler.removeCallbacks(stopWhenUnwatched)
        mainHandler.removeCallbacks(stopWhenNeverWatched)
        cleanup()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Throwable) {
        }
        stopSelf()
    }

    override fun onDestroy() {
        stopping = true
        mainHandler.removeCallbacks(stopWhenUnwatched)
        mainHandler.removeCallbacks(stopWhenNeverWatched)
        cleanup()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val NOTIF_ID = 1002
        private const val CHANNEL = "andsv_screen"
        private const val FRAME_INTERVAL_IDLE = 500L // ~2 frames/second while just watching
        private const val FRAME_INTERVAL_ACTIVE = 200L // ~5 frames/second while controlling
        private const val VIEWER_GONE_GRACE_MS = 4000L
        private const val ARMED_TIMEOUT_MS = 5L * 60 * 1000 // stop if no viewer within 5 minutes // stop sharing this long after the last viewer
        private const val MAX_WIDTH = 480
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"

        fun start(context: Context, code: Int, data: Intent) {
            val intent = Intent(context, ScreenService::class.java)
            intent.putExtra(EXTRA_CODE, code)
            intent.putExtra(EXTRA_DATA, data)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Throwable) {
                // Screen share couldn't start; the caller shows the "couldn't start" toast.
            }
        }
    }
}
