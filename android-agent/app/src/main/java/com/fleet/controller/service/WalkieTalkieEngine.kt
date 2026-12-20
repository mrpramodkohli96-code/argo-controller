package com.fleet.controller.service

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency Ten-Ten style live walkie-talkie engine.
 * - Incoming voice plays directly through the speaker even when the screen is locked.
 * - Uses USAGE_ALARM when loud=true so voice breaks through silent/vibrate mode.
 * - Outgoing PTT captures 16 kHz mono 16-bit PCM for instant WebSocket streaming.
 */
class WalkieTalkieEngine(
    private val context: Context,
    private val onSendJson: (org.json.JSONObject) -> Unit,
    private val onStatusChanged: (String?) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioQueue = LinkedBlockingQueue<ByteArray>()
    private val isPlaying = AtomicBoolean(false)
    private val isTalking = AtomicBoolean(false)

    private var playbackThread: Thread? = null
    private var talkThread: Thread? = null
    private var audioTrack: AudioTrack? = null
    private var audioRecord: AudioRecord? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var savedAlarmVol: Int = -1
    private var savedMediaVol: Int = -1
    private var savedSpeakerOn: Boolean? = null
    private var currentSampleRate: Int = 16000
    private var activeLoud: Boolean = true
    private var activeTalkSessionId: String = ""

    private val idleWatchdog = Runnable {
        if (isPlaying.get()) {
            stopPlayback()
        }
    }

    fun startPlayback(sessionId: String, sampleRate: Int = 16000, loud: Boolean = true, fromName: String = "Admin") {
        stopPlayback()
        currentSampleRate = sampleRate.coerceIn(8000, 48000)
        activeLoud = loud
        audioQueue.clear()
        isPlaying.set(true)

        acquireWakeLock()
        boostSpeakerIfNeeded(loud)
        playChirp(ToneGenerator.TONE_PROP_BEEP, 70)

        onStatusChanged("Live voice from $fromName")
        resetIdleWatchdog()

        val minBuf = AudioTrack.getMinBufferSize(
            currentSampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(6400)

        val usage = if (loud) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA
        val contentType = if (loud) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_MUSIC

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(contentType)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(currentSampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull()

        if (track == null) {
            stopPlayback()
            return
        }

        audioTrack = track
        runCatching { track.play() }

        playbackThread = Thread {
            try {
                while (isPlaying.get()) {
                    val chunk = audioQueue.poll(250, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                    if (isPlaying.get()) {
                        runCatching { track.write(chunk, 0, chunk.size) }
                    }
                }
            } catch (_: InterruptedException) {
            } finally {
                runCatching {
                    track.stop()
                    track.release()
                }
            }
        }.apply {
            name = "argo-ptt-play"
            start()
        }
    }

    fun enqueuePcmBase64(pcmBase64: String, sampleRate: Int = 16000) {
        if (pcmBase64.isBlank()) return
        if (!isPlaying.get()) {
            startPlayback("auto_${System.currentTimeMillis()}", sampleRate, loud = activeLoud, fromName = "Admin")
        }
        val bytes = runCatching { Base64.decode(pcmBase64, Base64.DEFAULT) }.getOrNull() ?: return
        if (bytes.isNotEmpty()) {
            if (audioQueue.size > 40) audioQueue.poll() // keep latency ultra-low
            audioQueue.offer(bytes)
            resetIdleWatchdog()
        }
    }

    fun stopPlayback() {
        mainHandler.removeCallbacks(idleWatchdog)
        val wasPlaying = isPlaying.getAndSet(false)
        audioQueue.clear()
        playbackThread?.interrupt()
        playbackThread = null
        audioTrack = null
        if (wasPlaying) {
            playChirp(ToneGenerator.TONE_PROP_ACK, 55)
            restoreSpeaker()
            onStatusChanged(null)
        }
        releaseWakeLock()
    }

    private fun resetIdleWatchdog() {
        mainHandler.removeCallbacks(idleWatchdog)
        mainHandler.postDelayed(idleWatchdog, 4_500L)
    }

    @Suppress("DEPRECATION")
    private fun boostSpeakerIfNeeded(loud: Boolean) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching {
            savedSpeakerOn = audio.isSpeakerphoneOn
            audio.isSpeakerphoneOn = true
            if (loud) {
                savedAlarmVol = audio.getStreamVolume(AudioManager.STREAM_ALARM)
                val maxAlarm = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                val target = (maxAlarm * 0.90f).toInt().coerceAtLeast(1)
                if (savedAlarmVol < target) audio.setStreamVolume(AudioManager.STREAM_ALARM, target, 0)
            } else {
                savedMediaVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                val maxMedia = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val target = (maxMedia * 0.75f).toInt().coerceAtLeast(1)
                if (savedMediaVol < target) audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreSpeaker() {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching {
            savedSpeakerOn?.let { audio.isSpeakerphoneOn = it }
            if (savedAlarmVol >= 0) audio.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVol, 0)
            if (savedMediaVol >= 0) audio.setStreamVolume(AudioManager.STREAM_MUSIC, savedMediaVol, 0)
        }
        savedSpeakerOn = null
        savedAlarmVol = -1
        savedMediaVol = -1
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "argo:ptt_playback").apply {
                setReferenceCounted(false)
                acquire(60_000L)
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun playChirp(tone: Int, durationMs: Int) {
        Thread {
            runCatching {
                val tg = ToneGenerator(AudioManager.STREAM_ALARM, 45)
                tg.startTone(tone, durationMs)
                Thread.sleep(durationMs + 40L)
                tg.release()
            }
        }.start()
    }

    // ---- Two-Way Reply (Agent Phone -> Admin) ----
    @SuppressLint("MissingPermission")
    fun startTalking(fromName: String = android.os.Build.MODEL): Boolean {
        if (isTalking.get()) return true
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)
        val chunkBytes = 3200 // 100ms at 16kHz mono 16-bit PCM

        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        }.getOrNull() ?: return false

        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            return false
        }

        activeTalkSessionId = "agent_${System.currentTimeMillis()}"
        audioRecord = rec
        isTalking.set(true)

        onSendJson(org.json.JSONObject().apply {
            put("type", "ptt_start")
            put("session_id", activeTalkSessionId)
            put("sample_rate", sampleRate)
            put("from_name", fromName)
        })

        talkThread = Thread {
            val buffer = ByteArray(chunkBytes)
            try {
                rec.startRecording()
                while (isTalking.get()) {
                    val read = rec.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        val b64 = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                        onSendJson(org.json.JSONObject().apply {
                            put("type", "ptt_audio")
                            put("session_id", activeTalkSessionId)
                            put("sample_rate", sampleRate)
                            put("pcm", b64)
                        })
                    }
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { rec.stop() }
                runCatching { rec.release() }
            }
        }.apply {
            name = "argo-ptt-talk"
            start()
        }
        return true
    }

    fun stopTalking() {
        val wasTalking = isTalking.getAndSet(false)
        talkThread?.interrupt()
        talkThread = null
        audioRecord = null
        if (wasTalking) {
            onSendJson(org.json.JSONObject().apply {
                put("type", "ptt_stop")
                put("session_id", activeTalkSessionId)
            })
        }
    }

    fun release() {
        stopPlayback()
        stopTalking()
    }
}
