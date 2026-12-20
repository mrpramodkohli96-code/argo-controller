package com.argo.admin.ui.screens

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.argo.admin.data.BatteryPoint
import com.argo.admin.data.DeviceInfo
import com.argo.admin.ui.AdminTab
import com.argo.admin.ui.AdminUiState
import com.argo.admin.ui.AdminViewModel
import com.argo.admin.ui.theme.ClayCard
import com.argo.admin.ui.theme.LocalArgoTokens
import com.argo.admin.ui.theme.SectionHeader
import com.argo.admin.ui.theme.SegmentedChip
import com.argo.admin.ui.theme.StatusPill
import com.argo.admin.ui.theme.formatUptime
import kotlin.math.hypot

@Composable
fun DashboardScreen(
    device: DeviceInfo,
    state: AdminUiState,
    vm: AdminViewModel
) {
    val t = LocalArgoTokens.current
    val tel = device.telemetry
    val caps = device.capabilities
    val clipboardManager = LocalClipboardManager.current

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1. Live Device Hero Card
        ClayCard(raised = true) {
            SectionHeader(
                title = device.name.ifBlank { device.model },
                subtitle = "${device.manufacturer} ${device.model} • Android ${device.androidVersion}",
                trailing = {
                    Button(
                        onClick = { vm.selectTab(AdminTab.Screen) },
                        shape = RoundedCornerShape(999.dp)
                    ) { Text("Open Screen →", fontSize = 12.sp) }
                }
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Battery Ring
                val pct = tel.battery.coerceIn(0, 100)
                Box(modifier = Modifier.size(92.dp), contentAlignment = Alignment.Center) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val stroke = 9.dp.toPx()
                        drawArc(
                            color = t.tile,
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            style = Stroke(width = stroke, cap = StrokeCap.Round)
                        )
                        drawArc(
                            color = if (pct <= 15) t.danger else t.accent,
                            startAngle = -90f,
                            sweepAngle = (pct / 100f) * 360f,
                            useCenter = false,
                            style = Stroke(width = stroke, cap = StrokeCap.Round)
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (tel.battery >= 0) "$pct%" else "--%", fontSize = 19.sp, fontWeight = FontWeight.ExtraBold, color = t.ink)
                        Text(if (tel.charging) "Charging" else "Standby", fontSize = 10.sp, color = t.muted)
                    }
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusPill(if (device.online) "Online" else "Offline", if (device.online) t.online else t.offline)
                        StatusPill(tel.networkType.ifBlank { "Net" }, t.accent)
                    }
                    Text(
                        "SIM: ${tel.carrier} • Ringer: ${tel.ringerMode}",
                        fontSize = 12.sp,
                        color = t.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MiniChip("GPS", tel.gpsEnabled)
                        MiniChip("DEV", tel.developerEnabled)
                        MiniChip("ADB", tel.wirelessAdbEnabled)
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.sendCommand("lock") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                    Text("Lock", fontSize = 12.sp)
                }
                Button(onClick = { vm.unlockDevice() }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                    Text("Unlock", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { vm.toggleTorch() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    colors = if (state.torchOn) ButtonDefaults.outlinedButtonColors(containerColor = t.accentSoft) else ButtonDefaults.outlinedButtonColors()
                ) {
                    Text(if (state.torchOn) "Torch ON" else "Torch", fontSize = 12.sp)
                }
                OutlinedButton(onClick = { vm.clearMemory() }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                    Text("Free RAM", fontSize = 12.sp)
                }
            }
        }

        // 1B. Live Walkie-Talkie (Ten-Ten style instant speaker voice)
        WalkieTalkieCard(state, vm)

        // 2. Quick Toggles
        ClayCard {
            SectionHeader("Quick Actions", "Instant device state toggles")
            Spacer(Modifier.height(8.dp))
            var ringOn by remember { mutableStateOf(false) }
            var vibOn by remember { mutableStateOf(false) }
            QuickToggleRow("GPS Location", tel.gpsEnabled) { vm.toggleQuickSetting("gps", it) }
            QuickToggleRow("Ring Alarm", ringOn) { ringOn = it; vm.toggleQuickSetting("ring", it) }
            QuickToggleRow("Vibrate", vibOn) { vibOn = it; vm.toggleQuickSetting("vibrate", it) }
            QuickToggleRow("Developer Mode", tel.developerEnabled) { vm.toggleQuickSetting("developer", it) }
            QuickToggleRow("Wireless Debug", tel.wirelessAdbEnabled) { vm.toggleQuickSetting("wireless_adb", it) }
        }

        // 3. Mobile Info & Diagnostics + 24h Battery Curve
        ClayCard {
            SectionHeader(
                "Mobile Info & Diagnostics",
                "Screen: ${if (tel.screenOn) "ON" else "OFF"} • Uptime ${formatUptime(tel.uptimeSec)}"
            )
            Spacer(Modifier.height(10.dp))
            if (state.batteryHistory.size >= 2) {
                BatteryCurveChart(state.batteryHistory)
                Spacer(Modifier.height(10.dp))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SpecTile("Battery Health", tel.batteryHealth, "${tel.batteryTempC}°C • ${tel.batteryVoltageMv}mV", Modifier.weight(1f))
                SpecTile("SIM / Carrier", tel.carrier, tel.networkDetail.ifBlank { tel.networkType }, Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SpecTile("Storage", "${tel.storageFreeGb} GB free", "of ${tel.storageTotalGb} GB", Modifier.weight(1f))
                SpecTile("RAM Memory", "${tel.ramFreeGb} GB free", "of ${tel.ramTotalGb} GB", Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SpecTile("Android & Patch", "Android ${tel.androidVersion} (SDK ${tel.sdkInt})", tel.securityPatch.ifBlank { "--" }, Modifier.weight(1f))
                SpecTile("Display & IP", "${tel.screenResolution} @ ${tel.refreshRateHz}Hz", tel.wifiIp.ifBlank { tel.cpuAbi }, Modifier.weight(1f))
            }
        }

        // 4. Unlock Phone (PIN or 3x3 Pattern)
        UnlockPadCard(device.hasPasscode, vm)

        // 5. Remote Text & Clipboard
        ClayCard {
            SectionHeader("Remote Text & Clipboard")
            Spacer(Modifier.height(8.dp))
            var remoteText by remember { mutableStateOf("") }
            var clipText by remember(state.clipboardText) { mutableStateOf(state.clipboardText) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = remoteText,
                    onValueChange = { remoteText = it },
                    label = { Text("Type into phone field") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(onClick = {
                    if (remoteText.isNotBlank()) {
                        vm.sendCommand("text", mapOf("text" to remoteText))
                        remoteText = ""
                    }
                }) { Text("Send") }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = clipText,
                    onValueChange = { clipText = it },
                    label = { Text("Clipboard") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = { vm.sendCommand("set_clipboard", mapOf("text" to clipText)) }) { Text("Set") }
                TextButton(onClick = { vm.sendCommand("get_clipboard") }) { Text("Read") }
            }
            if (state.clipboardText.isNotBlank()) {
                TextButton(onClick = {
                    clipboardManager.setText(AnnotatedString(state.clipboardText))
                    vm.showToast("Copied to this device's clipboard")
                }) { Text("Copy synced clipboard to this phone") }
            }
        }

        // 6. Call, Open URL & Volume
        ClayCard {
            SectionHeader(
                "Call, Open URL & Volume",
                trailing = { StatusPill(tel.callState, if (tel.callState == "Idle") t.muted else t.accent) }
            )
            Spacer(Modifier.height(8.dp))
            var dialNum by remember { mutableStateOf("") }
            var openUrl by remember { mutableStateOf("") }
            var mediaVol by remember { mutableFloatStateOf(50f) }
            var ringVol by remember { mutableFloatStateOf(70f) }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = dialNum,
                    onValueChange = { dialNum = it },
                    label = { Text("Phone number") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(onClick = { if (dialNum.isNotBlank()) vm.runSmartAction("dial", mapOf("number" to dialNum.trim())) }) {
                    Text("Call")
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.runSmartAction("answer_call") }, modifier = Modifier.weight(1f)) { Text("Answer", fontSize = 11.sp) }
                Button(
                    onClick = { vm.runSmartAction("end_call") },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = t.danger)
                ) { Text("End", fontSize = 11.sp, color = Color.White) }
                OutlinedButton(onClick = { vm.sendCommand("speakerphone", mapOf("enabled" to !tel.speakerOn)) }, modifier = Modifier.weight(1f)) {
                    Text(if (tel.speakerOn) "Spk ON" else "Speaker", fontSize = 11.sp)
                }
                OutlinedButton(onClick = { vm.sendCommand("mute_mic", mapOf("muted" to !tel.micMuted)) }, modifier = Modifier.weight(1f)) {
                    Text(if (tel.micMuted) "Muted" else "Mute", fontSize = 11.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = openUrl,
                    onValueChange = { openUrl = it },
                    label = { Text("URL or domain (google.com)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = { if (openUrl.isNotBlank()) vm.runSmartAction("open_url", mapOf("url" to openUrl.trim())) }) {
                    Text("Open")
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Media Volume: ${mediaVol.toInt()}%", fontSize = 12.sp, color = t.muted)
            Slider(
                value = mediaVol,
                onValueChange = { mediaVol = it },
                valueRange = 0f..100f,
                onValueChangeFinished = { vm.sendCommand("volume", mapOf("stream" to "music", "percent" to mediaVol.toInt())) }
            )
            Text("Ring Volume: ${ringVol.toInt()}%", fontSize = 12.sp, color = t.muted)
            Slider(
                value = ringVol,
                onValueChange = { ringVol = it },
                valueRange = 0f..100f,
                onValueChangeFinished = { vm.sendCommand("volume", mapOf("stream" to "ring", "percent" to ringVol.toInt())) }
            )
        }

        // 7. Installed Apps Launcher
        ClayCard {
            SectionHeader(
                "Installed Apps Launcher",
                subtitle = "${state.apps.size} loaded",
                trailing = {
                    Button(onClick = { vm.sendCommand("list_apps") }, shape = RoundedCornerShape(999.dp)) {
                        Text("Load Apps", fontSize = 12.sp)
                    }
                }
            )
            Spacer(Modifier.height(8.dp))
            var appFilter by remember { mutableStateOf("") }
            OutlinedTextField(
                value = appFilter,
                onValueChange = { appFilter = it },
                label = { Text("Search app name or package") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            val filtered = remember(state.apps, appFilter) {
                val q = appFilter.trim().lowercase()
                state.apps.filter { q.isBlank() || it.name.lowercase().contains(q) || it.packageName.lowercase().contains(q) }.take(40)
            }
            if (filtered.isEmpty()) {
                Text("Tap Load Apps to browse & launch apps on target phone.", fontSize = 12.sp, color = t.muted)
            } else {
                filtered.forEach { app ->
                    val iconBmp = remember(app.iconBase64) {
                        if (app.iconBase64.isBlank()) null
                        else runCatching {
                            val b = Base64.decode(app.iconBase64, Base64.DEFAULT)
                            BitmapFactory.decodeByteArray(b, 0, b.size)
                        }.getOrNull()
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(t.cardRaised)
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (iconBmp != null) {
                            Image(
                                bitmap = iconBmp.asImageBitmap(),
                                contentDescription = app.name,
                                modifier = Modifier.size(34.dp).clip(RoundedCornerShape(8.dp))
                            )
                            Spacer(Modifier.width(10.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(app.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = t.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(app.packageName, fontSize = 11.sp, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = { vm.sendCommand("backup_apk", mapOf("package" to app.packageName)) }) {
                            Text("APK", fontSize = 11.sp)
                        }
                        Button(onClick = { vm.runSmartAction("launch_app", mapOf("package" to app.packageName)) }) {
                            Text("Open", fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // 8. Quick Permission Push
        ClayCard {
            SectionHeader(
                "Remote Permission Push",
                subtitle = "Grant missing or all permissions",
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { vm.pushPermissions("all", onlyMissing = true) }) { Text("Missing", fontSize = 11.sp) }
                        Button(onClick = { vm.pushPermissions("all", onlyMissing = false) }) { Text("Push All", fontSize = 11.sp) }
                    }
                }
            )
            Spacer(Modifier.height(8.dp))
            val permPairs = listOf(
                "Location" to caps.location,
                "System GPS" to caps.gpsEnabled,
                "Accessibility" to caps.accessibility,
                "Device Admin" to caps.deviceAdmin,
                "Battery Exempt" to caps.batteryExempt,
                "Notifications" to caps.notifications,
                "SMS" to caps.sms,
                "Media" to caps.media,
                "All Files" to caps.allFiles,
                "Camera" to caps.camera
            )
            permPairs.chunked(2).forEach { pair ->
                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { (lbl, ok) ->
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            color = t.cardRaised
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(lbl, fontSize = 12.sp, color = t.ink)
                                Text(if (ok) "OK" else "Off", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (ok) t.online else t.warning)
                            }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MiniChip(label: String, active: Boolean) {
    val t = LocalArgoTokens.current
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (active) t.online.copy(alpha = 0.15f) else t.tile
    ) {
        Text(
            "$label ${if (active) "ON" else "OFF"}",
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = if (active) t.online else t.muted
        )
    }
}

@Composable
private fun QuickToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val t = LocalArgoTokens.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 13.sp, color = t.ink, fontWeight = FontWeight.Medium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SpecTile(label: String, value: String, sub: String, modifier: Modifier = Modifier) {
    val t = LocalArgoTokens.current
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = t.cardRaised
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(label, fontSize = 11.sp, color = t.muted)
            Spacer(Modifier.height(2.dp))
            Text(value, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = t.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, fontSize = 11.sp, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun BatteryCurveChart(points: List<BatteryPoint>) {
    val t = LocalArgoTokens.current
    Surface(shape = RoundedCornerShape(16.dp), color = t.cardRaised, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text("24h Battery History (${points.size} pts)", fontSize = 11.sp, color = t.muted)
            Spacer(Modifier.height(6.dp))
            Canvas(modifier = Modifier.fillMaxWidth().height(54.dp)) {
                if (points.size < 2) return@Canvas
                val linePath = Path()
                val areaPath = Path()
                val w = size.width
                val h = size.height
                points.forEachIndexed { idx, p ->
                    val x = (idx.toFloat() / (points.size - 1)) * w
                    val y = h - (p.battery.coerceIn(0, 100) / 100f) * (h - 8f) - 4f
                    if (idx == 0) {
                        linePath.moveTo(x, y)
                        areaPath.moveTo(x, h)
                        areaPath.lineTo(x, y)
                    } else {
                        linePath.lineTo(x, y)
                        areaPath.lineTo(x, y)
                    }
                    if (idx == points.lastIndex) {
                        areaPath.lineTo(x, h)
                        areaPath.close()
                    }
                }
                drawPath(
                    path = areaPath,
                    brush = Brush.verticalGradient(listOf(t.accent.copy(alpha = 0.28f), Color.Transparent))
                )
                drawPath(
                    path = linePath,
                    color = t.accent,
                    style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        }
    }
}

@Composable
private fun UnlockPadCard(hasPasscode: Boolean, vm: AdminViewModel) {
    val t = LocalArgoTokens.current
    var mode by remember { mutableStateOf("pin") }
    var pinInput by remember { mutableStateOf("") }
    var showPin by remember { mutableStateOf(false) }
    val patternSeq = remember { mutableStateListOf<Int>() }
    var pointerPos by remember { mutableStateOf<Offset?>(null) }

    ClayCard {
        SectionHeader(
            "Unlock Phone (PIN or Pattern)",
            subtitle = "Save once per device • Unlock anytime",
            trailing = { StatusPill(if (hasPasscode) "Saved" else "Not Saved", if (hasPasscode) t.online else t.muted) }
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SegmentedChip("PIN / Text", mode == "pin", { mode = "pin" })
            SegmentedChip("Pattern Lock", mode == "pattern", { mode = "pattern" })
        }
        Spacer(Modifier.height(10.dp))
        if (mode == "pin") {
            OutlinedTextField(
                value = pinInput,
                onValueChange = { pinInput = it },
                label = { Text("PIN or password") },
                visualTransformation = if (showPin) VisualTransformation.None else PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { showPin = !showPin }) { Text(if (showPin) "Hide" else "Show") }
                OutlinedButton(onClick = { if (pinInput.isNotBlank()) vm.savePasscode(pinInput) }) { Text("Save") }
                TextButton(onClick = { vm.clearPasscode(); pinInput = "" }) { Text("Clear") }
                Button(onClick = { vm.unlockDevice(pinInput.ifBlank { null }) }, modifier = Modifier.weight(1f)) { Text("Unlock Now") }
            }
        } else {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Canvas(
                    modifier = Modifier
                        .size(210.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(t.cardRaised)
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { start ->
                                    patternSeq.clear()
                                    pointerPos = start
                                    val dot = hitPatternDot(start, size.width.toFloat(), size.height.toFloat())
                                    if (dot > 0) patternSeq.add(dot)
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    pointerPos = change.position
                                    val dot = hitPatternDot(change.position, size.width.toFloat(), size.height.toFloat())
                                    if (dot > 0 && !patternSeq.contains(dot)) patternSeq.add(dot)
                                },
                                onDragEnd = { pointerPos = null },
                                onDragCancel = { pointerPos = null }
                            )
                        }
                ) {
                    val centers = patternCenters(size.width, size.height)
                    if (patternSeq.isNotEmpty()) {
                        val path = Path()
                        patternSeq.forEachIndexed { idx, id ->
                            val pt = centers[id - 1]
                            if (idx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
                        }
                        pointerPos?.let { path.lineTo(it.x, it.y) }
                        drawPath(path, color = t.accent, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                    centers.forEachIndexed { i, pt ->
                        val selected = patternSeq.contains(i + 1)
                        if (selected) {
                            drawCircle(color = t.accent.copy(alpha = 0.22f), radius = 18.dp.toPx(), center = pt)
                        }
                        drawCircle(
                            color = if (selected) t.accent else t.muted.copy(alpha = 0.45f),
                            radius = if (selected) 8.dp.toPx() else 6.dp.toPx(),
                            center = pt
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (patternSeq.isEmpty()) "Draw pattern (min 4 dots)" else "Pattern: ${patternSeq.joinToString(" → ")}",
                fontSize = 12.sp,
                color = t.muted
            )
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = {
                    if (patternSeq.size >= 4) vm.savePasscode("pattern:${patternSeq.joinToString("-")}")
                    else vm.showToast("Connect at least 4 dots")
                }) { Text("Save Pattern") }
                TextButton(onClick = { patternSeq.clear() }) { Text("Redraw") }
                Button(onClick = {
                    val code = if (patternSeq.size >= 4) "pattern:${patternSeq.joinToString("-")}" else null
                    vm.unlockDevice(code)
                }, modifier = Modifier.weight(1f)) { Text("Unlock") }
            }
        }
    }
}

private fun patternCenters(w: Float, h: Float): List<Offset> {
    val pts = mutableListOf<Offset>()
    for (r in 0..2) {
        for (c in 0..2) {
            pts.add(Offset((w / 3f) * (c + 0.5f), (h / 3f) * (r + 0.5f)))
        }
    }
    return pts
}

private fun hitPatternDot(pos: Offset, w: Float, h: Float): Int {
    val pts = patternCenters(w, h)
    pts.forEachIndexed { idx, c ->
        if (hypot(pos.x - c.x, pos.y - c.y) <= w * 0.12f) return idx + 1
    }
    return 0
}
