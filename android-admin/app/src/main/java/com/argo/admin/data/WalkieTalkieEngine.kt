package com.argo.admin.data

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class WalkieTalkieEngine(
    private val onSendJson: (JSONObject) -> Boolean,
    private val onLevel: (Float) -> Unit,
    private val onReceivingChanged: (String?) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isTalking = AtomicBoolean(false)
    private val isPlaying = AtomicBoolean(false)
    private val audioQueue = LinkedBlockingQueue<ByteArray>()

    private var talkThread: Thread? = null
    private var playThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var activeSessionId = ""
    private var activeTargetId = ""
    private var activeBroadcast = false

    private val idleWatchdog = Runnable {
        if (isPlaying.get()) stopPlayback()
    }

    @SuppressLint("MissingPermission")
    fun startTalking(
        targetDeviceId: String,
        broadcastAll: Boolean,
        loud: Boolean,
        fromName: String
    ): Boolean {
        if (isTalking.get()) return true
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)
        val chunkBytes = 3200 // 100ms chunks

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

        activeTargetId = if (broadcastAll) "all" else targetDeviceId
        activeBroadcast = broadcastAll
        activeSessionId = "adm_${System.currentTimeMillis()}"
        audioRecord = rec
        isTalking.set(true)

        val ok = onSendJson(
            JSONObject()
                .put("type", "ptt_start")
                .put("device_id", activeTargetId)
                .put("broadcast", broadcastAll)
                .put("session_id", activeSessionId)
                .put("sample_rate", sampleRate)
                .put("loud", loud)
                .put("from_name", fromName.ifBlank { "Argo Admin" })
        )
        if (!ok) {
            isTalking.set(false)
            runCatching { rec.release() }
            audioRecord = null
            return false
        }

        talkThread = Thread {
            val buf = ByteArray(chunkBytes)
            try {
                rec.startRecording()
                while (isTalking.get()) {
                    val read = rec.read(buf, 0, buf.size)
                    if (read > 0) {
                        var peak = 0
                        var i = 0
                        while (i + 1 < read) {
                            val sample = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toInt()
                            val a = abs(sample)
                            if (a > peak) peak = a
                            i += 2
                        }
                        val norm = (peak / 18000f).coerceIn(0f, 1f)
                        mainHandler.post { onLevel(norm) }

                        val b64 = Base64.encodeToString(buf, 0, read, Base64.NO_WRAP)
                        onSendJson(
                            JSONObject()
                                .put("type", "ptt_audio")
                                .put("device_id", activeTargetId)
                                .put("broadcast", activeBroadcast)
                                .put("session_id", activeSessionId)
                                .put("sample_rate", sampleRate)
                                .put("pcm", b64)
                        )
                    }
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { rec.stop() }
                runCatching { rec.release() }
                mainHandler.post { onLevel(0f) }
            }
        }.apply {
            name = "argo-admin-ptt-tx"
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
            onSendJson(
                JSONObject()
                    .put("type", "ptt_stop")
                    .put("device_id", activeTargetId)
                    .put("broadcast", activeBroadcast)
                    .put("session_id", activeSessionId)
            )
            mainHandler.post { onLevel(0f) }
        }
    }

    fun startPlayback(sampleRate: Int = 16000, fromName: String = "Phone") {
        stopPlayback()
        val rate = sampleRate.coerceIn(8000, 48000)
        audioQueue.clear()
        isPlaying.set(true)
        mainHandler.post { onReceivingChanged(fromName) }
        resetWatchdog()

        val minBuf = AudioTrack.getMinBufferSize(
            rate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(6400)

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: run {
            stopPlayback()
            return
        }

        runCatching { track.play() }
        playThread = Thread {
            try {
                while (isPlaying.get()) {
                    val chunk = audioQueue.poll(250, TimeUnit.MILLISECONDS) ?: continue
                    if (isPlaying.get()) runCatching { track.write(chunk, 0, chunk.size) }
                }
            } catch (_: InterruptedException) {
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
            }
        }.apply {
            name = "argo-admin-ptt-rx"
            start()
        }
    }

    fun enqueuePcmBase64(pcmBase64: String, sampleRate: Int = 16000) {
        if (pcmBase64.isBlank()) return
        if (!isPlaying.get()) startPlayback(sampleRate, "Phone")
        val bytes = runCatching { Base64.decode(pcmBase64, Base64.DEFAULT) }.getOrNull() ?: return
        if (bytes.isNotEmpty()) {
            if (audioQueue.size > 40) audioQueue.poll()
            audioQueue.offer(bytes)
            resetWatchdog()
        }
    }

    fun stopPlayback() {
        mainHandler.removeCallbacks(idleWatchdog)
        val was = isPlaying.getAndSet(false)
        audioQueue.clear()
        playThread?.interrupt()
        playThread = null
        if (was) mainHandler.post { onReceivingChanged(null) }
    }

    private fun resetWatchdog() {
        mainHandler.removeCallbacks(idleWatchdog)
        mainHandler.postDelayed(idleWatchdog, 4_500L)
    }

    fun release() {
        stopTalking()
        stopPlayback()
    }
}
