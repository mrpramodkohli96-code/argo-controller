package com.fleet.controller.service

import android.app.Activity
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
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream

class ScreenCaptureService : Service() {

    companion object {
        private const val CHANNEL_ID = "fleetpulse_screen_channel"
        private const val NOTIF_ID = 2002

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_FPS = "fps"
        const val EXTRA_QUALITY = "quality"

        @Volatile
        var isRunning: Boolean = false

        @Volatile
        var cachedResultCode: Int = Activity.RESULT_CANCELED

        @Volatile
        var cachedResultData: Intent? = null

        fun hasToken(): Boolean = cachedResultCode == Activity.RESULT_OK && cachedResultData != null
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var bgHandler: Handler? = null

    private var targetFps = 6
    private var jpegQuality = 55
    private var lastSentMs = 0L
    private var captureW = 480
    private var captureH = 960

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotification()
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        targetFps = intent.getIntExtra(EXTRA_FPS, 6).coerceIn(1, 15)
        jpegQuality = intent.getIntExtra(EXTRA_QUALITY, 55).coerceIn(20, 90)

        val code = intent.getIntExtra(EXTRA_RESULT_CODE, cachedResultCode)
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java) ?: cachedResultData
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA) ?: cachedResultData
        }

        if (code != Activity.RESULT_OK || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        cachedResultCode = code
        cachedResultData = data
        startCapture(code, data)
        return START_NOT_STICKY
    }

    private fun ensureNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "FleetPulse Screen Stream",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("FleetPulse Screen Streaming")
            .setContentText("Sharing screen to paired PC controller")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        stopCaptureResources()

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)

        val scale = 480f / dm.widthPixels.coerceAtLeast(1)
        captureW = 480
        captureH = (dm.heightPixels * scale).toInt().coerceAtLeast(320)

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(resultCode, data) ?: run {
            stopSelf()
            return
        }
        projection = proj

        val thread = HandlerThread("FleetScreenCapture").apply { start() }
        handlerThread = thread
        val handler = Handler(thread.looper)
        bgHandler = handler

        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, handler)

        val reader = ImageReader.newInstance(captureW, captureH, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                val minInterval = 1000L / targetFps
                if (now - lastSentMs < minInterval) return@setOnImageAvailableListener
                lastSentMs = now

                val plane = img.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * captureW

                val rawBmp = Bitmap.createBitmap(
                    captureW + rowPadding / pixelStride,
                    captureH,
                    Bitmap.Config.ARGB_8888
                )
                rawBmp.copyPixelsFromBuffer(buffer)
                val cropped = Bitmap.createBitmap(rawBmp, 0, 0, captureW, captureH)
                rawBmp.recycle()

                val out = ByteArrayOutputStream()
                cropped.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
                cropped.recycle()

                val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                AgentService.sendScreenFrame(b64, captureW, captureH)
            } catch (_: Throwable) {
            } finally {
                img.close()
            }
        }, handler)

        virtualDisplay = proj.createVirtualDisplay(
            "FleetPulseScreen",
            captureW,
            captureH,
            dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
        isRunning = true
    }

    private fun stopCaptureResources() {
        isRunning = false
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { projection?.stop() }
        projection = null
        runCatching { handlerThread?.quitSafely() }
        handlerThread = null
        bgHandler = null
    }

    override fun onDestroy() {
        stopCaptureResources()
        super.onDestroy()
    }
}
