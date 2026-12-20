package com.argo.admin.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.argo.admin.data.AdminPrefs
import com.argo.admin.data.AppEntry
import com.argo.admin.data.AppInfoData
import com.argo.admin.data.ArgoApi
import com.argo.admin.data.AuditLogEntry
import com.argo.admin.data.AutomationRule
import com.argo.admin.data.BatteryPoint
import com.argo.admin.data.CallLogEntry
import com.argo.admin.data.CameraInfo
import com.argo.admin.data.CaptureItem
import com.argo.admin.data.ChangelogRelease
import com.argo.admin.data.ContactEntry
import com.argo.admin.data.DeviceInfo
import com.argo.admin.data.FileEntry
import com.argo.admin.data.GeofenceZone
import com.argo.admin.data.JsonParsers
import com.argo.admin.data.LanDevice
import com.argo.admin.data.LargeFileItem
import com.argo.admin.data.LiveDeviceSettings
import com.argo.admin.data.LocationPoint
import com.argo.admin.data.MediaItem
import com.argo.admin.data.NotificationEntry
import com.argo.admin.data.PairingResult
import com.argo.admin.data.ReverseGeoInfo
import com.argo.admin.data.ServerSettings
import com.argo.admin.data.SmsMessage
import com.argo.admin.data.SocialMessage
import com.argo.admin.data.StorageStats
import com.argo.admin.data.UiTreeNode
import com.argo.admin.data.WalkieTalkieEngine
import com.argo.admin.data.toStringList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

enum class AdminTab(val label: String) {
    Dashboard("Dashboard"),
    Screen("Screen"),
    Location("Location"),
    Media("Media"),
    Messages("Messages"),
    Device("Device"),
    Permissions("MDM"),
    Wifi("Wi-Fi"),
    Settings("Settings")
}

data class AdminUiState(
    val signedIn: Boolean = false,
    val serverUrl: String = "",
    val userEmail: String = "",
    val userName: String = "",
    val authBusy: Boolean = false,
    val authError: String? = null,

    val wsState: String = "Offline",
    val wsConnected: Boolean = false,
    val tunnelReady: Boolean = false,
    val tunnelPublicUrl: String = "",

    val activeTab: AdminTab = AdminTab.Dashboard,
    val darkMode: Boolean = false,
    val paletteKey: String = "terracotta",

    val devices: List<DeviceInfo> = emptyList(),
    val selectedDeviceId: String = "",
    val toastMessage: String? = null,

    // Live Screen & Camera
    val screenFrame: Bitmap? = null,
    val screenWidth: Int = 1080,
    val screenHeight: Int = 2400,
    val cameraFrame: Bitmap? = null,
    val cameraPreviewActive: Boolean = false,
    val cameras: List<CameraInfo> = emptyList(),
    val captures: List<CaptureItem> = emptyList(),
    val activeCapture: CaptureItem? = null,
    val activeCaptureBitmap: Bitmap? = null,
    val screenRecordActive: Boolean = false,
    val voiceRecordActive: Boolean = false,
    val torchOn: Boolean = false,

    // Diagnostics & Apps
    val batteryHistory: List<BatteryPoint> = emptyList(),
    val apps: List<AppEntry> = emptyList(),
    val clipboardText: String = "",
    val storageStats: StorageStats? = null,

    // Location & Geofences
    val locationHistory: List<LocationPoint> = emptyList(),
    val reverseGeo: ReverseGeoInfo? = null,
    val geofences: List<GeofenceZone> = emptyList(),

    // Media & Files
    val mediaItems: List<MediaItem> = emptyList(),
    val currentFilePath: String = "/storage/emulated/0",
    val files: List<FileEntry> = emptyList(),
    val editingFilePath: String? = null,
    val editingFileContent: String = "",

    // Messages, Social, Calls, Contacts, Notifications, UI Tree
    val smsList: List<SmsMessage> = emptyList(),
    val socialMessages: List<SocialMessage> = emptyList(),
    val callLog: List<CallLogEntry> = emptyList(),
    val contacts: List<ContactEntry> = emptyList(),
    val notifications: List<NotificationEntry> = emptyList(),
    val uiTree: List<UiTreeNode> = emptyList(),

    // Live Device Settings, Audit, Wi-Fi, Server Settings, Automations, Pair
    val liveDeviceSettings: LiveDeviceSettings = LiveDeviceSettings(),
    val auditLogs: List<AuditLogEntry> = emptyList(),
    val lanDevices: List<LanDevice> = emptyList(),
    val lanSubnet: String = "",
    val lanScanning: Boolean = false,
    val serverSettings: ServerSettings = ServerSettings(),
    val appInfo: AppInfoData = AppInfoData(),
    val automations: List<AutomationRule> = emptyList(),
    val pairingResult: PairingResult? = null,

    // Live Walkie-Talkie (Ten-Ten style PTT)
    val pttTalking: Boolean = false,
    val pttLocked: Boolean = false,
    val pttLoud: Boolean = true,
    val pttBroadcastAll: Boolean = false,
    val pttLevel: Float = 0f,
    val pttReceivingFrom: String? = null
) {
    val selectedDevice: DeviceInfo?
        get() = devices.firstOrNull { it.id == selectedDeviceId } ?: devices.firstOrNull()
}

class AdminViewModel(application: Application) : AndroidViewModel(application) {
    val prefs = AdminPrefs(application)
    val api = ArgoApi(application, prefs)

    private val _ui = MutableStateFlow(
        AdminUiState(
            signedIn = prefs.isSignedIn,
            serverUrl = prefs.serverUrl,
            userEmail = prefs.userEmail,
            userName = prefs.userName,
            darkMode = prefs.darkMode,
            paletteKey = prefs.paletteKey,
            selectedDeviceId = prefs.selectedDeviceId
        )
    )
    val ui: StateFlow<AdminUiState> = _ui.asStateFlow()

    private var reconnectJob: Job? = null
    private var telemetryPollJob: Job? = null
    private var lastGeoKey = ""
    private var pendingDownloadKind = ""

    private val walkieTalkie = WalkieTalkieEngine(
        onSendJson = { obj -> api.sendWsJson(obj) },
        onLevel = { lvl -> _ui.update { it.copy(pttLevel = lvl) } },
        onReceivingChanged = { from -> _ui.update { it.copy(pttReceivingFrom = from) } }
    )

    init {
        if (prefs.isSignedIn) {
            bootSession()
        }
    }

    fun showToast(msg: String) {
        if (msg.isBlank()) return
        _ui.update { it.copy(toastMessage = msg) }
    }

    fun clearToast() {
        _ui.update { it.copy(toastMessage = null) }
    }

    fun selectTab(tab: AdminTab) {
        _ui.update { it.copy(activeTab = tab) }
        when (tab) {
            AdminTab.Location -> {
                loadLocationHistory()
                loadGeofences()
                val loc = _ui.value.selectedDevice?.lastLocation ?: _ui.value.locationHistory.firstOrNull()
                if (loc != null) reverseGeocode(loc.lat, loc.lon)
            }
            AdminTab.Screen -> {
                loadCaptures()
                if (_ui.value.cameras.isEmpty()) sendCommand("list_cameras")
            }
            AdminTab.Device -> {
                loadLiveDeviceSettings()
            }
            AdminTab.Permissions -> {
                loadAuditLogs()
            }
            AdminTab.Wifi -> {
                if (_ui.value.lanDevices.isEmpty()) scanLan()
            }
            AdminTab.Settings -> {
                loadSettingsAndAppInfo()
                loadAutomations()
            }
            else -> Unit
        }
    }

    fun setTheme(dark: Boolean) {
        prefs.darkMode = dark
        _ui.update { it.copy(darkMode = dark) }
    }

    fun setPalette(key: String) {
        prefs.paletteKey = key
        _ui.update { it.copy(paletteKey = key) }
    }

    // ---- Auth & Discovery ----
    fun login(serverUrl: String, email: String, password: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(authBusy = true, authError = null) }
            runCatching {
                val base = normalizeUrl(serverUrl)
                val body = JSONObject().put("email", email.trim()).put("password", password)
                val res = api.requestJson("POST", "/api/auth/login", body, baseUrlOverride = base, withAuth = false)
                applyAuthResponse(base, res)
            }.onFailure { e ->
                _ui.update { it.copy(authBusy = false, authError = e.message ?: "Login failed") }
            }
        }
    }

    fun register(serverUrl: String, name: String, email: String, password: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(authBusy = true, authError = null) }
            runCatching {
                val base = normalizeUrl(serverUrl)
                val body = JSONObject()
                    .put("name", name.trim())
                    .put("email", email.trim())
                    .put("password", password)
                val res = api.requestJson("POST", "/api/auth/register", body, baseUrlOverride = base, withAuth = false)
                applyAuthResponse(base, res)
            }.onFailure { e ->
                _ui.update { it.copy(authBusy = false, authError = e.message ?: "Registration failed") }
            }
        }
    }

    fun redeemAdminCode(serverUrl: String, code: String, localUrls: List<String> = emptyList(), discoverySecret: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(authBusy = true, authError = null) }
            runCatching {
                val candidates = (listOf(normalizeUrl(serverUrl)) + localUrls.map { normalizeUrl(it) }).filter { it.isNotBlank() }.distinct()
                var lastErr: Throwable? = null
                var succeeded = false
                for (base in candidates) {
                    val attempt = runCatching {
                        val body = JSONObject().put("code", code.trim())
                        val res = api.requestJson("POST", "/api/admin/pair/redeem", body, baseUrlOverride = base, withAuth = false)
                        if (discoverySecret.isNotBlank() && prefs.discoverySecret.isBlank()) {
                            prefs.discoverySecret = discoverySecret
                        }
                        applyAuthResponse(base, res)
                    }
                    if (attempt.isSuccess) {
                        succeeded = true
                        break
                    } else {
                        lastErr = attempt.exceptionOrNull()
                    }
                }
                if (!succeeded) throw lastErr ?: IllegalStateException("Could not reach server")
            }.onFailure { e ->
                _ui.update { it.copy(authBusy = false, authError = e.message ?: "Invalid admin code") }
            }
        }
    }

    fun handleScannedAdminQr(raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull()
        if (json == null) {
            _ui.update { it.copy(authError = "Unrecognized QR code") }
            return
        }
        val url = json.optString("server_url").trim()
        val adminCode = json.optString("admin_code").trim()
        val secret = json.optString("discovery_secret").trim()
        val locals = json.optJSONArray("local_urls").toStringList()
        if (adminCode.isNotBlank() && (url.isNotBlank() || locals.isNotEmpty())) {
            redeemAdminCode(url.ifBlank { locals.first() }, adminCode, locals, secret)
        } else {
            _ui.update { it.copy(authError = "This QR is not an Argo Admin Link QR (generate it in PC Settings → Link Android Admin App)") }
        }
    }

    private fun applyAuthResponse(baseUrl: String, res: JSONObject) {
        val token = res.optString("token")
        val user = res.optJSONObject("user") ?: JSONObject()
        val secret = res.optString("discovery_secret").ifBlank { prefs.discoverySecret }
        val locals = res.optJSONArray("local_urls").toStringList()
        val pubUrl = res.optString("public_url").trim().trimEnd('/')

        prefs.serverUrl = baseUrl
        prefs.authToken = token
        prefs.userEmail = user.optString("email", "")
        prefs.userName = user.optString("name", "Operator")
        if (secret.isNotBlank()) prefs.discoverySecret = secret
        if (locals.isNotEmpty()) prefs.localUrlsCsv = locals.joinToString(",")
        else if (pubUrl.isNotBlank() && pubUrl != baseUrl) prefs.localUrlsCsv = pubUrl

        _ui.update {
            it.copy(
                signedIn = true,
                authBusy = false,
                authError = null,
                serverUrl = prefs.serverUrl,
                userEmail = prefs.userEmail,
                userName = prefs.userName
            )
        }
        bootSession()
    }

    fun signOut() {
        reconnectJob?.cancel()
        telemetryPollJob?.cancel()
        api.disconnectWebSocket()
        prefs.clearSession()
        _ui.value = AdminUiState(
            signedIn = false,
            serverUrl = prefs.serverUrl,
            userEmail = prefs.userEmail,
            darkMode = prefs.darkMode,
            paletteKey = prefs.paletteKey
        )
    }

    fun rediscoverServer() {
        viewModelScope.launch(Dispatchers.IO) {
            showToast("Searching for PC server…")
            val found = api.resolveBestServerUrl()
            if (found != null) {
                _ui.update { it.copy(serverUrl = found) }
                showToast("Connected to $found")
                connectWs()
                refreshDevices()
            } else {
                showToast("Could not reach PC server on Wi-Fi or Tunnel")
            }
        }
    }

    private fun bootSession() {
        viewModelScope.launch(Dispatchers.IO) {
            val best = api.resolveBestServerUrl()
            if (best != null) {
                _ui.update { it.copy(serverUrl = best) }
            }
            refreshDevices()
            refreshTunnelStatus()
            connectWs()
            startTelemetryPoll()
        }
    }

    private fun startTelemetryPoll() {
        telemetryPollJob?.cancel()
        telemetryPollJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive && prefs.isSignedIn) {
                delay(12_000)
                val dev = _ui.value.selectedDevice
                if (dev != null && dev.online) {
                    sendCommand("refresh_telemetry")
                }
                refreshTunnelStatus()
            }
        }
    }

    private fun connectWs() {
        if (!prefs.isSignedIn) return
        _ui.update { it.copy(wsState = "Connecting…", wsConnected = false) }
        api.connectWebSocket(
            onOpen = {
                _ui.update { it.copy(wsState = "Online", wsConnected = true) }
                val sel = _ui.value.selectedDeviceId
                if (sel.isNotBlank()) {
                    api.sendWsJson(JSONObject().put("type", "request_cached_frame").put("device_id", sel))
                }
            },
            onMessage = { msg -> handleWsMessage(msg) },
            onClosedOrFailed = { reason ->
                _ui.update { it.copy(wsState = "Reconnecting", wsConnected = false) }
                scheduleReconnect(reason)
            }
        )
    }

    private fun scheduleReconnect(@Suppress("UNUSED_PARAMETER") reason: String) {
        if (!prefs.isSignedIn) return
        reconnectJob?.cancel()
        reconnectJob = viewModelScope.launch(Dispatchers.IO) {
            delay(2000)
            if (prefs.isSignedIn) {
                val best = api.resolveBestServerUrl()
                if (best != null) {
                    _ui.update { it.copy(serverUrl = best) }
                }
                connectWs()
            }
        }
    }

    private fun handleWsMessage(msg: JSONObject) {
        val type = msg.optString("type")
        val devId = msg.optString("device_id")
        val selectedId = _ui.value.selectedDevice?.id ?: _ui.value.selectedDeviceId

        when (type) {
            "snapshot" -> {
                val arr = msg.optJSONArray("devices") ?: JSONArray()
                val list = List(arr.length()) { JsonParsers.parseDevice(arr.getJSONObject(it)) }
                applyDeviceList(list)
            }
            "device_status" -> {
                val online = msg.optBoolean("online", false)
                val ts = msg.optLong("timestamp", 0L)
                val hello = msg.optJSONObject("hello")
                val exists = _ui.value.devices.any { it.id == devId }
                if (!exists) {
                    refreshDevices()
                } else {
                    _ui.update { st ->
                        st.copy(
                            devices = st.devices.map { d ->
                                if (d.id != devId) d
                                else {
                                    val telObj = hello?.optJSONObject("telemetry")
                                    val capObj = hello?.optJSONObject("capabilities")
                                    d.copy(
                                        online = online,
                                        lastSeen = if (ts > 0) ts else d.lastSeen,
                                        telemetry = if (telObj != null) JsonParsers.parseDevice(JSONObject().put("last_telemetry", telObj)).telemetry else d.telemetry,
                                        capabilities = if (capObj != null) JsonParsers.parseCapabilities(capObj) else d.capabilities
                                    )
                                }
                            }
                        )
                    }
                }
            }
            "telemetry" -> {
                val telObj = msg.optJSONObject("telemetry") ?: return
                val capObj = msg.optJSONObject("capabilities")
                val ts = msg.optLong("timestamp", System.currentTimeMillis() / 1000L)
                _ui.update { st ->
                    st.copy(
                        devices = st.devices.map { d ->
                            if (d.id != devId) d
                            else d.copy(
                                online = true,
                                lastSeen = ts,
                                telemetry = JsonParsers.parseDevice(JSONObject().put("last_telemetry", telObj)).telemetry,
                                capabilities = if (capObj != null) JsonParsers.parseCapabilities(capObj) else d.capabilities
                            )
                        }
                    )
                }
            }
            "location_update" -> {
                val locObj = msg.optJSONObject("location") ?: return
                val pt = JsonParsers.parseLocation(locObj)
                _ui.update { st ->
                    val updatedDevs = st.devices.map { if (it.id == devId) it.copy(lastLocation = pt) else it }
                    val updatedHist = if (devId == selectedId) (listOf(pt) + st.locationHistory).take(250) else st.locationHistory
                    st.copy(devices = updatedDevs, locationHistory = updatedHist)
                }
                if (devId == selectedId && _ui.value.activeTab == AdminTab.Location) {
                    reverseGeocode(pt.lat, pt.lon)
                }
            }
            "screen_frame" -> if (devId == selectedId) {
                val b64 = msg.optString("image")
                val bmp = decodeBase64Bitmap(b64)
                if (bmp != null) {
                    _ui.update {
                        it.copy(
                            screenFrame = bmp,
                            screenWidth = msg.optInt("width", bmp.width).coerceAtLeast(1),
                            screenHeight = msg.optInt("height", bmp.height).coerceAtLeast(1)
                        )
                    }
                }
            }
            "ptt_start" -> {
                walkieTalkie.startPlayback(
                    sampleRate = msg.optInt("sample_rate", 16000),
                    fromName = msg.optString("from_name", "Phone")
                )
            }
            "ptt_audio" -> {
                walkieTalkie.enqueuePcmBase64(
                    pcmBase64 = msg.optString("pcm"),
                    sampleRate = msg.optInt("sample_rate", 16000)
                )
            }
            "ptt_stop" -> {
                walkieTalkie.stopPlayback()
            }
            "camera_frame" -> if (devId == selectedId) {
                val bmp = decodeBase64Bitmap(msg.optString("image"))
                if (bmp != null) {
                    _ui.update { it.copy(cameraFrame = bmp, cameraPreviewActive = true) }
                }
            }
            "apps" -> if (devId == selectedId) {
                val arr = msg.optJSONArray("data") ?: JSONArray()
                val parsed = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    AppEntry(
                        name = o.optString("name", o.optString("package")),
                        packageName = o.optString("package"),
                        iconBase64 = o.optString("icon")
                    )
                }
                _ui.update { it.copy(apps = parsed) }
            }
            "cameras_list" -> if (devId == selectedId) {
                val arr = msg.optJSONArray("data") ?: JSONArray()
                val cams = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    CameraInfo(
                        id = o.optString("id"),
                        facing = o.optString("facing", "back"),
                        role = o.optString("role", ""),
                        label = o.optString("label", "Camera ${o.optString("id")}"),
                        megapixels = o.optInt("megapixels", 0),
                        maxRes = o.optString("max_res", "")
                    )
                }
                _ui.update { it.copy(cameras = cams) }
            }
            "clipboard" -> if (devId == selectedId) {
                val txt = msg.optJSONObject("data")?.optString("text").orEmpty()
                _ui.update { it.copy(clipboardText = txt) }
                showToast("Clipboard synced from phone")
            }
            "messages" -> if (devId == selectedId) {
                val arr = msg.optJSONArray("data") ?: JSONArray()
                val sms = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    SmsMessage(
                        id = o.optString("id"),
                        address = o.optString("address"),
                        contact = o.optString("contact"),
                        body = o.optString("body"),
                        type = o.optString("type", "inbox"),
                        read = o.optBoolean("read", true),
                        date = o.optLong("date", 0L)
                    )
                }
                _ui.update { it.copy(smsList = sms) }
            }
            "social_messages" -> if (devId == selectedId) {
                val arr = msg.optJSONArray("data") ?: JSONArray()
                val list = List(arr.length()) { i -> parseSocial(arr.getJSONObject(i)) }
                _ui.update { it.copy(socialMessages = list) }
            }
            "social_message" -> if (devId == selectedId) {
                val o = msg.optJSONObject("data") ?: return
                val item = parseSocial(o)
                _ui.update { it.copy(socialMessages = (listOf(item) + it.socialMessages).take(200)) }
                showToast("${item.app}: ${item.sender}")
            }
            "call_log" -> if (devId == selectedId) {
                val arr = msg.optJSONArray("data") ?: JSONArray()
                val logs = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    CallLogEntry(
                        id = o.optString("id"),
                        number = o.optString("number"),
                        name = o.optString("name"),
                        type = o.optString("type", "incoming"),
                        date = o.optLong("date", 0L),
                        durationSec = o.optLong("duration_sec", 0L)
                    )
                }
                _ui.update { it.copy(callLog = logs) }
            }
            "contacts_list" -> if (devId == selectedId) {
                val arr = msg.optJSONArray("data") ?: JSONArray()
                val list = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    ContactEntry(name = o.optString("name"), number = o.optString("number"))
                }
                _ui.update { it.copy(contacts = list) }
            }
            "notifications" -> if (devId == selectedId) {
                val arr = msg.optJSONArray("data") ?: JSONArray()
                val list = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    NotificationEntry(
                        packageName = o.optString("package"),
                        app = o.optString("app"),
                        title = o.optString("title"),
                        text = o.optString("text"),
                        key = o.optString("key"),
                        timestamp = o.optLong("timestamp", 0L)
                    )
                }
                _ui.update { it.copy(notifications = list) }
            }
            "ui_tree" -> if (devId == selectedId) {
                val arr = msg.optJSONArray("data") ?: JSONArray()
                val nodes = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    UiTreeNode(
                        text = o.optString("text"),
                        desc = o.optString("desc"),
                        className = o.optString("class"),
                        clickable = o.optBoolean("clickable", false),
                        editable = o.optBoolean("editable", false),
                        nx = o.optDouble("nx", 0.5),
                        ny = o.optDouble("ny", 0.5)
                    )
                }
                _ui.update { it.copy(uiTree = nodes) }
                showToast("Captured ${nodes.size} UI nodes")
            }
            "media_list" -> if (devId == selectedId) {
                val arr = msg.optJSONArray("data") ?: JSONArray()
                val items = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    MediaItem(
                        uri = o.optString("uri"),
                        kind = o.optString("kind"),
                        name = o.optString("name"),
                        size = o.optLong("size", 0L),
                        mime = o.optString("mime"),
                        modified = o.optLong("modified", 0L),
                        path = o.optString("path"),
                        width = o.optInt("width", 0),
                        height = o.optInt("height", 0),
                        durationMs = o.optLong("duration_ms", 0L),
                        thumbBase64 = o.optString("thumb")
                    )
                }
                _ui.update { it.copy(mediaItems = items) }
            }
            "files_list" -> if (devId == selectedId) {
                val arr = msg.optJSONArray("data") ?: JSONArray()
                val pathMeta = msg.optJSONObject("meta")?.optString("path").orEmpty()
                val list = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    FileEntry(
                        name = o.optString("name"),
                        path = o.optString("path"),
                        isDir = o.optBoolean("is_dir", false),
                        size = o.optLong("size", 0L),
                        modified = o.optLong("modified", 0L)
                    )
                }
                _ui.update {
                    it.copy(
                        files = list,
                        currentFilePath = if (pathMeta.isNotBlank()) pathMeta else it.currentFilePath
                    )
                }
            }
            "file_text" -> if (devId == selectedId) {
                val d = msg.optJSONObject("data") ?: return
                _ui.update {
                    it.copy(
                        editingFilePath = d.optString("path"),
                        editingFileContent = d.optString("content")
                    )
                }
            }
            "storage_stats" -> if (devId == selectedId) {
                val d = msg.optJSONObject("data") ?: return
                val lArr = d.optJSONArray("largest_files") ?: JSONArray()
                val large = List(lArr.length()) { i ->
                    val o = lArr.getJSONObject(i)
                    LargeFileItem(o.optString("name"), o.optLong("size"), o.optString("path"))
                }
                _ui.update {
                    it.copy(
                        storageStats = StorageStats(
                            totalBytes = d.optLong("total_bytes"),
                            usedBytes = d.optLong("used_bytes"),
                            freeBytes = d.optLong("free_bytes"),
                            photosBytes = d.optLong("photos_bytes"),
                            videosBytes = d.optLong("videos_bytes"),
                            downloadsBytes = d.optLong("downloads_bytes"),
                            audioBytes = d.optLong("audio_bytes"),
                            whatsappBytes = d.optLong("whatsapp_bytes"),
                            largestFiles = large
                        )
                    )
                }
            }
            "file_ready" -> if (devId == selectedId) {
                val cap = CaptureItem(
                    transferId = msg.optString("transfer_id"),
                    kind = msg.optString("kind"),
                    filename = msg.optString("filename"),
                    mime = msg.optString("mime"),
                    size = msg.optLong("size"),
                    savedPath = msg.optString("saved_path"),
                    createdAt = System.currentTimeMillis() / 1000L,
                    url = msg.optString("url")
                )
                if (cap.kind in listOf("photo_capture", "video_capture", "audio_capture", "screen_record")) {
                    _ui.update {
                        it.copy(
                            captures = (listOf(cap) + it.captures).distinctBy { c -> c.transferId }.take(60),
                            activeCapture = cap,
                            voiceRecordActive = if (cap.kind == "audio_capture") false else it.voiceRecordActive,
                            screenRecordActive = if (cap.kind == "screen_record") false else it.screenRecordActive
                        )
                    }
                    if (cap.mime.startsWith("image/") || cap.kind == "photo_capture") {
                        loadCaptureBitmap(cap)
                    }
                    showToast("Ready: ${cap.filename}")
                } else {
                    // Auto-save pulled file / media preview / apk backup to Android Downloads/ArgoAdmin
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching {
                            val saved = api.downloadToDeviceDownloads(cap.url, cap.filename, cap.mime)
                            showToast("Saved to $saved")
                        }.onFailure { e -> showToast("Ready: ${cap.filename} (${e.message})") }
                    }
                    if (cap.mime.startsWith("image/")) {
                        _ui.update { it.copy(activeCapture = cap) }
                        loadCaptureBitmap(cap)
                    }
                }
            }
            "geofence_alert", "automation_alert" -> {
                showToast(msg.optString("message", msg.optString("rule_name", "Alert")))
            }
            "command_result" -> if (devId == selectedId) {
                val ok = msg.optBoolean("ok", true)
                val message = msg.optString("message")
                if (!ok && message.isNotBlank()) showToast("Error: $message")
                else if (message.isNotBlank()) showToast(message)
            }
            "error" -> showToast(msg.optString("message", "Command failed"))
        }
    }

    private fun parseSocial(o: JSONObject) = SocialMessage(
        app = o.optString("app", "App"),
        packageName = o.optString("package", ""),
        sender = o.optString("sender", "Unknown"),
        text = o.optString("text", ""),
        timestamp = o.optLong("timestamp", 0L),
        key = o.optString("key", ""),
        canReply = o.optBoolean("can_reply", false)
    )

    private fun applyDeviceList(list: List<DeviceInfo>) {
        val currentId = _ui.value.selectedDeviceId
        val nextId = when {
            currentId.isNotBlank() && list.any { it.id == currentId } -> currentId
            list.isNotEmpty() -> list.first().id
            else -> ""
        }
        if (nextId.isNotBlank()) prefs.selectedDeviceId = nextId
        _ui.update { it.copy(devices = list, selectedDeviceId = nextId) }
        if (nextId.isNotBlank() && _ui.value.locationHistory.isEmpty()) {
            loadLocationHistory()
            loadBatteryHistory()
            loadGeofences()
        }
    }

    fun refreshDevices() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("GET", "/api/devices")
                val arr = res.optJSONArray("devices") ?: JSONArray()
                val list = List(arr.length()) { JsonParsers.parseDevice(arr.getJSONObject(it)) }
                applyDeviceList(list)
            }.onFailure { e -> showToast(e.message ?: "Failed to load devices") }
        }
    }

    fun selectDevice(deviceId: String) {
        prefs.selectedDeviceId = deviceId
        _ui.update {
            it.copy(
                selectedDeviceId = deviceId,
                screenFrame = null,
                cameraFrame = null,
                cameraPreviewActive = false,
                apps = emptyList(),
                cameras = emptyList(),
                smsList = emptyList(),
                socialMessages = emptyList(),
                callLog = emptyList(),
                contacts = emptyList(),
                mediaItems = emptyList(),
                files = emptyList(),
                notifications = emptyList(),
                uiTree = emptyList(),
                storageStats = null,
                reverseGeo = null
            )
        }
        lastGeoKey = ""
        api.sendWsJson(JSONObject().put("type", "request_cached_frame").put("device_id", deviceId))
        loadLocationHistory()
        loadBatteryHistory()
        loadGeofences()
        loadAuditLogs()
        loadCaptures()
    }

    fun loadEverything() {
        val dev = _ui.value.selectedDevice ?: return
        if (!dev.online) {
            showToast("Device is offline")
            return
        }
        sendCommand("refresh_telemetry")
        sendCommand("list_apps")
        sendCommand("list_cameras")
        sendCommand("list_messages", mapOf("limit" to 100))
        sendCommand("get_social_messages")
        sendCommand("get_notifications")
        sendCommand("list_media", mapOf("kind" to "all", "limit" to 100))
        sendCommand("list_files", mapOf("path" to _ui.value.currentFilePath))
        sendCommand("get_location")
        loadCaptures()
        loadBatteryHistory()
        showToast("Syncing all phone data…")
    }

    fun sendCommand(command: String, params: Map<String, Any?> = emptyMap()) {
        val devId = _ui.value.selectedDevice?.id
        if (devId.isNullOrBlank()) {
            showToast("Select a device first")
            return
        }
        val paramsJson = JSONObject()
        for ((k, v) in params) {
            if (v != null) paramsJson.put(k, v)
        }
        val sentWs = api.sendWsJson(
            JSONObject()
                .put("type", "command")
                .put("device_id", devId)
                .put("command", command)
                .put("params", paramsJson)
        )
        if (!sentWs) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    val body = JSONObject().put("command", command).put("params", paramsJson)
                    api.requestJson("POST", "/api/devices/$devId/command", body)
                }.onFailure { e -> showToast(e.message ?: "Command failed") }
            }
        }
    }

    fun renameDevice(newName: String) {
        val devId = _ui.value.selectedDevice?.id ?: return
        if (newName.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                api.requestJson("PATCH", "/api/devices/$devId", JSONObject().put("name", newName.trim()))
                refreshDevices()
                showToast("Device renamed")
            }.onFailure { showToast(it.message ?: "Rename failed") }
        }
    }

    fun unpairDevice() {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                api.requestJson("DELETE", "/api/devices/$devId")
                refreshDevices()
                showToast("Device unpaired")
            }.onFailure { showToast(it.message ?: "Unpair failed") }
        }
    }

    fun toggleTorch() {
        val next = !_ui.value.torchOn
        _ui.update { it.copy(torchOn = next) }
        sendCommand("torch", mapOf("enabled" to next))
    }

    fun toggleQuickSetting(setting: String, enabled: Boolean) {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson(
                    "POST",
                    "/api/devices/$devId/toggle",
                    JSONObject().put("setting", setting).put("enabled", enabled)
                )
                showToast(res.optString("detail").ifBlank { "${setting.uppercase()} ${if (enabled) "ON" else "OFF"}" })
            }.onFailure { showToast(it.message ?: "Toggle failed") }
        }
    }

    fun savePasscode(passcode: String) {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                api.requestJson("PUT", "/api/devices/$devId/passcode", JSONObject().put("passcode", passcode))
                refreshDevices()
                showToast("Passcode saved locally")
            }.onFailure { showToast(it.message ?: "Save failed") }
        }
    }

    fun clearPasscode() {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                api.requestJson("DELETE", "/api/devices/$devId/passcode")
                refreshDevices()
                showToast("Saved passcode cleared")
            }.onFailure { showToast(it.message ?: "Clear failed") }
        }
    }

    fun unlockDevice(passcodeOverride: String? = null) {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val body = JSONObject()
                if (!passcodeOverride.isNullOrBlank()) body.put("passcode", passcodeOverride)
                val res = api.requestJson("POST", "/api/devices/$devId/unlock", body)
                showToast(res.optString("detail", "Unlock sent"))
            }.onFailure { showToast(it.message ?: "Unlock failed") }
        }
    }

    fun stopAllActions() {
        val devId = _ui.value.selectedDevice?.id ?: return
        _ui.update { it.copy(torchOn = false, screenRecordActive = false, voiceRecordActive = false, cameraPreviewActive = false) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("POST", "/api/devices/$devId/stop-all")
                showToast(res.optString("detail", "Stopped all actions"))
            }.onFailure { showToast(it.message ?: "Stop failed") }
        }
    }

    fun clearMemory() {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("POST", "/api/devices/$devId/clear-memory")
                showToast(res.optString("detail", "Memory cleared"))
                delay(700)
                sendCommand("refresh_telemetry")
            }.onFailure { showToast(it.message ?: "Clear memory failed") }
        }
    }

    fun runSmartAction(action: String, params: Map<String, Any?> = emptyMap()) {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val pJson = JSONObject()
                for ((k, v) in params) if (v != null) pJson.put(k, v)
                val res = api.requestJson(
                    "POST",
                    "/api/devices/$devId/action",
                    JSONObject().put("action", action).put("params", pJson)
                )
                showToast(res.optString("detail", "Done"))
            }.onFailure { showToast(it.message ?: "Action failed") }
        }
    }

    fun loadBatteryHistory() {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("GET", "/api/devices/$devId/battery-history?hours=24")
                val arr = res.optJSONArray("points") ?: JSONArray()
                val pts = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    BatteryPoint(
                        battery = o.optInt("battery", -1),
                        tempC = o.optDouble("temp_c", 0.0),
                        charging = o.optInt("charging", 0) == 1 || o.optBoolean("charging", false),
                        recordedAt = o.optLong("recorded_at", 0L)
                    )
                }.filter { it.battery >= 0 }
                _ui.update { it.copy(batteryHistory = pts) }
            }
        }
    }

    // ---- Screen & Camera & Captures ----
    fun startScreenRecord(durationSec: Int) {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson(
                    "POST",
                    "/api/devices/$devId/screen-record/start",
                    JSONObject().put("duration_sec", durationSec)
                )
                if (res.optBoolean("ok")) {
                    _ui.update { it.copy(screenRecordActive = true) }
                }
                showToast(res.optString("detail", "Screen record started"))
            }.onFailure { showToast(it.message ?: "Failed") }
        }
    }

    fun stopScreenRecord() {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("POST", "/api/devices/$devId/screen-record/stop")
                _ui.update { it.copy(screenRecordActive = false) }
                if (res.optBoolean("ok")) {
                    showToast("Screen recording saved!")
                    loadCaptures()
                } else {
                    showToast(res.optString("detail", "No active screen recording"))
                }
            }.onFailure {
                _ui.update { st -> st.copy(screenRecordActive = false) }
                showToast(it.message ?: "Stop failed")
            }
        }
    }

    fun startCameraPreview(cameraChoice: String) {
        sendCommand("start_camera_preview", parseCameraParams(cameraChoice))
        _ui.update { it.copy(cameraPreviewActive = true) }
    }

    fun stopCameraPreview() {
        sendCommand("stop_camera_preview")
        _ui.update { it.copy(cameraPreviewActive = false, cameraFrame = null) }
    }

    fun capturePhoto(cameraChoice: String) {
        sendCommand("capture_photo", parseCameraParams(cameraChoice))
        showToast("Capturing photo…")
    }

    fun recordVideo(cameraChoice: String, durationSec: Int) {
        val p = parseCameraParams(cameraChoice).toMutableMap()
        p["duration_sec"] = durationSec
        sendCommand("record_video", p)
        showToast(if (durationSec <= 0) "Recording video (until Stop)…" else "Recording ${durationSec}s video…")
    }

    fun recordAudio(durationSec: Int) {
        sendCommand("record_audio", mapOf("duration_sec" to durationSec))
        _ui.update { it.copy(voiceRecordActive = true) }
        showToast(if (durationSec <= 0) "Recording voice…" else "Recording ${durationSec}s voice…")
    }

    fun stopAudio() {
        sendCommand("stop_audio")
        _ui.update { it.copy(voiceRecordActive = false) }
    }

    private fun parseCameraParams(choice: String): Map<String, Any> {
        return if (choice.startsWith("id:")) {
            val parts = choice.removePrefix("id:").split("|")
            mapOf("camera_id" to parts[0], "camera" to (parts.getOrNull(1) ?: "back"))
        } else {
            mapOf("camera" to choice.ifBlank { "back" })
        }
    }

    fun loadCaptures() {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("GET", "/api/devices/$devId/captures?limit=40")
                val arr = res.optJSONArray("captures") ?: JSONArray()
                val items = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    CaptureItem(
                        transferId = o.optString("transfer_id"),
                        kind = o.optString("kind"),
                        filename = o.optString("filename"),
                        mime = o.optString("mime"),
                        size = o.optLong("size", 0L),
                        savedPath = o.optString("saved_path"),
                        transcript = o.optString("transcript"),
                        createdAt = o.optLong("created_at", 0L),
                        url = o.optString("url")
                    )
                }
                _ui.update { it.copy(captures = items) }
            }
        }
    }

    fun selectCapture(cap: CaptureItem) {
        _ui.update { it.copy(activeCapture = cap, activeCaptureBitmap = null) }
        if (cap.mime.startsWith("image/") || cap.kind == "photo_capture") {
            loadCaptureBitmap(cap)
        }
    }

    private fun loadCaptureBitmap(cap: CaptureItem) {
        if (cap.url.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val url = api.authUrl(cap.url)
                val req = okhttp3.Request.Builder().url(url).get().build()
                api.http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val bytes = resp.body?.bytes() ?: return@use
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        _ui.update { it.copy(activeCaptureBitmap = bmp) }
                    }
                }
            }
        }
    }

    fun downloadCapture(cap: CaptureItem) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val saved = api.downloadToDeviceDownloads(cap.url, cap.filename, cap.mime)
                showToast("Downloaded to $saved")
            }.onFailure { showToast(it.message ?: "Download failed") }
        }
    }

    fun deleteCapture(cap: CaptureItem) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val folder = when (cap.kind) {
                    "screen_record" -> "Screen"
                    "audio_capture" -> "Voice"
                    "video_capture" -> "Videos"
                    "photo_capture" -> "Photos"
                    else -> ""
                }
                api.requestJson(
                    "DELETE",
                    "/api/captures/${Uri.encode(cap.transferId)}?filename=${Uri.encode(cap.filename)}&folder=${Uri.encode(folder)}"
                )
                _ui.update {
                    it.copy(
                        captures = it.captures.filterNot { c -> c.transferId == cap.transferId },
                        activeCapture = if (it.activeCapture?.transferId == cap.transferId) null else it.activeCapture
                    )
                }
                showToast("Deleted ${cap.filename}")
            }.onFailure { showToast(it.message ?: "Delete failed") }
        }
    }

    fun transcribeCapture(transferId: String, manualNote: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val body = if (!manualNote.isNullOrBlank()) JSONObject().put("transcript", manualNote) else JSONObject()
                val res = api.requestJson("POST", "/api/transfers/$transferId/transcribe", body)
                if (res.optBoolean("ok")) {
                    val txt = res.optString("transcript")
                    _ui.update { st ->
                        st.copy(
                            activeCapture = st.activeCapture?.let { if (it.transferId == transferId) it.copy(transcript = txt) else it },
                            captures = st.captures.map { if (it.transferId == transferId) it.copy(transcript = txt) else it }
                        )
                    }
                    showToast(if (manualNote != null) "Note saved" else "Transcribed (${res.optString("engine")})")
                } else {
                    showToast(res.optString("detail", "Transcription unavailable"))
                }
            }.onFailure { showToast(it.message ?: "Error") }
        }
    }

    // ---- Location & Geofences ----
    fun loadLocationHistory() {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("GET", "/api/devices/$devId/locations?limit=120")
                val arr = res.optJSONArray("locations") ?: JSONArray()
                val list = List(arr.length()) { JsonParsers.parseLocation(arr.getJSONObject(it)) }
                _ui.update { it.copy(locationHistory = list) }
                list.firstOrNull()?.let { reverseGeocode(it.lat, it.lon) }
            }
        }
    }

    fun reverseGeocode(lat: Double, lon: Double) {
        val key = "${"%.4f".format(lat)},${"%.4f".format(lon)}"
        if (key == lastGeoKey && _ui.value.reverseGeo != null) return
        lastGeoKey = key
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("GET", "/api/location/reverse?lat=$lat&lon=$lon")
                _ui.update {
                    it.copy(
                        reverseGeo = ReverseGeoInfo(
                            place = res.optString("place"),
                            suburb = res.optString("suburb"),
                            road = res.optString("road"),
                            district = res.optString("district"),
                            state = res.optString("state"),
                            country = res.optString("country"),
                            postcode = res.optString("postcode"),
                            displayName = res.optString("display_name")
                        )
                    )
                }
            }
        }
    }

    fun loadGeofences() {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("GET", "/api/geofences?device_id=$devId")
                val arr = res.optJSONArray("geofences") ?: JSONArray()
                val list = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    GeofenceZone(
                        id = o.optString("id"),
                        deviceId = o.optString("device_id"),
                        name = o.optString("name"),
                        lat = o.optDouble("lat"),
                        lon = o.optDouble("lon"),
                        radiusM = o.optDouble("radius_m", 250.0),
                        enabled = o.optInt("enabled", 1) == 1,
                        lastState = o.optString("last_state", "unknown")
                    )
                }
                _ui.update { it.copy(geofences = list) }
            }
        }
    }

    fun createGeofence(name: String, radiusM: Double) {
        val devId = _ui.value.selectedDevice?.id ?: return
        val pt = _ui.value.selectedDevice?.lastLocation ?: _ui.value.locationHistory.firstOrNull()
        if (pt == null) {
            showToast("Get a GPS fix first")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                api.requestJson(
                    "POST",
                    "/api/geofences",
                    JSONObject()
                        .put("device_id", devId)
                        .put("name", name.ifBlank { "Zone" })
                        .put("lat", pt.lat)
                        .put("lon", pt.lon)
                        .put("radius_m", radiusM.coerceIn(50.0, 50000.0))
                )
                loadGeofences()
                showToast("Geofence '$name' added")
            }.onFailure { showToast(it.message ?: "Failed") }
        }
    }

    fun deleteGeofence(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                api.requestJson("DELETE", "/api/geofences/$id")
                loadGeofences()
            }
        }
    }

    fun triggerLostMode() {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("POST", "/api/devices/$devId/lost-mode")
                showToast(res.optString("detail", "Lost Mode activated"))
            }.onFailure { showToast(it.message ?: "Lost mode failed") }
        }
    }

    // ---- Media, Files, Upload, Broadcast File ----
    fun uploadFileToPhone(uri: Uri, targetDir: String) {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            showToast("Uploading file to phone…")
            runCatching {
                val res = api.uploadUri(
                    "/api/devices/$devId/upload-to-device",
                    uri,
                    extraFields = mapOf("target_dir" to targetDir.ifBlank { "/storage/emulated/0/Download" })
                )
                showToast(if (res.optBoolean("ok")) "Uploaded to $targetDir" else "Upload dispatched")
                delay(800)
                sendCommand("list_files", mapOf("path" to _ui.value.currentFilePath))
            }.onFailure { showToast(it.message ?: "Upload failed") }
        }
    }

    fun broadcastFile(uri: Uri, targetSelectedOnly: Boolean) {
        val devId = _ui.value.selectedDevice?.id.orEmpty()
        viewModelScope.launch(Dispatchers.IO) {
            showToast("Pushing file to fleet…")
            runCatching {
                val fields = mutableMapOf("target_dir" to "/storage/emulated/0/Download")
                if (targetSelectedOnly && devId.isNotBlank()) fields["device_ids"] = devId
                val res = api.uploadUri("/api/devices/broadcast-file", uri, extraFields = fields)
                showToast("Sent ${res.optString("filename")} (${res.optInt("sent")}/${res.optInt("total")})")
            }.onFailure { showToast(it.message ?: "Push failed") }
        }
    }

    fun clearEditingFile() {
        _ui.update { it.copy(editingFilePath = null, editingFileContent = "") }
    }

    fun saveEditedFile(newContent: String) {
        val path = _ui.value.editingFilePath ?: return
        sendCommand("write_text_file", mapOf("path" to path, "content" to newContent))
        clearEditingFile()
    }

    // ---- SMS & Exports ----
    fun smsAction(action: String, ids: List<String> = emptyList()) {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val body = JSONObject().put("action", action).put("ids", JSONArray(ids))
                val res = api.requestJson("POST", "/api/devices/$devId/sms/action", body)
                showToast(res.optString("detail", "Done"))
                delay(700)
                sendCommand("list_messages", mapOf("limit" to 100))
            }.onFailure { showToast(it.message ?: "SMS action failed") }
        }
    }

    fun exportData(kind: String) {
        val devId = _ui.value.selectedDevice?.id ?: return
        val itemsArr = JSONArray()
        if (kind == "contacts") {
            _ui.value.contacts.forEach {
                itemsArr.put(JSONObject().put("name", it.name).put("number", it.number))
            }
        } else {
            _ui.value.smsList.forEach {
                itemsArr.put(
                    JSONObject()
                        .put("id", it.id)
                        .put("address", it.address)
                        .put("contact", it.contact)
                        .put("body", it.body)
                        .put("type", it.type)
                        .put("date", it.date)
                )
            }
        }
        if (itemsArr.length() == 0) {
            showToast("Load $kind first")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson(
                    "POST",
                    "/api/devices/$devId/export-data",
                    JSONObject().put("kind", kind).put("items", itemsArr)
                )
                showToast("Exported ${res.optInt("count")} $kind on PC → ${res.optString("saved_path")}")
            }.onFailure { showToast(it.message ?: "Export failed") }
        }
    }

    // ---- Permissions, Live Device Settings, APK, Audit ----
    fun pushPermissions(permission: String = "all", onlyMissing: Boolean = false) {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson(
                    "POST",
                    "/api/devices/$devId/permissions/push",
                    JSONObject().put("permission", permission).put("only_missing", onlyMissing)
                )
                val mode = res.optString("mode")
                showToast(if (mode == "adb") "Permissions granted via ADB!" else "Permission setup pushed to phone")
            }.onFailure { showToast(it.message ?: "Push failed") }
        }
    }

    fun loadAuditLogs() {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("GET", "/api/devices/$devId/logs?limit=50")
                val arr = res.optJSONArray("logs") ?: JSONArray()
                val logs = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    AuditLogEntry(
                        id = o.optLong("id"),
                        action = o.optString("action"),
                        payload = o.optString("payload"),
                        status = o.optString("status"),
                        createdAt = o.optLong("created_at")
                    )
                }
                _ui.update { it.copy(auditLogs = logs) }
            }
        }
    }

    fun loadLiveDeviceSettings() {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("GET", "/api/devices/$devId/system-settings")
                val s = res.optJSONObject("settings") ?: JSONObject()
                _ui.update {
                    it.copy(
                        liveDeviceSettings = LiveDeviceSettings(
                            source = res.optString("source", "telemetry"),
                            adbSerial = res.optString("adb_serial"),
                            note = res.optString("note"),
                            wifiOn = s.optBoolean("wifi_on", false),
                            bluetoothOn = s.optBoolean("bluetooth_on", false),
                            mobileData = s.optBoolean("mobile_data", false),
                            airplaneModeOn = s.optBoolean("airplane_mode_on", false),
                            gpsEnabled = s.optBoolean("gps_enabled", false),
                            developerEnabled = s.optBoolean("developer_enabled", false),
                            wirelessAdbEnabled = s.optBoolean("wireless_adb_enabled", false),
                            autoRotate = s.optBoolean("auto_rotate", false),
                            autoBrightness = s.optBoolean("auto_brightness", false),
                            autoTime = s.optBoolean("auto_time", false),
                            screenBrightness = s.optInt("screen_brightness", 128),
                            screenOffTimeout = s.optInt("screen_off_timeout", 60000),
                            fontScale = s.optDouble("font_scale", 1.0),
                            animatorDurationScale = s.optDouble("animator_duration_scale", 1.0),
                            buildId = s.optString("build_id")
                        )
                    )
                }
            }
        }
    }

    fun updateLiveDeviceSetting(key: String, value: Any) {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson(
                    "PUT",
                    "/api/devices/$devId/system-settings",
                    JSONObject().put("key", key).put("value", value)
                )
                showToast(res.optString("detail", "Updated $key"))
                loadLiveDeviceSettings()
            }.onFailure { showToast(it.message ?: "ADB required for $key") }
        }
    }

    fun openDeviceSettings(section: String) {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson(
                    "POST",
                    "/api/devices/$devId/open-settings",
                    JSONObject().put("section", section)
                )
                showToast(res.optString("detail", "Opened $section"))
            }.onFailure { showToast(it.message ?: "Failed") }
        }
    }

    fun installApk(uri: Uri) {
        val devId = _ui.value.selectedDevice?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            showToast("Uploading APK to target phone…")
            runCatching {
                val res = api.uploadUri("/api/devices/$devId/install-apk", uri, fallbackName = "app.apk")
                showToast(res.optString("detail", "APK dispatched (${res.optString("via")})"))
            }.onFailure { showToast(it.message ?: "APK install failed") }
        }
    }

    // ---- Wi-Fi LAN Scanner & ADB Wi-Fi ----
    fun scanLan() {
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(lanScanning = true) }
            runCatching {
                val res = api.requestJson("GET", "/api/network/lan-scan")
                val arr = res.optJSONArray("devices") ?: JSONArray()
                val list = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    val portsArr = o.optJSONArray("open_ports") ?: JSONArray()
                    val ports = List(portsArr.length()) { p -> portsArr.optInt(p) }
                    LanDevice(
                        ip = o.optString("ip"),
                        mac = o.optString("mac"),
                        hostname = o.optString("hostname"),
                        openPorts = ports,
                        role = o.optString("role"),
                        hasAdbPort = o.optBoolean("has_adb_port"),
                        hasWebUi = o.optBoolean("has_web_ui"),
                        adbConnected = o.optBoolean("adb_connected")
                    )
                }
                _ui.update { it.copy(lanDevices = list, lanSubnet = res.optString("subnet"), lanScanning = false) }
            }.onFailure { e ->
                _ui.update { it.copy(lanScanning = false) }
                showToast(e.message ?: "LAN scan failed")
            }
        }
    }

    fun pingLan(ip: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("POST", "/api/network/ping", JSONObject().put("ip", ip))
                showToast("$ip: ${res.optString("detail")}")
            }.onFailure { showToast(it.message ?: "Ping failed") }
        }
    }

    fun adbConnect(address: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("POST", "/api/network/adb-connect", JSONObject().put("address", address.trim()))
                showToast(res.optString("detail", "Done"))
                if (res.optBoolean("ok")) scanLan()
            }.onFailure { showToast(it.message ?: "ADB connect failed") }
        }
    }

    fun adbPair(address: String, code: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson(
                    "POST",
                    "/api/network/adb-pair",
                    JSONObject().put("address", address.trim()).put("code", code.trim())
                )
                showToast(res.optString("detail", "Done"))
            }.onFailure { showToast(it.message ?: "ADB pair failed") }
        }
    }

    // ---- Server Settings, Tunnel, Automations, Pair & Broadcast ----
    fun refreshTunnelStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val t = api.requestJson("GET", "/api/tunnel/status")
                val pub = t.optString("public_url")
                _ui.update { it.copy(tunnelReady = pub.isNotBlank(), tunnelPublicUrl = pub) }
            }
        }
    }

    fun loadSettingsAndAppInfo() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val s = api.requestJson("GET", "/api/settings")
                val t = s.optJSONObject("tunnel") ?: JSONObject()
                val srv = ServerSettings(
                    publicUrl = s.optString("public_url"),
                    effectiveUrl = s.optString("effective_url"),
                    cloudflareTunnelToken = s.optString("cloudflare_tunnel_token"),
                    autoTunnel = s.optBoolean("auto_tunnel", true),
                    locationIntervalSec = s.optInt("location_interval_sec", 10),
                    saveDir = s.optString("save_dir"),
                    saveSubdirByType = s.optBoolean("save_subdir_by_type", true),
                    localUrls = s.optJSONArray("local_urls").toStringList(),
                    tunnelRunning = t.optBoolean("running", false),
                    tunnelPublicUrl = t.optString("public_url"),
                    tunnelError = t.optString("error")
                )
                _ui.update { it.copy(serverSettings = srv) }
            }
            runCatching {
                val info = api.requestJson("GET", "/api/app/info")
                val clArr = info.optJSONArray("changelog") ?: JSONArray()
                val cl = List(clArr.length()) { i ->
                    val o = clArr.getJSONObject(i)
                    ChangelogRelease(
                        version = o.optString("version"),
                        date = o.optString("date"),
                        title = o.optString("title"),
                        items = o.optJSONArray("items").toStringList()
                    )
                }
                _ui.update {
                    it.copy(
                        appInfo = AppInfoData(
                            version = info.optString("version", "4.0.0"),
                            creator = info.optString("creator", "Pramod Kumar Kohli (Ronnie)"),
                            adbAvailable = info.optBoolean("adb_available", false),
                            changelog = cl,
                            logs = info.optJSONArray("logs").toStringList()
                        )
                    )
                }
            }
        }
    }

    fun saveServerSettings(publicUrl: String, tunnelToken: String, autoTunnel: Boolean, locIntervalSec: Int, saveDir: String, subdirs: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val body = JSONObject()
                    .put("public_url", publicUrl.trim())
                    .put("cloudflare_tunnel_token", tunnelToken.trim())
                    .put("auto_tunnel", autoTunnel)
                    .put("location_interval_sec", locIntervalSec.coerceIn(1, 3600))
                    .put("save_dir", saveDir.trim())
                    .put("save_subdir_by_type", subdirs)
                api.requestJson("PUT", "/api/settings", body)
                showToast("Server settings saved & applied")
                loadSettingsAndAppInfo()
                refreshTunnelStatus()
            }.onFailure { showToast(it.message ?: "Save failed") }
        }
    }

    fun restartTunnel() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                api.requestJson("POST", "/api/tunnel/restart")
                showToast("Restarting public tunnel…")
                delay(2000)
                refreshTunnelStatus()
                loadSettingsAndAppInfo()
            }.onFailure { showToast(it.message ?: "Tunnel restart failed") }
        }
    }

    fun loadAutomations() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("GET", "/api/automations")
                val arr = res.optJSONArray("automations") ?: JSONArray()
                val list = List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    AutomationRule(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        triggerType = o.optString("trigger_type"),
                        triggerValue = o.optString("trigger_value"),
                        actionType = o.optString("action_type"),
                        enabled = o.optInt("enabled", 1) == 1
                    )
                }
                _ui.update { it.copy(automations = list) }
            }
        }
    }

    fun createAutomation(name: String, triggerValue: String, actionType: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                api.requestJson(
                    "POST",
                    "/api/automations",
                    JSONObject()
                        .put("name", name.ifBlank { "Low Battery Alert" })
                        .put("trigger_type", "battery_below")
                        .put("trigger_value", triggerValue.ifBlank { "15" })
                        .put("action_type", actionType)
                )
                loadAutomations()
                showToast("Automation rule added")
            }.onFailure { showToast(it.message ?: "Failed") }
        }
    }

    fun toggleAutomation(id: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                api.requestJson("PUT", "/api/automations/$id", JSONObject().put("enabled", if (enabled) 1 else 0))
                loadAutomations()
            }
        }
    }

    fun deleteAutomation(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                api.requestJson("DELETE", "/api/automations/$id")
                loadAutomations()
            }
        }
    }

    fun createAgentPairing(label: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val res = api.requestJson("POST", "/api/pairing/create", JSONObject().put("device_label", label.trim()))
                _ui.update {
                    it.copy(
                        pairingResult = PairingResult(
                            code = res.optString("code"),
                            serverUrl = res.optString("server_url"),
                            qrPayload = res.optString("qr_payload"),
                            qrBase64 = res.optString("qr_base64"),
                            expiresAt = res.optLong("expires_at")
                        )
                    )
                }
            }.onFailure { showToast(it.message ?: "Could not generate pairing code") }
        }
    }

    fun broadcastCommand(command: String, targetDeviceIds: List<String>? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val body = JSONObject().put("command", command).put("params", JSONObject())
                if (!targetDeviceIds.isNullOrEmpty()) {
                    body.put("device_ids", JSONArray(targetDeviceIds))
                }
                val res = api.requestJson("POST", "/api/devices/broadcast", body)
                showToast("Broadcast '$command' sent to ${res.optInt("targets")} device(s)")
            }.onFailure { showToast(it.message ?: "Broadcast failed") }
        }
    }

    private fun normalizeUrl(raw: String): String {
        val t = raw.trim().trimEnd('/')
        if (t.isBlank()) return ""
        return if (t.startsWith("http://") || t.startsWith("https://")) t else "http://$t"
    }

    private fun decodeBase64Bitmap(b64: String): Bitmap? {
        if (b64.isBlank()) return null
        return runCatching {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    // ---- Live Walkie-Talkie (Ten-Ten style PTT) ----
    fun setPttLoud(loud: Boolean) {
        _ui.update { it.copy(pttLoud = loud) }
    }

    fun setPttBroadcastAll(all: Boolean) {
        _ui.update { it.copy(pttBroadcastAll = all) }
    }

    fun startPttTalk() {
        val st = _ui.value
        val targetId = if (st.pttBroadcastAll) "all" else (st.selectedDevice?.id ?: "")
        if (targetId.isBlank()) {
            showToast("Select a device or enable Broadcast to All")
            return
        }
        val ok = walkieTalkie.startTalking(
            targetDeviceId = targetId,
            broadcastAll = st.pttBroadcastAll,
            loud = st.pttLoud,
            fromName = st.userName.ifBlank { "Argo Admin" }
        )
        if (ok) {
            _ui.update { it.copy(pttTalking = true) }
        } else {
            showToast("Could not start Walkie-Talkie (check mic & connection)")
        }
    }

    fun stopPttTalk() {
        walkieTalkie.stopTalking()
        _ui.update { it.copy(pttTalking = false, pttLocked = false, pttLevel = 0f) }
    }

    fun togglePttHandsFree() {
        val st = _ui.value
        if (st.pttTalking && st.pttLocked) {
            stopPttTalk()
        } else {
            _ui.update { it.copy(pttLocked = true) }
            if (!st.pttTalking) startPttTalk()
        }
    }

    override fun onCleared() {
        reconnectJob?.cancel()
        telemetryPollJob?.cancel()
        walkieTalkie.release()
        api.disconnectWebSocket()
        super.onCleared()
    }
}
