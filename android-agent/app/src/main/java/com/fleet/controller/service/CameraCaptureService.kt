package com.fleet.controller.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.fleet.controller.control.DeviceController
import com.fleet.controller.data.AgentPrefs
import okhttp3.OkHttpClient
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class CameraCaptureService : Service() {

    companion object {
        private const val CHANNEL_ID = "fleetpulse_camera_channel"
        private const val NOTIF_ID = 2003

        const val ACTION_PHOTO = "com.fleet.controller.ACTION_PHOTO"
        const val ACTION_VIDEO = "com.fleet.controller.ACTION_VIDEO"
        const val ACTION_STOP_VIDEO = "com.fleet.controller.ACTION_STOP_VIDEO"
        const val ACTION_PREVIEW_START = "com.fleet.controller.ACTION_PREVIEW_START"
        const val ACTION_PREVIEW_STOP = "com.fleet.controller.ACTION_PREVIEW_STOP"
        const val EXTRA_CAMERA = "camera"
        const val EXTRA_CAMERA_ID = "camera_id"
        const val EXTRA_DURATION_SEC = "duration_sec"

        @Volatile
        var activeInstance: CameraCaptureService? = null

        @Volatile
        var isPreviewing: Boolean = false

        fun startPreview(context: Context, camera: String, cameraId: String = "") {
            val intent = Intent(context, CameraCaptureService::class.java).apply {
                action = ACTION_PREVIEW_START
                putExtra(EXTRA_CAMERA, camera)
                putExtra(EXTRA_CAMERA_ID, cameraId)
            }
            startCompat(context, intent)
        }

        fun stopPreview() {
            activeInstance?.stopPreviewAndClose()
        }

        fun setZoom(zoom: Float) {
            activeInstance?.applyZoom(zoom)
        }

        fun setFlash(on: Boolean) {
            activeInstance?.applyFlash(on)
        }

        fun startPhoto(context: Context, camera: String, cameraId: String = "") {
            val intent = Intent(context, CameraCaptureService::class.java).apply {
                action = ACTION_PHOTO
                putExtra(EXTRA_CAMERA, camera)
                putExtra(EXTRA_CAMERA_ID, cameraId)
            }
            startCompat(context, intent)
        }

        fun startVideo(context: Context, camera: String, durationSec: Int, cameraId: String = "") {
            val intent = Intent(context, CameraCaptureService::class.java).apply {
                action = ACTION_VIDEO
                putExtra(EXTRA_CAMERA, camera)
                putExtra(EXTRA_CAMERA_ID, cameraId)
                putExtra(EXTRA_DURATION_SEC, durationSec)
            }
            startCompat(context, intent)
        }

        fun stopVideo(context: Context) {
            activeInstance?.stopVideoAndUpload()
        }

        private fun startCompat(context: Context, intent: Intent) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var mediaRecorder: MediaRecorder? = null
    private var currentVideoFile: File? = null
    private var isRecording = false
    private var previewBuilder: CaptureRequest.Builder? = null
    private var activeCameraId: String = ""
    private var lastFrameMs: Long = 0L
    private var currentZoom: Float = 1.0f
    private var currentFlashOn: Boolean = false
    private val autoStopVideoRunnable = Runnable { stopVideoAndUpload() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        camThread = HandlerThread("FleetCamera").apply { start() }
        camHandler = Handler(camThread!!.looper)
    }

    private fun ensureForeground(includeMic: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Argo Camera", NotificationManager.IMPORTANCE_LOW)
        )
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Argo Camera Active")
            .setContentText("Streaming/capturing media for paired PC")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val hasMic = includeMic && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val fgsType = if (hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            runCatching { startForeground(NOTIF_ID, notif, fgsType) }
                .onFailure { startForeground(NOTIF_ID, notif) }
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val act = intent?.action
        ensureForeground(includeMic = (act == ACTION_VIDEO))
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (act) {
            ACTION_PHOTO -> capturePhoto(
                intent.getStringExtra(EXTRA_CAMERA) ?: "back",
                intent.getStringExtra(EXTRA_CAMERA_ID).orEmpty()
            )
            ACTION_VIDEO -> startVideo(
                intent.getStringExtra(EXTRA_CAMERA) ?: "back",
                intent.getIntExtra(EXTRA_DURATION_SEC, 0).coerceAtLeast(0),
                intent.getStringExtra(EXTRA_CAMERA_ID).orEmpty()
            )
            ACTION_STOP_VIDEO -> stopVideoAndUpload()
            ACTION_PREVIEW_START -> startLivePreview(
                intent.getStringExtra(EXTRA_CAMERA) ?: "back",
                intent.getStringExtra(EXTRA_CAMERA_ID).orEmpty()
            )
            ACTION_PREVIEW_STOP -> stopPreviewAndClose()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun pickCameraId(facing: String, explicitId: String = ""): String? {
        val mgr = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        if (explicitId.isNotBlank() && mgr.cameraIdList.contains(explicitId)) {
            return explicitId
        }
        val targetLens = if (facing.equals("front", ignoreCase = true)) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        for (id in mgr.cameraIdList) {
            val chars = mgr.getCameraCharacteristics(id)
            if (chars.get(CameraCharacteristics.LENS_FACING) == targetLens) return id
        }
        return mgr.cameraIdList.firstOrNull()
    }

    private fun outputFile(prefix: String, ext: String): File {
        // Save ONLY to app temp cache — uploaded to PC and deleted immediately so nothing stays on phone!
        val dir = File(cacheDir, "argo_tmp")
        if (!dir.exists()) dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return File(dir, "${prefix}_${stamp}.$ext")
    }

    @SuppressLint("MissingPermission")
    private fun capturePhoto(facing: String, explicitId: String = "") {
        cleanupCameraOnly()
        val mgr = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = pickCameraId(facing, explicitId) ?: run { stopSelf(); return }
        val chars = mgr.getCameraCharacteristics(camId)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val jpegSizes = map?.getOutputSizes(ImageFormat.JPEG)
        val chosen = jpegSizes?.filter { it.width <= 1920 }?.maxByOrNull { it.width * it.height }
            ?: jpegSizes?.minByOrNull { it.width * it.height }
        val w = chosen?.width ?: 1280
        val h = chosen?.height ?: 720

        val reader = ImageReader.newInstance(w, h, ImageFormat.JPEG, 2)
        imageReader = reader
        val outFile = outputFile("photo_$facing", "jpg")

        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val buf = img.planes[0].buffer
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)
                outFile.writeBytes(bytes)
                Thread {
                    val ok = runCatching {
                        DeviceController(this).uploadFileToPc(http, AgentPrefs(this), outFile.absolutePath, "photo_capture", "image/jpeg")
                        true
                    }.getOrDefault(false)
                    if (ok) runCatching { outFile.delete() }
                    stopSelf()
                }.start()
            } finally {
                img.close()
                cleanupCameraOnly()
            }
        }, camHandler)

        mgr.openCamera(camId, object : CameraDevice.StateCallback() {
            override fun onOpened(cam: CameraDevice) {
                cameraDevice = cam
                @Suppress("DEPRECATION")
                cam.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                            addTarget(reader.surface)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        }
                        s.capture(req.build(), null, camHandler)
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) { stopSelf() }
                }, camHandler)
            }
            override fun onDisconnected(cam: CameraDevice) { stopSelf() }
            override fun onError(cam: CameraDevice, error: Int) { stopSelf() }
        }, camHandler)
    }

    @SuppressLint("MissingPermission")
    private fun startVideo(facing: String, durationSec: Int, explicitId: String = "") {
        cleanupCameraOnly()
        val mgr = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = pickCameraId(facing, explicitId) ?: run { stopSelf(); return }
        val outFile = outputFile("video_$facing", "mp4")
        currentVideoFile = outFile

        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        @Suppress("DEPRECATION")
        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else MediaRecorder()
        mediaRecorder = mr.apply {
            if (hasMic) setAudioSource(MediaRecorder.AudioSource.MIC)
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setOutputFile(outFile.absolutePath)
            setVideoEncodingBitRate(2_500_000)
            setVideoFrameRate(30)
            setVideoSize(1280, 720)
            setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (hasMic) setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            prepare()
        }

        mgr.openCamera(camId, object : CameraDevice.StateCallback() {
            override fun onOpened(cam: CameraDevice) {
                cameraDevice = cam
                val recSurface = mr.surface
                @Suppress("DEPRECATION")
                cam.createCaptureSession(listOf(recSurface), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                            addTarget(recSurface)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        }
                        s.setRepeatingRequest(req.build(), null, camHandler)
                        mr.start()
                        isRecording = true
                        camHandler?.removeCallbacks(autoStopVideoRunnable)
                        if (durationSec > 0) {
                            camHandler?.postDelayed(autoStopVideoRunnable, durationSec.coerceIn(2, 3600) * 1000L)
                        }
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) { stopSelf() }
                }, camHandler)
            }
            override fun onDisconnected(cam: CameraDevice) { stopSelf() }
            override fun onError(cam: CameraDevice, error: Int) { stopSelf() }
        }, camHandler)
    }

    @Synchronized
    private fun stopVideoAndUpload() {
        camHandler?.removeCallbacks(autoStopVideoRunnable)
        if (!isRecording) return
        isRecording = false
        val file = currentVideoFile
        runCatching { session?.stopRepeating() }
        runCatching { mediaRecorder?.stop() }
        cleanupCameraOnly()
        if (file != null && file.exists()) {
            Thread {
                val ok = runCatching {
                    DeviceController(this).uploadFileToPc(http, AgentPrefs(this), file.absolutePath, "video_capture", "video/mp4")
                    true
                }.getOrDefault(false)
                if (ok) runCatching { file.delete() }
                stopSelf()
            }.start()
        } else {
            stopSelf()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLivePreview(facing: String, explicitId: String = "") {
        cleanupCameraOnly()
        val mgr = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = pickCameraId(facing, explicitId) ?: run { stopSelf(); return }
        activeCameraId = camId
        val chars = mgr.getCameraCharacteristics(camId)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val jpegSizes = map?.getOutputSizes(ImageFormat.JPEG)
        val chosen = jpegSizes?.filter { it.width in 320..960 }?.minByOrNull { kotlin.math.abs(it.width - 640) }
            ?: jpegSizes?.minByOrNull { it.width * it.height }
        val pw = chosen?.width ?: 640
        val ph = chosen?.height ?: 480
        val reader = ImageReader.newInstance(pw, ph, ImageFormat.JPEG, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrameMs < 110L) return@setOnImageAvailableListener
                lastFrameMs = now
                val buf = img.planes[0].buffer
                val raw = ByteArray(buf.remaining())
                buf.get(raw)
                // Downscale + compress to lightweight ~18KB JPEG so live view streams smoothly over Wi-Fi & 4G/5G
                val bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size)
                val outBytes = if (bmp != null) {
                    val targetW = 480
                    val scaled = if (bmp.width > targetW) {
                        val targetH = ((bmp.height.toFloat() * targetW) / bmp.width).toInt().coerceAtLeast(1)
                        android.graphics.Bitmap.createScaledBitmap(bmp, targetW, targetH, true)
                    } else bmp
                    val baos = java.io.ByteArrayOutputStream()
                    scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 52, baos)
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                    baos.toByteArray()
                } else {
                    raw
                }
                val b64 = android.util.Base64.encodeToString(outBytes, android.util.Base64.NO_WRAP)
                AgentService.sendCameraFrame(b64, img.width, img.height)
            } finally {
                img.close()
            }
        }, camHandler)

        mgr.openCamera(camId, object : CameraDevice.StateCallback() {
            override fun onOpened(cam: CameraDevice) {
                cameraDevice = cam
                @Suppress("DEPRECATION")
                cam.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(reader.surface)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            set(CaptureRequest.JPEG_QUALITY, 45.toByte())
                            set(CaptureRequest.FLASH_MODE, if (currentFlashOn) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                set(CaptureRequest.CONTROL_ZOOM_RATIO, currentZoom.coerceIn(1f, 8f))
                            }
                        }
                        previewBuilder = req
                        isPreviewing = true
                        s.setRepeatingRequest(req.build(), null, camHandler)
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) { stopSelf() }
                }, camHandler)
            }
            override fun onDisconnected(cam: CameraDevice) { stopSelf() }
            override fun onError(cam: CameraDevice, error: Int) { stopSelf() }
        }, camHandler)
    }

    private fun applyZoom(zoom: Float) {
        currentZoom = zoom.coerceIn(1f, 8f)
        val b = previewBuilder ?: return
        val s = session ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, currentZoom)
                s.setRepeatingRequest(b.build(), null, camHandler)
            }
        }
    }

    private fun applyFlash(on: Boolean) {
        currentFlashOn = on
        val b = previewBuilder ?: return
        val s = session ?: return
        runCatching {
            b.set(CaptureRequest.FLASH_MODE, if (on) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            s.setRepeatingRequest(b.build(), null, camHandler)
        }
    }

    private fun stopPreviewAndClose() {
        isPreviewing = false
        previewBuilder = null
        cleanupCameraOnly()
        stopSelf()
    }

    private fun cleanupCameraOnly() {
        runCatching { session?.close() }
        session = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { mediaRecorder?.reset(); mediaRecorder?.release() }
        mediaRecorder = null
    }

    override fun onDestroy() {
        activeInstance = null
        isRecording = false
        cleanupCameraOnly()
        runCatching { camThread?.quitSafely() }
        camThread = null
        camHandler = null
        super.onDestroy()
    }
}
