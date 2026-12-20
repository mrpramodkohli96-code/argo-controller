package com.argo.admin.ui.screens

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.argo.admin.data.FileEntry
import com.argo.admin.data.MediaItem
import com.argo.admin.ui.AdminUiState
import com.argo.admin.ui.AdminViewModel
import com.argo.admin.ui.theme.ArgoConfirmDialog
import com.argo.admin.ui.theme.ClayCard
import com.argo.admin.ui.theme.LocalArgoTokens
import com.argo.admin.ui.theme.SectionHeader
import com.argo.admin.ui.theme.SegmentedChip
import com.argo.admin.ui.theme.formatSize

@Composable
fun MediaFilesScreen(
    state: AdminUiState,
    vm: AdminViewModel
) {
    val t = LocalArgoTokens.current
    var viewMode by remember { mutableStateOf("gallery") } // "gallery", "files"
    var mediaKind by remember { mutableStateOf("all") }
    var mediaSearch by remember { mutableStateOf("") }
    var mediaSort by remember { mutableStateOf("newest") }
    var selectedMedia by remember { mutableStateOf<MediaItem?>(null) }
    var deleteMediaTarget by remember { mutableStateOf<MediaItem?>(null) }

    var pathInput by remember(state.currentFilePath) { mutableStateOf(state.currentFilePath) }
    var showMkdirDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<FileEntry?>(null) }
    var deleteFileTarget by remember { mutableStateOf<FileEntry?>(null) }

    val fileUploadLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.uploadFileToPhone(uri, pathInput)
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SegmentedChip("Photos & Videos", viewMode == "gallery", { viewMode = "gallery" })
            SegmentedChip("All Files Browser", viewMode == "files", {
                viewMode = "files"
                if (state.files.isEmpty()) vm.sendCommand("list_files", mapOf("path" to pathInput))
            })
        }

        if (viewMode == "gallery") {
            ClayCard {
                SectionHeader(
                    "Photos & Videos Gallery",
                    subtitle = "${state.mediaItems.size} items",
                    trailing = {
                        Button(onClick = { vm.sendCommand("list_media", mapOf("kind" to mediaKind, "limit" to 120)) }) {
                            Text("Load Gallery", fontSize = 11.sp)
                        }
                    }
                )
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("all" to "All", "images" to "Photos", "videos" to "Videos", "audio" to "Audio").forEach { (k, lbl) ->
                        SegmentedChip(lbl, mediaKind == k, {
                            mediaKind = k
                            vm.sendCommand("list_media", mapOf("kind" to k, "limit" to 120))
                        })
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("newest" to "Newest", "largest" to "Largest", "name" to "Name").forEach { (k, lbl) ->
                        SegmentedChip(lbl, mediaSort == k, { mediaSort = k })
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = mediaSearch,
                    onValueChange = { mediaSearch = it },
                    label = { Text("Search photos or videos") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))

                val filtered = remember(state.mediaItems, mediaSearch, mediaSort) {
                    val q = mediaSearch.trim().lowercase()
                    val base = state.mediaItems.filter { q.isBlank() || it.name.lowercase().contains(q) }
                    when (mediaSort) {
                        "largest" -> base.sortedByDescending { it.size }
                        "name" -> base.sortedBy { it.name.lowercase() }
                        else -> base.sortedByDescending { it.modified }
                    }
                }
                if (filtered.isEmpty()) {
                    Text("Tap Load Gallery to browse photos & videos on the phone.", fontSize = 12.sp, color = t.muted)
                } else {
                    filtered.chunked(3).forEach { rowItems ->
                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            rowItems.forEach { item ->
                                MediaThumbCard(item, Modifier.weight(1f)) { selectedMedia = item }
                            }
                            repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        } else {
            ClayCard {
                SectionHeader(
                    "Phone File Manager",
                    subtitle = pathInput,
                    trailing = {
                        Button(onClick = { fileUploadLauncher.launch("*/*") }) { Text("Upload", fontSize = 11.sp) }
                    }
                )
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        "/storage/emulated/0" to "Internal",
                        "/storage/emulated/0/Download" to "Downloads",
                        "/storage/emulated/0/DCIM/Camera" to "Camera",
                        "/storage/emulated/0/Movies" to "Videos",
                        "/storage/emulated/0/Documents" to "Docs"
                    ).forEach { (p, lbl) ->
                        SegmentedChip(lbl, pathInput == p, {
                            pathInput = p
                            vm.sendCommand("list_files", mapOf("path" to p))
                        })
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = {
                        val parent = pathInput.substringBeforeLast('/', "/storage/emulated/0").ifBlank { "/" }
                        pathInput = parent
                        vm.sendCommand("list_files", mapOf("path" to parent))
                    }) { Text("↑ Up", fontSize = 11.sp) }
                    OutlinedTextField(
                        value = pathInput,
                        onValueChange = { pathInput = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = { vm.sendCommand("list_files", mapOf("path" to pathInput)) }) { Text("Go", fontSize = 11.sp) }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showMkdirDialog = true }) { Text("+ New Folder", fontSize = 11.sp) }
                    TextButton(onClick = { vm.sendCommand("list_files", mapOf("path" to pathInput)) }) { Text("↻ Refresh", fontSize = 11.sp) }
                }
                Spacer(Modifier.height(8.dp))
                if (state.files.isEmpty()) {
                    Text("Folder is empty or tap Go to load files.", fontSize = 12.sp, color = t.muted)
                } else {
                    state.files.forEach { f ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(t.cardRaised)
                                .clickable {
                                    if (f.isDir) {
                                        pathInput = f.path
                                        vm.sendCommand("list_files", mapOf("path" to f.path))
                                    }
                                }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    (if (f.isDir) "📁 " else "📄 ") + f.name,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = t.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(if (f.isDir) "Folder" else formatSize(f.size), fontSize = 11.sp, color = t.muted)
                            }
                            if (!f.isDir) {
                                TextButton(onClick = {
                                    vm.sendCommand("upload_file_to_pc", mapOf("path" to f.path, "kind" to "file_download"))
                                    vm.showToast("Pulling ${f.name}…")
                                }) { Text("Save", fontSize = 11.sp) }
                                if (f.size < 500_000) {
                                    TextButton(onClick = { vm.sendCommand("read_text_file", mapOf("path" to f.path)) }) {
                                        Text("Edit", fontSize = 11.sp)
                                    }
                                }
                            }
                            TextButton(onClick = { renameTarget = f }) { Text("Ren", fontSize = 11.sp) }
                            TextButton(onClick = { deleteFileTarget = f }) { Text("✕", color = t.danger) }
                        }
                    }
                }
            }
        }
    }

    selectedMedia?.let { item ->
        AlertDialog(
            onDismissRequest = { selectedMedia = null },
            containerColor = t.cardRaised,
            title = { Text(item.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val bmp = remember(item.thumbBase64) {
                        if (item.thumbBase64.isBlank()) null
                        else runCatching {
                            val b = Base64.decode(item.thumbBase64, Base64.DEFAULT)
                            BitmapFactory.decodeByteArray(b, 0, b.size)
                        }.getOrNull()
                    }
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = item.name,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(14.dp))
                        )
                    }
                    Text("${item.kind.uppercase()} • ${formatSize(item.size)} • ${item.width}×${item.height}", fontSize = 12.sp, color = t.muted)
                    Text(item.path, fontSize = 11.sp, color = t.muted)
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.sendCommand("upload_media", mapOf("uri" to item.uri, "name" to item.name, "mime" to item.mime))
                    vm.showToast("Pulling full-res ${item.name} to Downloads…")
                    selectedMedia = null
                }) { Text("Pull Full-Res") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { deleteMediaTarget = item; selectedMedia = null }) { Text("Delete", color = t.danger) }
                    TextButton(onClick = { selectedMedia = null }) { Text("Close") }
                }
            }
        )
    }

    deleteMediaTarget?.let { item ->
        ArgoConfirmDialog(
            title = "Delete Media?",
            message = "Delete ${item.name} from the target phone?",
            confirmText = "Delete",
            onConfirm = {
                vm.sendCommand("delete_media", mapOf("uri" to item.uri, "path" to item.path))
                deleteMediaTarget = null
            },
            onDismiss = { deleteMediaTarget = null }
        )
    }

    if (showMkdirDialog) {
        var folderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showMkdirDialog = false },
            containerColor = t.cardRaised,
            title = { Text("Create Folder", fontWeight = FontWeight.Bold) },
            text = { OutlinedTextField(value = folderName, onValueChange = { folderName = it }, label = { Text("Folder name") }, singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    if (folderName.isNotBlank()) {
                        vm.sendCommand("mkdir", mapOf("path" to "${pathInput.trimEnd('/')}/${folderName.trim()}"))
                        vm.sendCommand("list_files", mapOf("path" to pathInput))
                    }
                    showMkdirDialog = false
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showMkdirDialog = false }) { Text("Cancel") } }
        )
    }

    renameTarget?.let { f ->
        var nextName by remember(f.path) { mutableStateOf(f.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = t.cardRaised,
            title = { Text("Rename", fontWeight = FontWeight.Bold) },
            text = { OutlinedTextField(value = nextName, onValueChange = { nextName = it }, label = { Text("New name") }, singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    if (nextName.isNotBlank()) {
                        vm.sendCommand("rename_file", mapOf("path" to f.path, "new_name" to nextName.trim()))
                        vm.sendCommand("list_files", mapOf("path" to pathInput))
                    }
                    renameTarget = null
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }

    deleteFileTarget?.let { f ->
        ArgoConfirmDialog(
            title = "Delete File?",
            message = "Delete ${f.name} from the phone?",
            confirmText = "Delete",
            onConfirm = {
                vm.sendCommand("delete_file", mapOf("path" to f.path))
                vm.sendCommand("list_files", mapOf("path" to pathInput))
                deleteFileTarget = null
            },
            onDismiss = { deleteFileTarget = null }
        )
    }

    state.editingFilePath?.let { path ->
        var content by remember(path, state.editingFileContent) { mutableStateOf(state.editingFileContent) }
        AlertDialog(
            onDismissRequest = { vm.clearEditingFile() },
            containerColor = t.cardRaised,
            title = { Text(path.substringAfterLast('/'), fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    modifier = Modifier.fillMaxWidth().height(260.dp)
                )
            },
            confirmButton = {
                Button(onClick = { vm.saveEditedFile(content) }) { Text("Save to Phone") }
            },
            dismissButton = { TextButton(onClick = { vm.clearEditingFile() }) { Text("Close") } }
        )
    }
}

@Composable
private fun MediaThumbCard(item: MediaItem, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val t = LocalArgoTokens.current
    val bmp = remember(item.thumbBase64) {
        if (item.thumbBase64.isBlank()) null
        else runCatching {
            val b = Base64.decode(item.thumbBase64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(b, 0, b.size)
        }.getOrNull()
    }
    Surface(
        modifier = modifier.aspectRatio(1f).clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = t.cardRaised
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (bmp != null) {
                Image(bitmap = bmp.asImageBitmap(), contentDescription = item.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text(item.kind.uppercase(), fontSize = 10.sp, color = t.muted, modifier = Modifier.align(Alignment.Center))
            }
            if (item.kind == "video") {
                Surface(
                    modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp),
                    shape = RoundedCornerShape(8.dp),
                    color = t.ink.copy(alpha = 0.78f)
                ) {
                    Text("▶", color = t.bg, fontSize = 9.sp, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
                }
            }
        }
    }
}
