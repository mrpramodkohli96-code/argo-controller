package com.argo.admin

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.argo.admin.ui.AdminTab
import com.argo.admin.ui.AdminUiState
import com.argo.admin.ui.AdminViewModel
import com.argo.admin.ui.screens.AppSettingsScreen
import com.argo.admin.ui.screens.AuthScreen
import com.argo.admin.ui.screens.BroadcastFleetDialog
import com.argo.admin.ui.screens.CommandPaletteDialog
import com.argo.admin.ui.screens.DashboardScreen
import com.argo.admin.ui.screens.DeviceSettingsScreen
import com.argo.admin.ui.screens.LocationScreen
import com.argo.admin.ui.screens.MediaFilesScreen
import com.argo.admin.ui.screens.MessagesCallsScreen
import com.argo.admin.ui.screens.PairAgentDialog
import com.argo.admin.ui.screens.PermissionsMdmScreen
import com.argo.admin.ui.screens.ScreenStudioScreen
import com.argo.admin.ui.screens.WifiDevicesScreen
import com.argo.admin.ui.theme.ArgoConfirmDialog
import com.argo.admin.ui.theme.ArgoTheme
import com.argo.admin.ui.theme.ClayCard
import com.argo.admin.ui.theme.LocalArgoTokens
import com.argo.admin.ui.theme.StatusPill
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val vm: AdminViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by vm.ui.collectAsStateWithLifecycle()
            ArgoTheme(darkMode = state.darkMode, paletteKey = state.paletteKey) {
                if (!state.signedIn) {
                    AuthScreen(state = state, vm = vm)
                } else {
                    AdminConsoleShell(state = state, vm = vm)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdminConsoleShell(state: AdminUiState, vm: AdminViewModel) {
    val t = LocalArgoTokens.current
    var showDeviceSheet by remember { mutableStateOf(false) }
    var showPairDialog by remember { mutableStateOf(false) }
    var showBroadcastDialog by remember { mutableStateOf(false) }
    var showCmdPalette by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showUnpairConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(state.toastMessage) {
        if (!state.toastMessage.isNullOrBlank()) {
            delay(2600)
            vm.clearToast()
        }
    }

    Scaffold(
        containerColor = t.bg,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(t.bg)
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(t.ink),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("A", color = t.bg, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text("Argo Admin", fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = t.ink)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                StatusPill(state.wsState, if (state.wsConnected) t.online else t.warning)
                                if (state.tunnelReady) StatusPill("Tunnel", t.online)
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = t.cardRaised,
                            border = BorderStroke(1.dp, t.border),
                            modifier = Modifier.clickable { showCmdPalette = true }
                        ) {
                            Text("⌘", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = t.ink, modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp))
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = t.cardRaised,
                            border = BorderStroke(1.dp, t.border),
                            modifier = Modifier.clickable { showBroadcastDialog = true }
                        ) {
                            Text("All", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = t.ink, modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp))
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = t.accent,
                            modifier = Modifier.clickable {
                                vm.createAgentPairing("")
                                showPairDialog = true
                            }
                        ) {
                            Text("+ Pair", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                        }
                    }
                }

                // Active Device Switcher Bar
                val sel = state.selectedDevice
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = t.cardRaised,
                    border = BorderStroke(1.dp, t.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showDeviceSheet = true }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(if (sel?.online == true) t.online else t.offline)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    sel?.name?.ifBlank { sel.model } ?: "No Devices Paired",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = t.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    if (sel != null) {
                                        val bat = sel.telemetry.battery
                                        val net = sel.telemetry.networkType
                                        "${if (sel.online) "Online" else "Offline"} • ${if (bat >= 0) "$bat%" else "--"} • $net (${state.devices.size} total)"
                                    } else "Tap + Pair to add an Android device",
                                    fontSize = 11.sp,
                                    color = t.muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (sel != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = t.accentSoft,
                                    modifier = Modifier.clickable { vm.loadEverything() }
                                ) {
                                    Text("↻ Sync", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = t.accent, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                                }
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = t.danger.copy(alpha = 0.14f),
                                    modifier = Modifier.clickable { vm.stopAllActions() }
                                ) {
                                    Text("■ Stop", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = t.danger, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        bottomBar = {
            // Floating Warm Alabaster Capsule Navigation Dock
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = t.cardRaised,
                    border = BorderStroke(1.dp, t.border),
                    shadowElevation = 4.dp
                ) {
                    Row(
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AdminTab.entries.forEach { tab ->
                            val active = state.activeTab == tab
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (active) t.ink else Color.Transparent,
                                modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable { vm.selectTab(tab) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (active) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(t.accent)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    Text(
                                        tab.label,
                                        fontSize = 12.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                        color = if (active) t.bg else t.muted
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val device = state.selectedDevice
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                val isStandalone = state.activeTab == AdminTab.Wifi || state.activeTab == AdminTab.Settings
                if (!isStandalone && device == null) {
                    ClayCard(raised = true) {
                        Text("Connect your first Android device", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = t.ink)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Tap + Pair above to generate a QR code or 6-digit pairing code for your target phone, or open Wi-Fi / Settings.",
                            fontSize = 13.sp,
                            color = t.muted
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.createAgentPairing(""); showPairDialog = true }) { Text("+ Pair Device") }
                            OutlinedButton(onClick = { vm.refreshDevices() }) { Text("Refresh") }
                        }
                    }
                } else {
                    when (state.activeTab) {
                        AdminTab.Dashboard -> if (device != null) DashboardScreen(device, state, vm)
                        AdminTab.Screen -> ScreenStudioScreen(state, vm)
                        AdminTab.Location -> if (device != null) LocationScreen(device, state, vm)
                        AdminTab.Media -> MediaFilesScreen(state, vm)
                        AdminTab.Messages -> MessagesCallsScreen(state, vm)
                        AdminTab.Device -> DeviceSettingsScreen(state, vm)
                        AdminTab.Permissions -> if (device != null) PermissionsMdmScreen(device, state, vm)
                        AdminTab.Wifi -> WifiDevicesScreen(state, vm)
                        AdminTab.Settings -> AppSettingsScreen(state, vm)
                    }
                }
                Spacer(Modifier.height(24.dp))
            }

            // Floating Frosted Toast
            AnimatedVisibility(
                visible = !state.toastMessage.isNullOrBlank(),
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 6.dp, start = 20.dp, end = 20.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = t.ink,
                    shadowElevation = 6.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(t.accent))
                        Spacer(Modifier.width(8.dp))
                        Text(state.toastMessage.orEmpty(), color = t.bg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    if (showDeviceSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDeviceSheet = false },
            containerColor = t.cardRaised
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Paired Devices (${state.devices.size})", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = t.ink)
                    TextButton(onClick = { vm.refreshDevices() }) { Text("↻ Refresh") }
                }
                state.devices.forEach { d ->
                    val selected = d.id == state.selectedDevice?.id
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (selected) t.accentSoft else t.card,
                        border = BorderStroke(1.dp, if (selected) t.accent else t.border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                vm.selectDevice(d.id)
                                showDeviceSheet = false
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(d.name.ifBlank { d.model }, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = t.ink)
                                Text(
                                    "${d.manufacturer} ${d.model} • ${if (d.online) d.telemetry.networkType else "Offline"}",
                                    fontSize = 11.sp,
                                    color = t.muted
                                )
                            }
                            StatusPill(
                                if (d.telemetry.battery >= 0) "${d.telemetry.battery}%" else if (d.online) "ON" else "Off",
                                if (d.online) t.online else t.offline
                            )
                        }
                    }
                }
                if (state.selectedDevice != null) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { showDeviceSheet = false; showRenameDialog = true }, modifier = Modifier.weight(1f)) {
                            Text("Rename")
                        }
                        Button(
                            onClick = { showDeviceSheet = false; showUnpairConfirm = true },
                            colors = ButtonDefaults.buttonColors(containerColor = t.danger),
                            modifier = Modifier.weight(1f)
                        ) { Text("Unpair", color = Color.White) }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    if (showRenameDialog && state.selectedDevice != null) {
        var nextName by remember { mutableStateOf(state.selectedDevice!!.name) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = t.cardRaised,
            title = { Text("Rename Device", fontWeight = FontWeight.Bold) },
            text = { OutlinedTextField(value = nextName, onValueChange = { nextName = it }, label = { Text("Device name") }, singleLine = true) },
            confirmButton = { Button(onClick = { vm.renameDevice(nextName); showRenameDialog = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") } }
        )
    }

    if (showUnpairConfirm && state.selectedDevice != null) {
        ArgoConfirmDialog(
            title = "Unpair ${state.selectedDevice!!.name}?",
            message = "This will revoke the phone's token and remove it from your fleet.",
            confirmText = "Unpair",
            onConfirm = { vm.unpairDevice(); showUnpairConfirm = false },
            onDismiss = { showUnpairConfirm = false }
        )
    }

    if (showPairDialog) PairAgentDialog(state, vm) { showPairDialog = false }
    if (showBroadcastDialog) BroadcastFleetDialog(vm) { showBroadcastDialog = false }
    if (showCmdPalette) CommandPaletteDialog(vm) { showCmdPalette = false }
}
