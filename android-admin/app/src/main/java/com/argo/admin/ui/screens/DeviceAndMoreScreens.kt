package com.argo.admin.ui.screens

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.argo.admin.data.DeviceInfo
import com.argo.admin.ui.AdminTab
import com.argo.admin.ui.AdminUiState
import com.argo.admin.ui.AdminViewModel
import com.argo.admin.ui.theme.ArgoConfirmDialog
import com.argo.admin.ui.theme.ArgoPalettes
import com.argo.admin.ui.theme.ClayCard
import com.argo.admin.ui.theme.LocalArgoTokens
import com.argo.admin.ui.theme.SectionHeader
import com.argo.admin.ui.theme.SegmentedChip
import com.argo.admin.ui.theme.StatusPill
import com.argo.admin.ui.theme.formatDateTime
import com.argo.admin.ui.theme.formatSize

@Composable
fun DeviceSettingsScreen(state: AdminUiState, vm: AdminViewModel) {
    val t = LocalArgoTokens.current
    val s = state.liveDeviceSettings
    var brightness by remember(s.screenBrightness) { mutableFloatStateOf(s.screenBrightness.toFloat().coerceIn(1f, 255f)) }

    val apkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.installApk(uri)
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1. Live Android System Settings
        ClayCard(raised = true) {
            SectionHeader(
                "Live Android Device Settings",
                subtitle = if (s.source == "adb") "ADB: ${s.adbSerial}" else "Telemetry fallback",
                trailing = { Button(onClick = { vm.loadLiveDeviceSettings() }) { Text("↻ Refresh", fontSize = 11.sp) } }
            )
            if (s.note.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(s.note, fontSize = 11.sp, color = t.warning)
            }
            Spacer(Modifier.height(8.dp))
            SysToggle("Wi-Fi", s.wifiOn) { vm.updateLiveDeviceSetting("wifi", it) }
            SysToggle("Bluetooth", s.bluetoothOn) { vm.updateLiveDeviceSetting("bluetooth", it) }
            SysToggle("Mobile Data", s.mobileData) { vm.updateLiveDeviceSetting("mobile_data", it) }
            SysToggle("Airplane Mode", s.airplaneModeOn) { vm.updateLiveDeviceSetting("airplane", it) }
            SysToggle("GPS Location", s.gpsEnabled) { vm.updateLiveDeviceSetting("gps", it) }
            SysToggle("Developer Mode", s.developerEnabled) { vm.updateLiveDeviceSetting("developer", it) }
            SysToggle("Wireless Debug", s.wirelessAdbEnabled) { vm.updateLiveDeviceSetting("wireless_adb", it) }
            SysToggle("Auto Rotate", s.autoRotate) { vm.updateLiveDeviceSetting("auto_rotate", it) }
            SysToggle("Auto Brightness", s.autoBrightness) { vm.updateLiveDeviceSetting("auto_brightness", it) }
            SysToggle("Auto Date/Time", s.autoTime) { vm.updateLiveDeviceSetting("auto_time", it) }

            Spacer(Modifier.height(8.dp))
            Text("Screen Brightness: ${brightness.toInt()} / 255", fontSize = 12.sp, color = t.muted)
            Slider(
                value = brightness,
                onValueChange = { brightness = it },
                valueRange = 1f..255f,
                onValueChangeFinished = { vm.updateLiveDeviceSetting("brightness", brightness.toInt()) }
            )

            Text("Screen Timeout", fontSize = 12.sp, color = t.muted)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(15000 to "15s", 30000 to "30s", 60000 to "1m", 120000 to "2m", 300000 to "5m").forEach { (ms, lbl) ->
                    SegmentedChip(lbl, s.screenOffTimeout == ms, { vm.updateLiveDeviceSetting("screen_off_timeout", ms) })
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Phone Font Scale", fontSize = 12.sp, color = t.muted)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0.85 to "0.85×", 1.0 to "1.0×", 1.15 to "1.15×", 1.3 to "1.3×").forEach { (sc, lbl) ->
                    SegmentedChip(lbl, kotlin.math.abs(s.fontScale - sc) < 0.05, { vm.updateLiveDeviceSetting("font_scale", sc) })
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Animation Speed", fontSize = 12.sp, color = t.muted)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0.0 to "0×", 0.5 to "0.5×", 1.0 to "1.0×", 1.5 to "1.5×").forEach { (sc, lbl) ->
                    SegmentedChip(lbl, kotlin.math.abs(s.animatorDurationScale - sc) < 0.1, { vm.updateLiveDeviceSetting("animator_scale", sc) })
                }
            }
        }

        // 2. Storage Analyzer
        ClayCard {
            SectionHeader(
                "Storage Analyzer & Backups",
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { vm.exportData("sms") }) { Text("SMS Backup", fontSize = 11.sp) }
                        Button(onClick = { vm.sendCommand("get_storage_stats"); vm.showToast("Scanning storage…") }) {
                            Text("Scan", fontSize = 11.sp)
                        }
                    }
                }
            )
            Spacer(Modifier.height(8.dp))
            val st = state.storageStats
            if (st == null) {
                Text("Tap Scan to analyze Photos, Videos, WhatsApp, Downloads & large files.", fontSize = 12.sp, color = t.muted)
            } else {
                Text(
                    "Photos ${formatSize(st.photosBytes)} • Videos ${formatSize(st.videosBytes)} • WhatsApp ${formatSize(st.whatsappBytes)} • Downloads ${formatSize(st.downloadsBytes)} • Free ${formatSize(st.freeBytes)}",
                    fontSize = 12.sp,
                    color = t.ink
                )
                Spacer(Modifier.height(8.dp))
                st.largestFiles.forEach { lf ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(t.cardRaised).padding(8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(lf.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = t.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(formatSize(lf.size), fontSize = 11.sp, color = t.muted)
                        }
                        TextButton(onClick = { vm.sendCommand("upload_file_to_pc", mapOf("path" to lf.path, "kind" to "file_download")) }) {
                            Text("Pull", fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // 3. APK Installer & Open Phone Settings
        ClayCard {
            SectionHeader(
                "APK Installer & Phone Settings",
                trailing = { Button(onClick = { apkLauncher.launch("application/vnd.android.package-archive") }) { Text("Install APK", fontSize = 11.sp) } }
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.openDeviceSettings("app_info") }) { Text("App Info", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.sendCommand("open_permissions") }) { Text("Agent Perms", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.openDeviceSettings("wifi") }) { Text("Wi-Fi", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.openDeviceSettings("developer") }) { Text("Developer", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.openDeviceSettings("accessibility") }) { Text("Accessibility", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.openDeviceSettings("battery") }) { Text("Battery", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.openDeviceSettings("main") }) { Text("All Settings", fontSize = 11.sp) }
            }
        }
    }
}

@Composable
private fun SysToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val t = LocalArgoTokens.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 13.sp, color = t.ink)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun PermissionsMdmScreen(device: DeviceInfo, state: AdminUiState, vm: AdminViewModel) {
    val t = LocalArgoTokens.current
    val caps = device.capabilities
    var pkgInput by remember { mutableStateOf("") }
    var confirmReboot by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ClayCard(raised = true) {
            SectionHeader(
                "Remote Permission Push",
                subtitle = "Grants via ADB silently or opens prompt",
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { vm.pushPermissions("all", onlyMissing = true) }) { Text("Missing", fontSize = 11.sp) }
                        Button(onClick = { vm.pushPermissions("all", onlyMissing = false) }) { Text("Push All", fontSize = 11.sp) }
                    }
                }
            )
            Spacer(Modifier.height(8.dp))
            val matrix = listOf(
                Triple("location", "Location & Background GPS", caps.location),
                Triple("gps", "System GPS Switch", caps.gpsEnabled),
                Triple("accessibility", "Accessibility (Touch / Keys)", caps.accessibility),
                Triple("device_admin", "Device Admin (Lock / MDM)", caps.deviceAdmin),
                Triple("battery", "Battery Optimization Exempt", caps.batteryExempt),
                Triple("notifications", "Notification Listener", caps.notifications),
                Triple("sms", "SMS Messages", caps.sms),
                Triple("media", "Photos & Media Gallery", caps.media),
                Triple("all_files", "All Files Access", caps.allFiles),
                Triple("camera", "Camera & Mic", caps.camera),
                Triple("screen", "Screen Capture Active", caps.screenActive)
            )
            matrix.forEach { (key, label, ok) ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(t.cardRaised).padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = t.ink)
                        Text(if (ok) "Granted" else "Needs attention", fontSize = 10.sp, color = if (ok) t.online else t.warning)
                    }
                    OutlinedButton(onClick = { vm.pushPermissions(key, onlyMissing = false) }) { Text("Push", fontSize = 11.sp) }
                }
            }
        }

        ClayCard {
            SectionHeader("Device Admin & MDM Policies")
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.sendCommand("lock") }, modifier = Modifier.weight(1f)) { Text("Force Lock", fontSize = 11.sp) }
                OutlinedButton(onClick = { vm.sendCommand("mdm_set_camera_disabled", mapOf("disabled" to true)) }, modifier = Modifier.weight(1f)) { Text("Disable Cam", fontSize = 11.sp) }
            }
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.sendCommand("mdm_set_camera_disabled", mapOf("disabled" to false)) }, modifier = Modifier.weight(1f)) { Text("Enable Cam", fontSize = 11.sp) }
                Button(onClick = { confirmReboot = true }, colors = ButtonDefaults.buttonColors(containerColor = t.danger), modifier = Modifier.weight(1f)) {
                    Text("MDM Reboot", color = Color.White, fontSize = 11.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = pkgInput, onValueChange = { pkgInput = it }, label = { Text("Package name") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { if (pkgInput.isNotBlank()) vm.sendCommand("mdm_hide_app", mapOf("package" to pkgInput.trim(), "hidden" to true)) }) { Text("Hide", fontSize = 11.sp) }
                TextButton(onClick = { if (pkgInput.isNotBlank()) vm.sendCommand("mdm_hide_app", mapOf("package" to pkgInput.trim(), "hidden" to false)) }) { Text("Unhide", fontSize = 11.sp) }
            }
        }

        ClayCard {
            SectionHeader("Command Audit Log", trailing = { TextButton(onClick = { vm.loadAuditLogs() }) { Text("Refresh") } })
            Spacer(Modifier.height(6.dp))
            state.auditLogs.take(30).forEach { log ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("${log.action} (${log.status})", fontSize = 12.sp, color = t.ink, fontWeight = FontWeight.Medium)
                    Text(formatDateTime(log.createdAt), fontSize = 11.sp, color = t.muted)
                }
            }
        }
    }

    if (confirmReboot) {
        ArgoConfirmDialog(
            title = "MDM Reboot Device?",
            message = "Reboot ${device.name} immediately? Requires Device Owner.",
            confirmText = "Reboot",
            onConfirm = { vm.sendCommand("mdm_reboot"); confirmReboot = false },
            onDismiss = { confirmReboot = false }
        )
    }
}

@Composable
fun WifiDevicesScreen(state: AdminUiState, vm: AdminViewModel) {
    val t = LocalArgoTokens.current
    val ctx = LocalContext.current
    var adbAddr by remember { mutableStateOf("") }
    var pairAddr by remember { mutableStateOf("") }
    var pairCode by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ClayCard(raised = true) {
            SectionHeader(
                "Personal Wi-Fi Devices",
                subtitle = state.lanSubnet.ifBlank { "Home Wi-Fi Scanner" },
                trailing = {
                    Button(onClick = { vm.scanLan() }, enabled = !state.lanScanning) {
                        Text(if (state.lanScanning) "Scanning…" else "Scan Wi-Fi", fontSize = 11.sp)
                    }
                }
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = adbAddr, onValueChange = { adbAddr = it }, label = { Text("ADB IP:Port") }, singleLine = true, modifier = Modifier.weight(1f))
                Button(onClick = { if (adbAddr.isNotBlank()) vm.adbConnect(adbAddr) }) { Text("Connect", fontSize = 11.sp) }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = pairAddr, onValueChange = { pairAddr = it }, label = { Text("Pair IP:Port") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = pairCode, onValueChange = { pairCode = it }, label = { Text("Code") }, singleLine = true, modifier = Modifier.width(96.dp))
                OutlinedButton(onClick = { if (pairAddr.isNotBlank() && pairCode.isNotBlank()) vm.adbPair(pairAddr, pairCode) }) { Text("Pair", fontSize = 11.sp) }
            }
            Spacer(Modifier.height(10.dp))
            if (state.lanDevices.isEmpty()) {
                Text("Tap Scan Wi-Fi to discover devices on your PC's Wi-Fi network.", fontSize = 12.sp, color = t.muted)
            } else {
                state.lanDevices.forEach { d ->
                    Surface(shape = RoundedCornerShape(14.dp), color = t.cardRaised, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${d.hostname.ifBlank { d.role }} — ${d.ip}", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = t.ink)
                            Text("${d.role} • ${d.mac} • Ports: ${d.openPorts.joinToString(", ").ifBlank { "none" }}", fontSize = 11.sp, color = t.muted)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { vm.pingLan(d.ip) }) { Text("Ping", fontSize = 11.sp) }
                                if (d.hasWebUi) {
                                    OutlinedButton(onClick = {
                                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://${d.ip}"))) }
                                    }) { Text("Web UI", fontSize = 11.sp) }
                                }
                                Button(onClick = { adbAddr = "${d.ip}:5555"; pairAddr = "${d.ip}:" }) {
                                    Text(if (d.adbConnected) "ADB Linked" else "Use ADB", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AppSettingsScreen(state: AdminUiState, vm: AdminViewModel) {
    val t = LocalArgoTokens.current
    val s = state.serverSettings
    var pubUrl by remember(s.publicUrl) { mutableStateOf(s.publicUrl) }
    var tunnelTok by remember(s.cloudflareTunnelToken) { mutableStateOf(s.cloudflareTunnelToken) }
    var autoTunnel by remember(s.autoTunnel) { mutableStateOf(s.autoTunnel) }
    var locInt by remember(s.locationIntervalSec) { mutableStateOf(s.locationIntervalSec.toString()) }
    var saveDir by remember(s.saveDir) { mutableStateOf(s.saveDir) }
    var subdirs by remember(s.saveSubdirByType) { mutableStateOf(s.saveSubdirByType) }

    var ruleName by remember { mutableStateOf("") }
    var ruleVal by remember { mutableStateOf("15") }
    var ruleAction by remember { mutableStateOf("alert") }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1. Admin Connection & Theme
        ClayCard(raised = true) {
            SectionHeader("Argo Admin Console", subtitle = "Connected to ${state.serverUrl}")
            Spacer(Modifier.height(8.dp))
            Text("Account: ${state.userName} (${state.userEmail})", fontSize = 12.sp, color = t.muted)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.rediscoverServer() }, modifier = Modifier.weight(1f)) { Text("Auto-Discover", fontSize = 12.sp) }
                Button(onClick = { vm.signOut() }, colors = ButtonDefaults.buttonColors(containerColor = t.danger), modifier = Modifier.weight(1f)) {
                    Text("Sign Out", color = Color.White, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text("Dark Mode", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = t.ink)
                    Text("Warm Alabaster Light / Charcoal Dark", fontSize = 11.sp, color = t.muted)
                }
                Switch(checked = state.darkMode, onCheckedChange = { vm.setTheme(it) })
            }
            Spacer(Modifier.height(8.dp))
            Text("Dynamic Color Palette", fontSize = 12.sp, color = t.muted)
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ArgoPalettes.forEach { pal ->
                    val selected = pal.key == state.paletteKey
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(pal.accent)
                            .then(if (selected) Modifier.border(3.dp, t.ink, CircleShape) else Modifier)
                            .clickable { vm.setPalette(pal.key) }
                    )
                }
            }
        }

        // 2. PC Relay & Tunnel Settings
        ClayCard {
            SectionHeader(
                "PC Relay & Internet Tunnel",
                subtitle = if (s.tunnelPublicUrl.isNotBlank()) s.tunnelPublicUrl else "Local Wi-Fi",
                trailing = { OutlinedButton(onClick = { vm.restartTunnel() }) { Text("Restart", fontSize = 11.sp) } }
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Auto-start Cloudflare Tunnel", fontSize = 12.sp, color = t.ink)
                Switch(checked = autoTunnel, onCheckedChange = { autoTunnel = it })
            }
            OutlinedTextField(value = pubUrl, onValueChange = { pubUrl = it }, label = { Text("Custom Public URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(value = tunnelTok, onValueChange = { tunnelTok = it }, label = { Text("Named Tunnel Token") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(value = locInt, onValueChange = { locInt = it }, label = { Text("Default GPS Interval (sec)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(value = saveDir, onValueChange = { saveDir = it }, label = { Text("PC Save Folder") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Organize into subfolders", fontSize = 12.sp, color = t.ink)
                Switch(checked = subdirs, onCheckedChange = { subdirs = it })
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { vm.saveServerSettings(pubUrl, tunnelTok, autoTunnel, locInt.toIntOrNull() ?: 10, saveDir, subdirs) },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Save & Apply PC Settings") }
        }

        // 3. Smart Automations
        ClayCard {
            SectionHeader("Smart Automations", subtitle = "IF Battery ≤ % → THEN Action")
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = ruleName, onValueChange = { ruleName = it }, label = { Text("Rule name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = ruleVal, onValueChange = { ruleVal = it }, label = { Text("Bat %") }, singleLine = true, modifier = Modifier.width(84.dp))
                Row(modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("alert" to "Alert", "get_location" to "+GPS", "low_brightness" to "Dim 25%").forEach { (k, lbl) ->
                        SegmentedChip(lbl, ruleAction == k, { ruleAction = k })
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Button(onClick = {
                vm.createAutomation(ruleName, ruleVal, ruleAction)
                ruleName = ""
            }, modifier = Modifier.fillMaxWidth()) { Text("+ Add Automation Rule") }
            Spacer(Modifier.height(8.dp))
            state.automations.forEach { r ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(t.cardRaised).padding(8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(r.name, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = t.ink)
                        Text("IF battery ≤ ${r.triggerValue}% → ${r.actionType}", fontSize = 11.sp, color = t.muted)
                    }
                    Switch(checked = r.enabled, onCheckedChange = { vm.toggleAutomation(r.id, it) })
                    TextButton(onClick = { vm.deleteAutomation(r.id) }) { Text("✕", color = t.danger) }
                }
            }
        }

        // 4. About, Changelog & Server Logs
        ClayCard {
            SectionHeader("Argo v${state.appInfo.version}", subtitle = "Created by ${state.appInfo.creator}")
            Spacer(Modifier.height(8.dp))
            state.appInfo.changelog.take(4).forEach { rel ->
                Text("v${rel.version} — ${rel.title}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = t.ink)
                rel.items.take(3).forEach { item ->
                    Text("• $item", fontSize = 11.sp, color = t.muted)
                }
                Spacer(Modifier.height(6.dp))
            }
            if (state.appInfo.logs.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("Server Logs (latest)", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = t.ink)
                Surface(shape = RoundedCornerShape(12.dp), color = t.cardRaised, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        state.appInfo.logs.takeLast(15).joinToString("\n"),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = t.muted,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun PairAgentDialog(state: AdminUiState, vm: AdminViewModel, onDismiss: () -> Unit) {
    val t = LocalArgoTokens.current
    val clipboard = LocalClipboardManager.current
    var label by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = t.cardRaised,
        title = { Text("Pair New Agent Phone", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("Device Label") }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(onClick = { vm.createAgentPairing(label) }) { Text("Create", fontSize = 11.sp) }
                }
                state.pairingResult?.let { pr ->
                    val qrBmp = remember(pr.qrBase64) {
                        runCatching {
                            val b = Base64.decode(pr.qrBase64, Base64.DEFAULT)
                            BitmapFactory.decodeByteArray(b, 0, b.size)
                        }.getOrNull()
                    }
                    if (qrBmp != null) {
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Image(bitmap = qrBmp.asImageBitmap(), contentDescription = "Pairing QR", modifier = Modifier.size(180.dp))
                        }
                    }
                    Text("6-Digit Code: ${pr.code}", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = t.accent)
                    Text("URL: ${pr.serverUrl}", fontSize = 11.sp, color = t.muted)
                    OutlinedButton(onClick = {
                        clipboard.setText(AnnotatedString(pr.qrPayload))
                        vm.showToast("Pairing data copied")
                    }) { Text("Copy Pair Data") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun BroadcastFleetDialog(vm: AdminViewModel, onDismiss: () -> Unit) {
    val t = LocalArgoTokens.current
    val filePushLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            vm.broadcastFile(uri, targetSelectedOnly = false)
            onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = t.cardRaised,
        title = { Text("Broadcast to Online Fleet", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.broadcastCommand("get_location"); onDismiss() }, modifier = Modifier.fillMaxWidth()) { Text("Locate All") }
                OutlinedButton(onClick = { vm.broadcastCommand("ring"); onDismiss() }, modifier = Modifier.fillMaxWidth()) { Text("Ring All") }
                OutlinedButton(onClick = { vm.broadcastCommand("stop_ring"); onDismiss() }, modifier = Modifier.fillMaxWidth()) { Text("Stop Ring All") }
                OutlinedButton(onClick = { filePushLauncher.launch("*/*") }, modifier = Modifier.fillMaxWidth()) { Text("Send File to All") }
                Button(
                    onClick = { vm.broadcastCommand("lock"); onDismiss() },
                    colors = ButtonDefaults.buttonColors(containerColor = t.danger),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Lock All", color = Color.White) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun CommandPaletteDialog(vm: AdminViewModel, onDismiss: () -> Unit) {
    val t = LocalArgoTokens.current
    var query by remember { mutableStateOf("") }
    val actions = remember {
        listOf(
            "Dashboard & Diagnostics" to { vm.selectTab(AdminTab.Dashboard) },
            "Screen Mirror & Camera" to { vm.selectTab(AdminTab.Screen) },
            "Live GPS & Geofences" to { vm.selectTab(AdminTab.Location) },
            "Photos, Videos & Files" to { vm.selectTab(AdminTab.Media) },
            "SMS, WhatsApp, Calls & Contacts" to { vm.selectTab(AdminTab.Messages) },
            "Device Settings & Storage" to { vm.selectTab(AdminTab.Device) },
            "Permissions & MDM" to { vm.selectTab(AdminTab.Permissions) },
            "Personal Wi-Fi Devices" to { vm.selectTab(AdminTab.Wifi) },
            "App Settings & Automations" to { vm.selectTab(AdminTab.Settings) },
            "Load Everything (Full Sync)" to { vm.loadEverything() },
            "Lock Phone Screen" to { vm.sendCommand("lock") },
            "Unlock Phone → Home" to { vm.unlockDevice() },
            "Free / Clear Phone RAM" to { vm.clearMemory() },
            "Stop All Actions" to { vm.stopAllActions() },
            "Scan Cameras" to { vm.selectTab(AdminTab.Screen); vm.sendCommand("list_cameras") },
            "Scan Storage" to { vm.selectTab(AdminTab.Device); vm.sendCommand("get_storage_stats") },
            "End Active Call" to { vm.runSmartAction("end_call") }
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = t.cardRaised,
        title = { Text("Command Palette", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Search command or tab…") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Column(modifier = Modifier.height(260.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    actions.filter { query.isBlank() || it.first.contains(query, ignoreCase = true) }.forEach { (label, run) ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = t.card,
                            modifier = Modifier.fillMaxWidth().clickable { onDismiss(); run() }
                        ) {
                            Text(label, fontSize = 13.sp, color = t.ink, fontWeight = FontWeight.Medium, modifier = Modifier.padding(10.dp))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
