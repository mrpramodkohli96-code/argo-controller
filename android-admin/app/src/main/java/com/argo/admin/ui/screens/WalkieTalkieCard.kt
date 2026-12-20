package com.argo.admin.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.argo.admin.ui.AdminUiState
import com.argo.admin.ui.AdminViewModel
import com.argo.admin.ui.theme.ClayCard
import com.argo.admin.ui.theme.LocalArgoTokens
import com.argo.admin.ui.theme.SectionHeader
import com.argo.admin.ui.theme.StatusPill

@Composable
fun WalkieTalkieCard(
    state: AdminUiState,
    vm: AdminViewModel
) {
    val t = LocalArgoTokens.current
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current

    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            vm.showToast("Microphone permission is required for Walkie-Talkie")
        }
    }

    fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    val ringSize by animateDpAsState(
        targetValue = if (state.pttTalking) (118 + (state.pttLevel * 44)).dp else 108.dp,
        label = "pttRing"
    )

    ClayCard(raised = true) {
        SectionHeader(
            "Live Walkie-Talkie",
            subtitle = "No ringing or dialing • plays live through speaker even when locked",
            trailing = {
                val badgeText = when {
                    state.pttTalking && state.pttBroadcastAll -> "LIVE ALL"
                    state.pttTalking -> "LIVE"
                    !state.pttReceivingFrom.isNullOrBlank() -> "RX"
                    else -> "Ready"
                }
                val badgeColor = when {
                    state.pttTalking -> t.danger
                    !state.pttReceivingFrom.isNullOrBlank() -> t.online
                    else -> t.muted
                }
                StatusPill(badgeText, badgeColor)
            }
        )

        if (!state.pttReceivingFrom.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = t.online.copy(alpha = 0.14f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Incoming live voice from ${state.pttReceivingFrom}…",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = t.online,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(164.dp),
            contentAlignment = Alignment.Center
        ) {
            // Audio-reactive pulsing ring
            Box(
                modifier = Modifier
                    .size(ringSize)
                    .clip(CircleShape)
                    .background(
                        if (state.pttTalking) t.danger.copy(alpha = 0.24f)
                        else t.accent.copy(alpha = 0.12f)
                    )
            )

            // Big Ten-Ten style Push-to-Talk button
            Box(
                modifier = Modifier
                    .size(104.dp)
                    .clip(CircleShape)
                    .background(if (state.pttTalking) t.danger else t.accent)
                    .pointerInput(state.pttLocked, state.pttLoud, state.pttBroadcastAll, state.selectedDeviceId) {
                        detectTapGestures(
                            onPress = {
                                if (!hasMic()) {
                                    micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    return@detectTapGestures
                                }
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (!state.pttTalking) {
                                    vm.startPttTalk()
                                }
                                tryAwaitRelease()
                                if (!state.pttLocked) {
                                    vm.stopPttTalk()
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (state.pttTalking) "LIVE" else "HOLD",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        if (state.pttTalking) (if (state.pttLocked) "LOCKED" else "TALKING") else "TO TALK",
                        color = Color.White.copy(alpha = 0.88f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = {
                    if (!hasMic()) {
                        micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        vm.togglePttHandsFree()
                    }
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(if (state.pttLocked && state.pttTalking) "Stop Hands-Free" else "Hands-Free Lock", fontSize = 12.sp)
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Play Loud (Override Silent)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = t.ink)
                Text("Plays on speaker even while locked", fontSize = 10.sp, color = t.muted)
            }
            Switch(checked = state.pttLoud, onCheckedChange = { vm.setPttLoud(it) })
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Broadcast to All Phones", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = t.ink)
                Text("Stream live voice to every online device", fontSize = 10.sp, color = t.muted)
            }
            Switch(checked = state.pttBroadcastAll, onCheckedChange = { vm.setPttBroadcastAll(it) })
        }
    }
}
