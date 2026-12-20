package com.fleet.controller.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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

class AudioCaptureService : Service() {

    companion object {
        private const val CHANNEL_ID = "argo_audio_channel"
        private const val NOTIF_ID = 2004

        const val ACTION_START = "com.fleet.controller.ACTION_AUDIO_START"
        const val ACTION_STOP = "com.fleet.controller.ACTION_AUDIO_STOP"
        const val EXTRA_DURATION_SEC = "duration_sec"

        @Volatile
        var activeInstance: AudioCaptureService? = null

        @Volatile
        var isRecordingActive: Boolean = false

        fun startRecording(context: Context, durationSec: Int) {
            val intent = Intent(context, AudioCaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_DURATION_SEC, durationSec)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopRecording(context: Context) {
            activeInstance?.stopAndUpload()
        }
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var isRecording = false
    private val autoStopRunnable = Runnable { stopAndUpload() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureForeground()
    }

    private fun ensureForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Argo Voice Recorder", NotificationManager.IMPORTANCE_LOW)
        )
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Argo Voice Recorder")
            .setContentText("Recording audio for paired PC")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_START -> beginRecording(intent.getIntExtra(EXTRA_DURATION_SEC, 0))
            ACTION_STOP -> stopAndUpload()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun createAudioFile(): File {
        // Save ONLY to app temp cache — uploaded to PC and deleted immediately so nothing stays on phone!
        val dir = File(cacheDir, "argo_tmp")
        if (!dir.exists()) dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return File(dir, "voice_${stamp}.m4a")
    }

    @Synchronized
    private fun beginRecording(durationSec: Int) {
        if (isRecording) stopAndUpload()
        mainHandler.removeCallbacks(autoStopRunnable)
        val file = createAudioFile()
        outputFile = file
        runCatching {
            @Suppress("DEPRECATION")
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else MediaRecorder()
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioEncodingBitRate(128_000)
            mr.setAudioSamplingRate(44_100)
            mr.setOutputFile(file.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            isRecording = true
            isRecordingActive = true
            if (durationSec > 0) {
                mainHandler.postDelayed(autoStopRunnable, durationSec.coerceIn(2, 3600) * 1000L)
            }
        }.onFailure {
            cleanupRecorder()
            stopSelf()
        }
    }

    @Synchronized
    private fun stopAndUpload() {
        mainHandler.removeCallbacks(autoStopRunnable)
        if (!isRecording) {
            stopSelf()
            return
        }
        isRecording = false
        isRecordingActive = false
        val file = outputFile
        runCatching { recorder?.stop() }
        cleanupRecorder()
        if (file != null && file.exists() && file.length() > 0L) {
            Thread {
                val ok = runCatching {
                    DeviceController(this).uploadFileToPc(http, AgentPrefs(this), file.absolutePath, "audio_capture", "audio/mp4")
                    true
                }.getOrDefault(false)
                if (ok) runCatching { file.delete() }
                stopSelf()
            }.start()
        } else {
            stopSelf()
        }
    }

    private fun cleanupRecorder() {
        runCatching { recorder?.reset(); recorder?.release() }
        recorder = null
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(autoStopRunnable)
        activeInstance = null
        isRecording = false
        isRecordingActive = false
        cleanupRecorder()
        super.onDestroy()
    }
}
