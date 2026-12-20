package com.argo.admin.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.argo.admin.ui.AdminUiState
import com.argo.admin.ui.AdminViewModel
import com.argo.admin.ui.theme.ClayCard
import com.argo.admin.ui.theme.LocalArgoTokens
import com.argo.admin.ui.theme.SegmentedChip
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
fun AuthScreen(
    state: AdminUiState,
    vm: AdminViewModel
) {
    val t = LocalArgoTokens.current
    var mode by remember { mutableStateOf("link") } // "link", "login", "register"
    var serverUrl by remember { mutableStateOf(state.serverUrl.ifBlank { "http://192.168.1." }) }
    var adminCode by remember { mutableStateOf("") }
    var email by remember { mutableStateOf(state.userEmail) }
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    val qrLauncher = rememberLauncherForActivityResult(ScanContract()) { res ->
        val raw = res.contents ?: return@rememberLauncherForActivityResult
        vm.handleScannedAdminQr(raw)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(t.bg)
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(t.ink),
                contentAlignment = Alignment.Center
            ) {
                Text("A", color = t.bg, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Argo Admin", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = t.ink)
                Text("Multi-Device Controller Console", fontSize = 13.sp, color = t.muted)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SegmentedChip("Admin Link / QR", mode == "link", { mode = "link" })
            SegmentedChip("Sign In", mode == "login", { mode = "login" })
            SegmentedChip("Register", mode == "register", { mode = "register" })
        }

        ClayCard(raised = true) {
            if (mode == "link") {
                Text("Connect to Argo PC Controller", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = t.ink)
                Spacer(Modifier.height(4.dp))
                Text(
                    "In your Windows Argo app, go to Settings → Link Android Admin App and click Generate Admin QR.",
                    fontSize = 12.sp,
                    color = t.muted
                )
                Spacer(Modifier.height(14.dp))

                Button(
                    onClick = {
                        val opts = ScanOptions().apply {
                            setPrompt("Scan Admin Link QR in Argo PC Settings")
                            setBeepEnabled(false)
                            setOrientationLocked(true)
                        }
                        qrLauncher.launch(opts)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = t.accent)
                ) {
                    Text("Scan Admin QR Code", fontWeight = FontWeight.Bold, color = Color.White)
                }

                Spacer(Modifier.height(14.dp))
                Text("Or enter manually:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = t.muted)
                Spacer(Modifier.height(8.dp))

                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("PC Server or Tunnel URL") },
                    placeholder = { Text("http://192.168.1.10:8765 or https://...trycloudflare.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = adminCode,
                    onValueChange = { adminCode = it },
                    label = { Text("6-Digit Admin Link Code") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))

                Button(
                    onClick = { vm.redeemAdminCode(serverUrl, adminCode) },
                    enabled = !state.authBusy && serverUrl.isNotBlank() && adminCode.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    if (state.authBusy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                    else Text("Link & Open Console", fontWeight = FontWeight.Bold)
                }
            } else {
                Text(
                    if (mode == "login") "Sign In with Account" else "Create Operator Account",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = t.ink
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("PC Server or Tunnel URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (mode == "register") {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Operator Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = {
                        if (mode == "login") vm.login(serverUrl, email, password)
                        else vm.register(serverUrl, name, email, password)
                    },
                    enabled = !state.authBusy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    if (state.authBusy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                    else Text(if (mode == "login") "Sign In" else "Register & Connect", fontWeight = FontWeight.Bold)
                }
            }

            if (!state.authError.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = t.danger.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = state.authError,
                        color = t.danger,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }

        if (vm.prefs.discoverySecret.isNotBlank()) {
            OutlinedButton(
                onClick = { vm.rediscoverServer() },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("Auto-Discover PC Tunnel URL")
            }
        }
    }
}
