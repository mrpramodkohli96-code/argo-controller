package com.argo.admin.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.argo.admin.ui.AdminUiState
import com.argo.admin.ui.AdminViewModel
import com.argo.admin.ui.theme.ArgoConfirmDialog
import com.argo.admin.ui.theme.ClayCard
import com.argo.admin.ui.theme.LocalArgoTokens
import com.argo.admin.ui.theme.SectionHeader
import com.argo.admin.ui.theme.SegmentedChip
import com.argo.admin.ui.theme.StatusPill
import com.argo.admin.ui.theme.formatDateTime

private val OTP_REGEX = Regex("""\b(\d{4,8})\b""")

@Composable
fun MessagesCallsScreen(
    state: AdminUiState,
    vm: AdminViewModel
) {
    val t = LocalArgoTokens.current
    val clipboard = LocalClipboardManager.current
    var msgView by remember { mutableStateOf("sms") } // "sms", "social", "calls", "contacts", "alerts"

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SegmentedChip("SMS Table", msgView == "sms", { msgView = "sms" })
            SegmentedChip("WhatsApp & Social", msgView == "social", {
                msgView = "social"
                vm.sendCommand("get_social_messages")
            })
            SegmentedChip("Call Log", msgView == "calls", {
                msgView = "calls"
                vm.sendCommand("list_call_log", mapOf("limit" to 80))
            })
            SegmentedChip("Contacts", msgView == "contacts", {
                msgView = "contacts"
                vm.sendCommand("list_contacts", mapOf("limit" to 180))
            })
            SegmentedChip("Notifications & UI", msgView == "alerts", { msgView = "alerts" })
        }

        when (msgView) {
            "sms" -> SmsPanel(state, vm)
            "social" -> SocialPanel(state, vm, onCopyOtp = { otp ->
                clipboard.setText(AnnotatedString(otp))
                vm.showToast("Copied OTP: $otp")
            })
            "calls" -> CallLogPanel(state, vm)
            "contacts" -> ContactsPanel(state, vm)
            "alerts" -> AlertsAndUiPanel(state, vm)
        }
    }
}

@Composable
private fun SmsPanel(state: AdminUiState, vm: AdminViewModel) {
    val t = LocalArgoTokens.current
    var readFilter by remember { mutableStateOf("all") }
    var search by remember { mutableStateOf("") }
    val selectedIds = remember { mutableStateListOf<String>() }
    var sendTo by remember { mutableStateOf("") }
    var sendBody by remember { mutableStateOf("") }
    var confirmDeleteAll by remember { mutableStateOf(false) }

    val unreadCount = state.smsList.count { !it.read }

    ClayCard {
        SectionHeader(
            "SMS Messages",
            subtitle = "$unreadCount unread of ${state.smsList.size}",
            trailing = {
                Button(onClick = { vm.sendCommand("list_messages", mapOf("limit" to 100)) }) {
                    Text("Load SMS", fontSize = 11.sp)
                }
            }
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SegmentedChip("All", readFilter == "all", { readFilter = "all" })
            SegmentedChip("Unread", readFilter == "unread", { readFilter = "unread" })
            SegmentedChip("Seen", readFilter == "read", { readFilter = "read" })
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            label = { Text("Search sender or message") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { vm.smsAction("mark_read", selectedIds.toList()); selectedIds.clear() }) { Text("Mark Read", fontSize = 11.sp) }
            OutlinedButton(onClick = { vm.smsAction("mark_all_read") }) { Text("Read All", fontSize = 11.sp) }
            OutlinedButton(onClick = { vm.smsAction("delete", selectedIds.toList()); selectedIds.clear() }) { Text("Delete Sel", fontSize = 11.sp, color = t.danger) }
            Button(onClick = { confirmDeleteAll = true }, colors = ButtonDefaults.buttonColors(containerColor = t.danger)) {
                Text("Delete All", fontSize = 11.sp, color = Color.White)
            }
            OutlinedButton(onClick = { vm.exportData("sms") }) { Text("Export JSON", fontSize = 11.sp) }
        }
        Spacer(Modifier.height(10.dp))

        val rows = remember(state.smsList, readFilter, search) {
            val q = search.trim().lowercase()
            state.smsList.filter { m ->
                val matchRead = when (readFilter) {
                    "unread" -> !m.read
                    "read" -> m.read
                    else -> true
                }
                val matchQ = q.isBlank() || "${m.contact} ${m.address} ${m.body}".lowercase().contains(q)
                matchRead && matchQ
            }
        }
        if (rows.isEmpty()) {
            Text("Tap Load SMS to read device SMS messages.", fontSize = 12.sp, color = t.muted)
        } else {
            rows.take(80).forEach { m ->
                val checked = selectedIds.contains(m.id)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(t.cardRaised)
                        .padding(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = {
                            if (it) selectedIds.add(m.id) else selectedIds.remove(m.id)
                        }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text(m.contact.ifBlank { m.address }, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = t.ink)
                            StatusPill(if (m.read) "Seen" else "Unread", if (m.read) t.muted else t.accent)
                        }
                        Text(m.body, fontSize = 12.sp, color = t.ink)
                        Text("${m.address} • ${m.type} • ${formatDateTime(m.date)}", fontSize = 10.sp, color = t.muted)
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Text("Send Quick SMS", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = t.ink)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(value = sendTo, onValueChange = { sendTo = it }, label = { Text("Phone number") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = sendBody, onValueChange = { sendBody = it }, label = { Text("Message") }, modifier = Modifier.weight(1f))
            Button(onClick = {
                if (sendTo.isNotBlank() && sendBody.isNotBlank()) {
                    vm.sendCommand("send_sms", mapOf("to" to sendTo.trim(), "message" to sendBody))
                    sendBody = ""
                }
            }) { Text("Send") }
        }
    }

    if (confirmDeleteAll) {
        ArgoConfirmDialog(
            title = "Delete All SMS?",
            message = "This will delete all SMS messages on the target phone.",
            confirmText = "Delete All",
            onConfirm = { vm.smsAction("delete_all"); confirmDeleteAll = false },
            onDismiss = { confirmDeleteAll = false }
        )
    }
}

@Composable
private fun SocialPanel(state: AdminUiState, vm: AdminViewModel, onCopyOtp: (String) -> Unit) {
    val t = LocalArgoTokens.current
    var filter by remember { mutableStateOf("all") }
    var search by remember { mutableStateOf("") }
    var replyTargetKey by remember { mutableStateOf<String?>(null) }
    var replyText by remember { mutableStateOf("") }

    ClayCard {
        SectionHeader(
            "WhatsApp & Social Stream",
            subtitle = "${state.socialMessages.size} synced",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { vm.sendCommand("clear_social_messages") }) { Text("Clear", fontSize = 11.sp) }
                    Button(onClick = { vm.sendCommand("get_social_messages") }) { Text("Sync", fontSize = 11.sp) }
                }
            }
        )
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("all" to "All", "whatsapp" to "WhatsApp", "telegram" to "Telegram", "instagram" to "Instagram").forEach { (k, lbl) ->
                SegmentedChip(lbl, filter == k, { filter = k })
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = search, onValueChange = { search = it }, label = { Text("Search sender or chat text") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))

        val rows = remember(state.socialMessages, filter, search) {
            val q = search.trim().lowercase()
            state.socialMessages.filter { m ->
                val appMatch = filter == "all" || m.app.lowercase().contains(filter) || m.packageName.lowercase().contains(filter)
                val qMatch = q.isBlank() || "${m.app} ${m.sender} ${m.text}".lowercase().contains(q)
                appMatch && qMatch
            }
        }
        if (rows.isEmpty()) {
            Text("Enable Notification Access on phone & tap Sync. New messages stream live.", fontSize = 12.sp, color = t.muted)
        } else {
            rows.take(80).forEach { m ->
                val otpMatch = if (m.text.contains("otp", true) || m.text.contains("code", true) || m.text.contains("verification", true)) {
                    OTP_REGEX.find(m.text)?.groupValues?.getOrNull(1)
                } else null

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = t.cardRaised,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text("${m.app} • ${m.sender}", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = t.ink)
                            Text(formatDateTime(m.timestamp), fontSize = 10.sp, color = t.muted)
                        }
                        Text(m.text, fontSize = 12.sp, color = t.ink)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (otpMatch != null) {
                                Button(onClick = { onCopyOtp(otpMatch) }) { Text("Copy OTP $otpMatch", fontSize = 11.sp) }
                            }
                            if (m.canReply && m.key.isNotBlank()) {
                                OutlinedButton(onClick = { replyTargetKey = if (replyTargetKey == m.key) null else m.key }) {
                                    Text("Reply", fontSize = 11.sp)
                                }
                            }
                        }
                        if (replyTargetKey == m.key) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(value = replyText, onValueChange = { replyText = it }, label = { Text("Direct reply") }, singleLine = true, modifier = Modifier.weight(1f))
                                Button(onClick = {
                                    if (replyText.isNotBlank()) {
                                        vm.sendCommand("reply_notification", mapOf("key" to m.key, "text" to replyText))
                                        replyText = ""
                                        replyTargetKey = null
                                    }
                                }) { Text("Send") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CallLogPanel(state: AdminUiState, vm: AdminViewModel) {
    val t = LocalArgoTokens.current
    var filter by remember { mutableStateOf("all") }
    ClayCard {
        SectionHeader(
            "Call Log",
            subtitle = "${state.callLog.size} entries",
            trailing = { Button(onClick = { vm.sendCommand("list_call_log", mapOf("limit" to 80)) }) { Text("Load", fontSize = 11.sp) } }
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("all" to "All", "missed" to "Missed", "incoming" to "Incoming", "outgoing" to "Outgoing").forEach { (k, lbl) ->
                SegmentedChip(lbl, filter == k, { filter = k })
            }
        }
        Spacer(Modifier.height(8.dp))
        val rows = state.callLog.filter { filter == "all" || it.type == filter }
        if (rows.isEmpty()) {
            Text("Tap Load to fetch phone call history.", fontSize = 12.sp, color = t.muted)
        } else {
            rows.forEach { c ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(t.cardRaised).padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(c.name.ifBlank { c.number }, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = t.ink)
                        Text("${c.type.uppercase()} • ${c.number} • ${c.durationSec}s • ${formatDateTime(c.date)}", fontSize = 11.sp, color = t.muted)
                    }
                    Button(onClick = { vm.runSmartAction("dial", mapOf("number" to c.number)) }) { Text("Call", fontSize = 11.sp) }
                }
            }
        }
    }
}

@Composable
private fun ContactsPanel(state: AdminUiState, vm: AdminViewModel) {
    val t = LocalArgoTokens.current
    var q by remember { mutableStateOf("") }
    ClayCard {
        SectionHeader(
            "Contacts Dialer",
            subtitle = "${state.contacts.size} contacts",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { vm.exportData("contacts") }) { Text(".vcf", fontSize = 11.sp) }
                    Button(onClick = { vm.sendCommand("list_contacts", mapOf("limit" to 180)) }) { Text("Load", fontSize = 11.sp) }
                }
            }
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = q, onValueChange = { q = it }, label = { Text("Search name or number") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        val rows = state.contacts.filter { q.isBlank() || "${it.name} ${it.number}".lowercase().contains(q.trim().lowercase()) }
        if (rows.isEmpty()) {
            Text("Tap Load to search & dial contacts from the phone.", fontSize = 12.sp, color = t.muted)
        } else {
            rows.take(100).forEach { c ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(t.cardRaised).padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(c.name, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = t.ink)
                        Text(c.number, fontSize = 11.sp, color = t.muted)
                    }
                    Button(onClick = { vm.runSmartAction("dial", mapOf("number" to c.number)) }) { Text("Call", fontSize = 11.sp) }
                }
            }
        }
    }
}

@Composable
private fun AlertsAndUiPanel(state: AdminUiState, vm: AdminViewModel) {
    val t = LocalArgoTokens.current
    ClayCard {
        SectionHeader(
            "Active Notifications",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { vm.sendCommand("clear_notifications") }) { Text("Clear", fontSize = 11.sp) }
                    Button(onClick = { vm.sendCommand("get_notifications") }) { Text("Fetch", fontSize = 11.sp) }
                }
            }
        )
        Spacer(Modifier.height(8.dp))
        if (state.notifications.isEmpty()) {
            Text("Tap Fetch to view active status bar notifications.", fontSize = 12.sp, color = t.muted)
        } else {
            state.notifications.forEach { n ->
                Surface(shape = RoundedCornerShape(12.dp), color = t.cardRaised, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("${n.app}: ${n.title}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = t.ink)
                        if (n.text.isNotBlank()) Text(n.text, fontSize = 12.sp, color = t.muted)
                    }
                }
            }
        }
    }

    ClayCard {
        SectionHeader(
            "Accessibility UI Tree",
            subtitle = "Tap any item to tap it on the phone",
            trailing = { Button(onClick = { vm.sendCommand("ui_tree") }) { Text("Capture", fontSize = 11.sp) } }
        )
        Spacer(Modifier.height(8.dp))
        if (state.uiTree.isEmpty()) {
            Text("Tap Capture to inspect live clickable UI elements.", fontSize = 12.sp, color = t.muted)
        } else {
            state.uiTree.take(60).forEach { node ->
                val label = node.text.ifBlank { node.desc }.ifBlank { node.className.substringAfterLast('.') }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(t.cardRaised)
                        .clickable { vm.sendCommand("tap", mapOf("x" to node.nx, "y" to node.ny)) }
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = t.ink)
                        Text(node.className.substringAfterLast('.'), fontSize = 10.sp, color = t.muted)
                    }
                    Text("Tap", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = t.accent)
                }
            }
        }
    }
}
