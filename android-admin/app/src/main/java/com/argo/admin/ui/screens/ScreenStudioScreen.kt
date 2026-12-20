package com.argo.admin.ui.screens

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.argo.admin.data.CaptureItem
import com.argo.admin.ui.AdminUiState
import com.argo.admin.ui.AdminViewModel
import com.argo.admin.ui.theme.ArgoConfirmDialog
import com.argo.admin.ui.theme.ClayCard
import com.argo.admin.ui.theme.LocalArgoTokens
import com.argo.admin.ui.theme.SectionHeader
import com.argo.admin.ui.theme.SegmentedChip
import com.argo.admin.ui.theme.StatusPill
import com.argo.admin.ui.theme.formatDateTime
import com.argo.admin.ui.theme.formatSize
import kotlin.math.roundToLong

@Composable
fun ScreenStudioScreen(
    state: AdminUiState,
    vm: AdminViewModel
) {
    val t = LocalArgoTokens.current
    var camChoice by remember { mutableStateOf("back") }
    var camZoom by remember { mutableFloatStateOf(1f) }
    var camFlash by remember { mutableStateOf(false) }
    var camMirror by remember { mutableStateOf(false) }
    var screenRecDur by remember { mutableIntStateOf(0) }
    var videoDur by remember { mutableIntStateOf(0) }
    var audioDur by remember { mutableIntStateOf(0) }
    var capFilter by remember { mutableStateOf("all") }
    var deleteCandidate by remember { mutableStateOf<CaptureItem?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1. Live Screen Mirror & Interactive Touch Canvas
        ClayCard(raised = true) {
            SectionHeader(
                "Live Screen Mirror & Touch",
                subtitle = "Tap or swipe directly on the screen",
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { vm.sendCommand("start_screen", mapOf("fps" to 8, "quality" to 58)) }) {
                            Text("Start", fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = { vm.sendCommand("stop_screen") }) {
                            Text("Stop", fontSize = 11.sp)
                        }
                    }
                }
            )
            Spacer(Modifier.height(10.dp))

            val aspect = (state.screenWidth.toFloat() / state.screenHeight.toFloat()).coerceIn(0.35f, 1.5f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xFF141412))
                    .pointerInput(state.screenWidth, state.screenHeight) {
                        detectTapGestures { offset ->
                            val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f).toDouble()
                            val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f).toDouble()
                            vm.sendCommand("tap", mapOf("x" to nx, "y" to ny))
                        }
                    }
                    .pointerInput(state.screenWidth, state.screenHeight) {
                        var startX = 0f
                        var startY = 0f
                        var endX = 0f
                        var endY = 0f
                        var startMs = 0L
                        detectDragGestures(
                            onDragStart = { pos ->
                                startX = pos.x; startY = pos.y
                                endX = pos.x; endY = pos.y
                                startMs = System.currentTimeMillis()
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                endX = change.position.x
                                endY = change.position.y
                            },
                            onDragEnd = {
                                val x1 = (startX / size.width.toFloat()).coerceIn(0f, 1f).toDouble()
                                val y1 = (startY / size.height.toFloat()).coerceIn(0f, 1f).toDouble()
                                val x2 = (endX / size.width.toFloat()).coerceIn(0f, 1f).toDouble()
                                val y2 = (endY / size.height.toFloat()).coerceIn(0f, 1f).toDouble()
                                val elapsed = (System.currentTimeMillis() - startMs).coerceIn(120L, 1200L)
                                vm.sendCommand("swipe", mapOf("x1" to x1, "y1" to y1, "x2" to x2, "y2" to y2, "duration_ms" to elapsed))
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                val frame = state.screenFrame
                if (frame != null) {
                    Image(
                        bitmap = frame.asImageBitmap(),
                        contentDescription = "Live Phone Screen",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(20.dp)) {
                        Text("Live Mirror Ready", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Spacer(Modifier.height(4.dp))
                        Text("Tap Start to stream phone display", color = Color(0xFFA7A297), fontSize = 12.sp)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(onClick = { vm.sendCommand("global_action", mapOf("action" to "back")) }) { Text("◀ Back", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.sendCommand("global_action", mapOf("action" to "home")) }) { Text("● Home", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.sendCommand("global_action", mapOf("action" to "recents")) }) { Text("■ Apps", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.sendCommand("global_action", mapOf("action" to "notifications")) }) { Text("Shade", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.sendCommand("global_action", mapOf("action" to "quick_settings")) }) { Text("Quick", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.sendCommand("global_action", mapOf("action" to "take_screenshot")) }) { Text("Screenshot", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.sendCommand("ui_tree") }) { Text("UI Tree", fontSize = 11.sp) }
                Button(
                    onClick = { vm.sendCommand("global_action", mapOf("action" to "power_dialog")) },
                    colors = ButtonDefaults.buttonColors(containerColor = t.danger)
                ) { Text("Power", fontSize = 11.sp, color = Color.White) }
            }
        }

        // 2. Screen Recorder & Quick Controls
        ClayCard {
            SectionHeader(
                "Screen Recorder",
                trailing = { StatusPill(if (state.screenRecordActive) "Recording" else "Idle", if (state.screenRecordActive) t.danger else t.muted) }
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "No Limit", 15 to "15s", 30 to "30s", 60 to "60s", 180 to "3m").forEach { (sec, lbl) ->
                    SegmentedChip(lbl, screenRecDur == sec, { screenRecDur = sec })
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.startScreenRecord(screenRecDur) }, modifier = Modifier.weight(1f)) { Text("Record Screen") }
                Button(
                    onClick = { vm.stopScreenRecord() },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = t.danger)
                ) { Text("Stop Rec", color = Color.White) }
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.sendCommand("lock") }) { Text("Lock", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.unlockDevice() }) { Text("Unlock → Home", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.sendCommand("ring") }) { Text("Ring", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.sendCommand("stop_ring") }) { Text("Stop Ring", fontSize = 11.sp) }
            }
        }

        // 3. Live Camera Viewfinder & Photo
        ClayCard {
            SectionHeader(
                "Live Camera Viewfinder & Photo",
                subtitle = "Preview live feed, zoom, flash & lens",
                trailing = {
                    TextButton(onClick = { vm.sendCommand("list_cameras") }) { Text("Scan Lenses") }
                }
            )
            Spacer(Modifier.height(6.dp))

            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SegmentedChip("Back", camChoice == "back", { camChoice = "back" })
                SegmentedChip("Front", camChoice == "front", { camChoice = "front" })
                state.cameras.forEach { c ->
                    val key = "id:${c.id}|${c.facing}"
                    SegmentedChip(c.role.ifBlank { "Cam ${c.id}" }, camChoice == key, { camChoice = key })
                }
            }

            if (state.cameraFrame != null) {
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = state.cameraFrame.asImageBitmap(),
                        contentDescription = "Live Camera Viewfinder",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { scaleX = if (camMirror) -1f else 1f }
                    )
                    Surface(
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                        shape = RoundedCornerShape(999.dp),
                        color = t.danger
                    ) {
                        Text("● LIVE VIEW", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!state.cameraPreviewActive) {
                    OutlinedButton(onClick = { vm.startCameraPreview(camChoice) }, modifier = Modifier.weight(1f)) {
                        Text("Start Preview", fontSize = 12.sp)
                    }
                } else {
                    OutlinedButton(onClick = { vm.stopCameraPreview() }, modifier = Modifier.weight(1f)) {
                        Text("Stop Preview", fontSize = 12.sp)
                    }
                }
                Button(onClick = { vm.capturePhoto(camChoice) }, modifier = Modifier.weight(1f)) {
                    Text("Capture Photo", fontSize = 12.sp)
                }
                OutlinedButton(onClick = { vm.capturePhoto("front") }) {
                    Text("Selfie", fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Zoom ${String.format("%.1f×", camZoom)}", fontSize = 12.sp, color = t.muted)
                Slider(
                    value = camZoom,
                    onValueChange = { camZoom = it },
                    valueRange = 1f..8f,
                    onValueChangeFinished = { vm.sendCommand("set_camera_zoom", mapOf("zoom" to camZoom.toDouble())) },
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = {
                    camFlash = !camFlash
                    vm.sendCommand("set_camera_flash", mapOf("on" to camFlash))
                }) { Text(if (camFlash) "Flash ON" else "Flash", fontSize = 11.sp) }
                TextButton(onClick = { camMirror = !camMirror }) { Text("Mirror", fontSize = 11.sp) }
            }
        }

        // 4. Remote Video & Voice Recorder
        ClayCard {
            SectionHeader("Remote Video & Voice Recorder")
            Spacer(Modifier.height(8.dp))
            Text("Video Duration", fontSize = 12.sp, color = t.muted)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "No Limit", 5 to "5s", 10 to "10s", 30 to "30s", 60 to "60s").forEach { (sec, lbl) ->
                    SegmentedChip(lbl, videoDur == sec, { videoDur = sec })
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.recordVideo(camChoice, videoDur) }, modifier = Modifier.weight(1f)) { Text("Record Video") }
                Button(
                    onClick = { vm.sendCommand("stop_video") },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = t.danger)
                ) { Text("Stop Video", color = Color.White) }
            }

            Spacer(Modifier.height(12.dp))
            Text("Voice Recorder", fontSize = 12.sp, color = t.muted)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "No Limit", 10 to "10s", 30 to "30s", 60 to "60s", 180 to "3m").forEach { (sec, lbl) ->
                    SegmentedChip(lbl, audioDur == sec, { audioDur = sec })
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.recordAudio(audioDur) }, modifier = Modifier.weight(1f)) { Text("Record Voice") }
                Button(
                    onClick = { vm.stopAudio() },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = t.danger)
                ) { Text("Stop Voice", color = Color.White) }
            }
        }

        // 4B. Live Walkie-Talkie (Ten-Ten style instant speaker voice)
        WalkieTalkieCard(state, vm)

        // 5. Active Capture Player / Viewer + Transcript
        state.activeCapture?.let { cap ->
            CapturePlayerCard(cap, state, vm)
        }

        // 6. Recent Recordings & Captures List
        ClayCard {
            SectionHeader(
                "Recent Recordings & Captures",
                subtitle = "${state.captures.size} items",
                trailing = { TextButton(onClick = { vm.loadCaptures() }) { Text("↻ Refresh") } }
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("all" to "All", "screen_record" to "Screen", "audio_capture" to "Voice", "video_capture" to "Video", "photo_capture" to "Photo").forEach { (k, lbl) ->
                    SegmentedChip(lbl, capFilter == k, { capFilter = k })
                }
            }
            Spacer(Modifier.height(8.dp))
            val list = remember(state.captures, capFilter) {
                state.captures.filter { capFilter == "all" || it.kind == capFilter }
            }
            if (list.isEmpty()) {
                Text("Captured photos, videos, voice, and screen recordings appear here.", fontSize = 12.sp, color = t.muted)
            } else {
                list.forEach { cap ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(t.cardRaised)
                            .clickable { vm.selectCapture(cap) }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(cap.filename, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = t.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${cap.kind} • ${formatSize(cap.size)} • ${formatDateTime(cap.createdAt)}", fontSize = 11.sp, color = t.muted)
                        }
                        TextButton(onClick = { vm.downloadCapture(cap) }) { Text("Save", fontSize = 11.sp) }
                        TextButton(onClick = { deleteCandidate = cap }) { Text("✕", color = t.danger) }
                    }
                }
            }
        }
    }

    deleteCandidate?.let { cap ->
        ArgoConfirmDialog(
            title = "Delete Capture?",
            message = "Remove ${cap.filename} permanently from the server?",
            confirmText = "Delete",
            onConfirm = { vm.deleteCapture(cap); deleteCandidate = null },
            onDismiss = { deleteCandidate = null }
        )
    }
}

@Composable
private fun CapturePlayerCard(cap: CaptureItem, state: AdminUiState, vm: AdminViewModel) {
    val t = LocalArgoTokens.current
    val isImage = cap.mime.startsWith("image/") || cap.kind == "photo_capture"
    val isAudio = cap.mime.startsWith("audio/") || cap.kind == "audio_capture"
    val isVideo = cap.mime.startsWith("video/") || cap.kind == "video_capture" || cap.kind == "screen_record"
    val streamUrl = remember(cap.transferId, state.serverUrl) { vm.api.authUrl(cap.url) }

    ClayCard(raised = true) {
        SectionHeader(
            cap.filename,
            subtitle = "${formatSize(cap.size)} • ${formatDateTime(cap.createdAt)}",
            trailing = {
                Button(onClick = { vm.downloadCapture(cap) }) { Text("Save", fontSize = 11.sp) }
            }
        )
        Spacer(Modifier.height(10.dp))

        if (isImage && state.activeCaptureBitmap != null) {
            Image(
                bitmap = state.activeCaptureBitmap.asImageBitmap(),
                contentDescription = cap.filename,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(16.dp))
            )
        } else if (isVideo) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        setMediaController(MediaController(ctx).also { it.setAnchorView(this) })
                        setVideoURI(Uri.parse(streamUrl))
                        setOnPreparedListener { mp -> mp.start() }
                    }
                },
                update = { vv ->
                    vv.setVideoURI(Uri.parse(streamUrl))
                },
                modifier = Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(16.dp))
            )
        } else if (isAudio) {
            AudioStreamPlayer(streamUrl)
            Spacer(Modifier.height(10.dp))
            var noteText by remember(cap.transferId, cap.transcript) { mutableStateOf(cap.transcript) }
            OutlinedTextField(
                value = noteText,
                onValueChange = { noteText = it },
                label = { Text("Voice Transcript / Note") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.transcribeCapture(cap.transferId) }) { Text("Auto Transcribe") }
                Button(onClick = { vm.transcribeCapture(cap.transferId, noteText) }) { Text("Save Note") }
            }
        }
    }
}

@Composable
private fun AudioStreamPlayer(url: String) {
    val t = LocalArgoTokens.current
    var playing by remember { mutableStateOf(false) }
    var prepared by remember { mutableStateOf(false) }
    val player = remember(url) {
        MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )
            setOnPreparedListener { prepared = true; start(); playing = true }
            setOnCompletionListener { playing = false }
            runCatching {
                setDataSource(url)
                prepareAsync()
            }
        }
    }
    DisposableEffect(url) {
        onDispose {
            runCatching { player.stop() }
            runCatching { player.release() }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(t.tile).padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (!prepared) "Loading audio…" else if (playing) "Playing voice clip" else "Audio ready",
            fontSize = 13.sp,
            color = t.ink,
            fontWeight = FontWeight.Medium
        )
        Button(onClick = {
            if (!prepared) return@Button
            if (player.isPlaying) {
                player.pause()
                playing = false
            } else {
                player.start()
                playing = true
            }
        }) {
            Text(if (playing) "Pause" else "Play")
        }
    }
}
