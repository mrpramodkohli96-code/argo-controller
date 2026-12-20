package com.argo.admin.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.argo.admin.data.DeviceInfo
import com.argo.admin.data.LocationPoint
import com.argo.admin.ui.AdminUiState
import com.argo.admin.ui.AdminViewModel
import com.argo.admin.ui.theme.ArgoConfirmDialog
import com.argo.admin.ui.theme.ClayCard
import com.argo.admin.ui.theme.LocalArgoTokens
import com.argo.admin.ui.theme.SectionHeader
import com.argo.admin.ui.theme.SegmentedChip
import com.argo.admin.ui.theme.StatusPill
import com.argo.admin.ui.theme.formatTime
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun LocationScreen(
    device: DeviceInfo,
    state: AdminUiState,
    vm: AdminViewModel
) {
    val t = LocalArgoTokens.current
    val ctx = LocalContext.current
    val caps = device.capabilities
    val pts = state.locationHistory
    val latest = pts.firstOrNull() ?: device.lastLocation

    var customSec by remember { mutableStateOf("15") }
    var showCustom by remember { mutableStateOf(false) }
    var showMoreGeo by remember { mutableStateOf(false) }
    var playbackIdx by remember(pts.size) { mutableIntStateOf(0) }
    var playingRoute by remember { mutableStateOf(false) }
    var showGeofenceDialog by remember { mutableStateOf(false) }
    var showLostConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(playingRoute, pts.size) {
        if (playingRoute && pts.size > 1) {
            var idx = pts.lastIndex
            while (playingRoute && idx >= 0) {
                playbackIdx = idx
                delay(400)
                idx--
            }
            playingRoute = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!caps.gpsEnabled) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = t.warning.copy(alpha = 0.16f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Phone system Location / GPS switch is OFF", fontWeight = FontWeight.Bold, color = t.ink, fontSize = 13.sp)
                    Text("Android cannot deliver live coordinates while system Location is disabled.", fontSize = 12.sp, color = t.muted)
                    Button(onClick = {
                        vm.toggleQuickSetting("gps", true)
                        vm.sendCommand("get_location")
                    }) { Text("Turn On GPS & Locate", fontSize = 12.sp) }
                }
            }
        }

        // 1. Live GPS Controls & Trail Map Canvas
        ClayCard(raised = true) {
            SectionHeader(
                "Live GPS & Route Trail",
                subtitle = if (caps.locationTracking) "Interval: ${caps.locationIntervalSec}s" else "Tracking paused",
                trailing = {
                    StatusPill(
                        if (caps.locationTracking) "Active" else "Stopped",
                        if (caps.locationTracking) t.online else t.offline
                    )
                }
            )
            Spacer(Modifier.height(10.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        if (caps.locationTracking) vm.sendCommand("stop_location")
                        else vm.sendCommand("start_location", mapOf("interval_sec" to caps.locationIntervalSec))
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = if (caps.locationTracking) t.danger else t.online),
                    modifier = Modifier.weight(1f)
                ) { Text(if (caps.locationTracking) "Stop Tracking" else "Start Tracking", color = Color.White, fontSize = 12.sp) }

                Button(onClick = { vm.sendCommand("get_location") }, modifier = Modifier.weight(1f)) {
                    Text("Locate Now", fontSize = 12.sp)
                }

                if (latest != null) {
                    OutlinedButton(onClick = {
                        val uri = Uri.parse("geo:${latest.lat},${latest.lon}?q=${latest.lat},${latest.lon}(${Uri.encode(device.name)})")
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    }) { Text("Maps", fontSize = 12.sp) }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1, 5, 10, 30).forEach { sec ->
                    SegmentedChip("${sec}s", caps.locationIntervalSec == sec && !showCustom, {
                        showCustom = false
                        vm.sendCommand("set_location_interval", mapOf("interval_sec" to sec))
                    })
                }
                SegmentedChip("Custom", showCustom, { showCustom = !showCustom })
            }
            if (showCustom) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = customSec,
                        onValueChange = { customSec = it },
                        label = { Text("Seconds (1–3600)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        val sec = customSec.toIntOrNull()?.coerceIn(1, 3600) ?: 10
                        vm.sendCommand("set_location_interval", mapOf("interval_sec" to sec))
                    }) { Text("Apply") }
                }
            }

            Spacer(Modifier.height(12.dp))
            val trailSlice = remember(pts, playbackIdx) {
                if (pts.isEmpty()) emptyList() else pts.drop(playbackIdx.coerceIn(0, pts.lastIndex))
            }
            TrailMapCanvas(trailSlice)

            if (pts.size > 1) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { playingRoute = !playingRoute }) {
                        Text(if (playingRoute) "⏸ Pause" else "▶ Play Route", fontSize = 11.sp)
                    }
                    Slider(
                        value = playbackIdx.toFloat(),
                        onValueChange = { playingRoute = false; playbackIdx = it.toInt() },
                        valueRange = 0f..pts.lastIndex.toFloat(),
                        modifier = Modifier.weight(1f)
                    )
                    Text(formatTime(pts.getOrNull(playbackIdx)?.recordedAt ?: 0L), fontSize = 11.sp, color = t.muted)
                }
            }

            Spacer(Modifier.height(10.dp))
            if (latest != null) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricMini("Latitude", String.format(Locale.US, "%.5f", latest.lat), Modifier.weight(1f))
                    MetricMini("Longitude", String.format(Locale.US, "%.5f", latest.lon), Modifier.weight(1f))
                    MetricMini("Accuracy", "${latest.accuracy.toInt()} m", Modifier.weight(1f))
                }
                Spacer(Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricMini("Speed", String.format(Locale.US, "%.1f m/s", latest.speed), Modifier.weight(1f))
                    MetricMini("Provider", latest.provider.ifBlank { "GPS" }, Modifier.weight(1f))
                    MetricMini("Updated", formatTime(latest.recordedAt), Modifier.weight(1f))
                }
            } else {
                Text("No GPS fix received yet. Tap Locate Now.", fontSize = 12.sp, color = t.muted)
            }
        }

        // 2. Reverse Geocoded Address
        ClayCard {
            val geo = state.reverseGeo
            SectionHeader(
                "Detected Address",
                subtitle = geo?.place?.ifBlank { "Reverse geocoding…" } ?: "Waiting for GPS fix",
                trailing = { TextButton(onClick = { showMoreGeo = !showMoreGeo }) { Text(if (showMoreGeo) "Less ▴" else "More ▾") } }
            )
            if (geo != null) {
                Spacer(Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricMini("Place / City", geo.place.ifBlank { "--" }, Modifier.weight(1f))
                    MetricMini("Country", geo.country.ifBlank { "--" }, Modifier.weight(1f))
                    MetricMini("PIN / Postal", geo.postcode.ifBlank { "--" }, Modifier.weight(1f))
                }
                if (showMoreGeo) {
                    Spacer(Modifier.height(8.dp))
                    Text("Area: ${geo.suburb.ifBlank { "--" }} • Road: ${geo.road.ifBlank { "--" }}", fontSize = 12.sp, color = t.ink)
                    Text("District: ${geo.district.ifBlank { "--" }} • State: ${geo.state.ifBlank { "--" }}", fontSize = 12.sp, color = t.ink)
                    if (geo.displayName.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(geo.displayName, fontSize = 11.sp, color = t.muted)
                    }
                }
            }
        }

        // 3. Geofence Zones & Lost Mode
        ClayCard {
            SectionHeader(
                "Geofence Zones",
                subtitle = "${state.geofences.size} active",
                trailing = {
                    Button(onClick = { showGeofenceDialog = true }) { Text("+ Add Here", fontSize = 11.sp) }
                }
            )
            Spacer(Modifier.height(8.dp))
            if (state.geofences.isEmpty()) {
                Text("Add a Home or Office radius to get enter/exit alerts.", fontSize = 12.sp, color = t.muted)
            } else {
                state.geofences.forEach { gf ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(t.cardRaised)
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(gf.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = t.ink)
                            Text("${gf.radiusM.toInt()}m • ${gf.lastState}", fontSize = 11.sp, color = t.muted)
                        }
                        TextButton(onClick = { vm.deleteGeofence(gf.id) }) { Text("✕", color = t.danger) }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = t.danger.copy(alpha = 0.12f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Lost-Phone Mode", fontWeight = FontWeight.Bold, color = t.danger, fontSize = 14.sp)
                    Text("Locks screen, forces 1s GPS, sounds max siren, and snaps a front selfie.", fontSize = 12.sp, color = t.muted)
                    Button(
                        onClick = { showLostConfirm = true },
                        colors = ButtonDefaults.buttonColors(containerColor = t.danger),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Activate Lost Mode", color = Color.White, fontWeight = FontWeight.Bold) }
                }
            }
        }

        // 4. Location History List
        ClayCard {
            SectionHeader(
                "Location History",
                subtitle = "${pts.size} points",
                trailing = { TextButton(onClick = { vm.loadLocationHistory() }) { Text("Refresh") } }
            )
            Spacer(Modifier.height(6.dp))
            pts.take(25).forEach { pt ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("${String.format(Locale.US, "%.5f", pt.lat)}, ${String.format(Locale.US, "%.5f", pt.lon)}", fontSize = 12.sp, color = t.ink, fontWeight = FontWeight.Medium)
                    Text("${pt.provider} • ${formatTime(pt.recordedAt)}", fontSize = 11.sp, color = t.muted)
                }
            }
        }
    }

    if (showGeofenceDialog) {
        var gfName by remember { mutableStateOf("Home") }
        var gfRadius by remember { mutableStateOf("250") }
        AlertDialog(
            onDismissRequest = { showGeofenceDialog = false },
            containerColor = t.cardRaised,
            title = { Text("Add Geofence Here", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = gfName, onValueChange = { gfName = it }, label = { Text("Zone Name") }, singleLine = true)
                    OutlinedTextField(value = gfRadius, onValueChange = { gfRadius = it }, label = { Text("Radius (meters)") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.createGeofence(gfName, gfRadius.toDoubleOrNull() ?: 250.0)
                    showGeofenceDialog = false
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showGeofenceDialog = false }) { Text("Cancel") } }
        )
    }

    if (showLostConfirm) {
        ArgoConfirmDialog(
            title = "Activate Lost Mode?",
            message = "This will lock the phone, force 1s high-accuracy GPS, sound maximum alarm siren, and capture a front camera selfie.",
            confirmText = "Activate",
            onConfirm = { vm.triggerLostMode(); showLostConfirm = false },
            onDismiss = { showLostConfirm = false }
        )
    }
}

@Composable
private fun TrailMapCanvas(points: List<LocationPoint>) {
    val t = LocalArgoTokens.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(t.cardRaised),
        contentAlignment = Alignment.Center
    ) {
        if (points.isEmpty()) {
            Text("Route trail renders here once GPS points arrive", fontSize = 12.sp, color = t.muted)
        } else {
            Canvas(modifier = Modifier.fillMaxSize().padding(18.dp)) {
                val minLat = points.minOf { it.lat }
                val maxLat = points.maxOf { it.lat }
                val minLon = points.minOf { it.lon }
                val maxLon = points.maxOf { it.lon }
                val dLat = (maxLat - minLat).takeIf { it > 0.00001 } ?: 0.001
                val dLon = (maxLon - minLon).takeIf { it > 0.00001 } ?: 0.001

                // Subtle grid lines
                for (i in 1..3) {
                    val y = size.height * (i / 4f)
                    val x = size.width * (i / 4f)
                    drawLine(t.border.copy(alpha = 0.5f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    drawLine(t.border.copy(alpha = 0.5f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                }

                val coords = points.reversed().map { pt ->
                    val nx = ((pt.lon - minLon) / dLon).toFloat().coerceIn(0f, 1f)
                    val ny = 1f - ((pt.lat - minLat) / dLat).toFloat().coerceIn(0f, 1f)
                    Offset(nx * size.width, ny * size.height)
                }

                if (coords.size >= 2) {
                    val path = Path()
                    coords.forEachIndexed { idx, off ->
                        if (idx == 0) path.moveTo(off.x, off.y) else path.lineTo(off.x, off.y)
                    }
                    drawPath(path, color = t.accent, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                coords.forEachIndexed { idx, off ->
                    val isLatest = idx == coords.lastIndex
                    if (isLatest) {
                        drawCircle(t.accent.copy(alpha = 0.25f), radius = 14.dp.toPx(), center = off)
                        drawCircle(t.accent, radius = 6.dp.toPx(), center = off)
                    } else {
                        drawCircle(t.ink.copy(alpha = 0.4f), radius = 3.dp.toPx(), center = off)
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricMini(label: String, value: String, modifier: Modifier = Modifier) {
    val t = LocalArgoTokens.current
    Surface(modifier = modifier, shape = RoundedCornerShape(12.dp), color = t.cardRaised) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text(label, fontSize = 10.sp, color = t.muted)
            Text(value, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = t.ink, maxLines = 1)
        }
    }
}
