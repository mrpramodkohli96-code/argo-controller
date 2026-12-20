package com.fleet.controller

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.fleet.controller.control.DeviceController
import com.fleet.controller.data.AgentPrefs
import com.fleet.controller.service.AgentDeviceAdminReceiver
import com.fleet.controller.service.AgentService
import com.fleet.controller.service.ScreenCaptureService
import com.fleet.controller.service.WatchdogJobService
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_PROMPT_SCREEN_CAPTURE = "prompt_screen_capture"
    }

    private lateinit var prefs: AgentPrefs
    private lateinit var controller: DeviceController
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private var useLoginMode = true

    private lateinit var statusBanner: TextView
    private lateinit var pairErrorText: TextView
    private lateinit var serverUrlInput: EditText
    private lateinit var deviceNameInput: EditText
    private lateinit var emailInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var loginGroup: LinearLayout
    private lateinit var codeGroup: LinearLayout
    private lateinit var permContainer: LinearLayout
    private lateinit var pairedCard: LinearLayout
    private lateinit var pairCard: LinearLayout
    private lateinit var pairedInfoText: TextView
    private lateinit var pairedServerInput: EditText

    private val qrLauncher = registerForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@registerForActivityResult
        handleScannedPayload(raw)
    }

    private val runtimePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            bgLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
        refreshUi()
    }

    private val bgLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshUi()
    }

    private val adminLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshUi()
    }

    private val screenCapLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            ScreenCaptureService.cachedResultCode = result.resultCode
            ScreenCaptureService.cachedResultData = result.data
            val svcIntent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }
            Toast.makeText(this, "Screen stream permission granted", Toast.LENGTH_SHORT).show()
        }
        refreshUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AgentPrefs(this)
        controller = DeviceController(this)
        buildUi()
        if (prefs.isPaired) {
            WatchdogJobService.schedule(this)
            AgentService.start(this)
        }
        handleExtraPrompt(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleExtraPrompt(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun handleExtraPrompt(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_PROMPT_SCREEN_CAPTURE, false) == true) {
            requestScreenCapture()
        }
    }

    private fun launchQrScanner() {
        val opts = ScanOptions().apply {
            setPrompt("Scan the QR code in Argo PC Controller")
            setBeepEnabled(false)
            setOrientationLocked(true)
        }
        qrLauncher.launch(opts)
    }

    private fun handleScannedPayload(raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull()
        if (json == null) {
            if (raw.startsWith("http://") || raw.startsWith("https://")) {
                serverUrlInput.setText(raw.trim())
                if (prefs.isPaired) {
                    prefs.serverUrl = raw.trim()
                    pairedServerInput.setText(prefs.serverUrl)
                    AgentService.stop(this)
                    AgentService.start(this)
                }
            } else {
                showPairError("Unrecognized QR code")
            }
            return
        }

        val url = json.optString("server_url").trim()
        val code = json.optString("code").trim()
        val email = json.optString("email").trim()

        if (url.isNotBlank()) {
            serverUrlInput.setText(url)
            if (prefs.isPaired && code.isBlank()) {
                prefs.serverUrl = url
                pairedServerInput.setText(url)
                AgentService.stop(this)
                AgentService.start(this)
                Toast.makeText(this, "Server URL updated & reconnecting", Toast.LENGTH_SHORT).show()
                refreshUi()
                return
            }
        }
        if (email.isNotBlank()) emailInput.setText(email)
        if (code.isNotBlank()) {
            useLoginMode = false
            updatePairModeVisibility()
            codeInput.setText(code)
            if (url.isNotBlank()) {
                performPairing()
            }
        }
    }

    private fun buildUi() {
        val rootScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F4F2EC"))
            clipToPadding = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(32))
        }
        rootScroll.addView(root)
        ViewCompat.setOnApplyWindowInsetsListener(rootScroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logoBadge = TextView(this).apply {
            text = "A"
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FAF8F4"))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#252420"))
            }
        }
        val brandTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        val title = TextView(this).apply {
            text = "Argo"
            textSize = 26f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#252420"))
        }
        val subtitle = TextView(this).apply {
            text = "Warm Clay Minimal • Wi-Fi & 4G/5G"
            textSize = 13f
            setTextColor(Color.parseColor("#8A867C"))
        }
        brandTexts.addView(title)
        brandTexts.addView(subtitle)
        brandRow.addView(logoBadge, LinearLayout.LayoutParams(dp(54), dp(54)))
        brandRow.addView(brandTexts)
        statusBanner = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#5C5951"))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(16), dp(11), dp(16), dp(11))
            background = pillBg("#E8E4DB", "#DDD8CD", 99)
        }
        root.addView(brandRow, lpBottom(14))
        root.addView(statusBanner, lpBottom(16))

        // Pairing Card
        pairCard = makeCard().apply {
            addView(sectionHeader("1. Pair With PC (Any Internet)"))
            addView(makeButton("Scan QR Code From PC", "#252420") { launchQrScanner() }, lpBottom(10))

            serverUrlInput = makeInput("Public URL (https://...trycloudflare.com)", InputType.TYPE_TEXT_VARIATION_URI).apply {
                if (prefs.serverUrl.isNotBlank()) setText(prefs.serverUrl)
            }
            deviceNameInput = makeInput("Device Name", InputType.TYPE_CLASS_TEXT).apply {
                setText(prefs.deviceName.ifBlank { "${Build.MANUFACTURER} ${Build.MODEL}" })
            }
            addView(serverUrlInput, lpBottom(8))
            addView(deviceNameInput, lpBottom(10))

            val modeRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val btnLoginMode = makeButton("Login Pair", "#252420") {
                useLoginMode = true
                updatePairModeVisibility()
            }
            val btnCodeMode = makeButton("6-Digit Code", "#8A867C") {
                useLoginMode = false
                updatePairModeVisibility()
            }
            modeRow.addView(btnLoginMode, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            modeRow.addView(btnCodeMode, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(modeRow, lpBottom(10))

            loginGroup = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            emailInput = makeInput("Argo Account Email", InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
            passwordInput = makeInput("Account Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            loginGroup.addView(emailInput, lpBottom(8))
            loginGroup.addView(passwordInput, lpBottom(10))
            addView(loginGroup)

            codeGroup = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }
            codeInput = makeInput("6-Digit Pairing Code", InputType.TYPE_CLASS_NUMBER)
            codeGroup.addView(codeInput, lpBottom(10))
            addView(codeGroup)

            pairErrorText = TextView(this@MainActivity).apply {
                visibility = View.GONE
                textSize = 12f
                setTextColor(Color.parseColor("#8C3125"))
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = cardBg("#F1E3E0", "#DFBEB7")
            }
            addView(pairErrorText, lpBottom(10))

            addView(makeButton("Pair & Start Agent", "#D46B43") { performPairing() })
        }
        root.addView(pairCard, lpBottom(14))

        // Paired Card
        pairedCard = makeCard().apply {
            addView(sectionHeader("Paired Connection"))
            pairedInfoText = TextView(this@MainActivity).apply {
                textSize = 13f
                setTextColor(Color.parseColor("#5C5951"))
            }
            addView(pairedInfoText, lpBottom(8))
            pairedServerInput = makeInput("Server URL", InputType.TYPE_TEXT_VARIATION_URI)
            addView(pairedServerInput, lpBottom(8))
            val urlRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            urlRow.addView(makeButton("Update URL", "#252420") {
                val u = pairedServerInput.text.toString().trim().trimEnd('/')
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    prefs.serverUrl = u
                    AgentService.stop(this@MainActivity)
                    AgentService.start(this@MainActivity)
                    Toast.makeText(this@MainActivity, "Reconnecting...", Toast.LENGTH_SHORT).show()
                    refreshUi()
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            urlRow.addView(makeButton("Scan New QR", "#5C5951") { launchQrScanner() },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(urlRow, lpBottom(8))

            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(makeButton("Reconnect Service", "#252420") {
                AgentService.start(this@MainActivity)
                refreshUi()
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            row.addView(makeButton("Unpair Device", "#B84A3C") {
                AgentService.stop(this@MainActivity)
                prefs.clearPairing()
                refreshUi()
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(row, lpBottom(10))

            val pttBtn = Button(this@MainActivity).apply {
                text = "Hold to Talk (Walkie-Talkie Reply)"
                isAllCaps = false
                setTextColor(Color.parseColor("#FAF8F4"))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(Color.parseColor("#D46B43"))
                }
                setOnTouchListener { v, event ->
                    when (event.action) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            val ok = AgentService.startReplyTalk()
                            if (ok) {
                                text = "TALKING LIVE — Release to Stop"
                                (background as? GradientDrawable)?.setColor(Color.parseColor("#C43E32"))
                            } else {
                                Toast.makeText(this@MainActivity, "Grant Microphone permission & reconnect", Toast.LENGTH_SHORT).show()
                            }
                            true
                        }
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                            AgentService.stopReplyTalk()
                            text = "Hold to Talk (Walkie-Talkie Reply)"
                            (background as? GradientDrawable)?.setColor(Color.parseColor("#D46B43"))
                            v.performClick()
                            true
                        }
                        else -> false
                    }
                }
            }
            addView(pttBtn)
        }
        root.addView(pairedCard, lpBottom(14))

        // One-Time Permissions Wizard Card
        val permCard = makeCard().apply {
            addView(sectionHeader("2. One-Time Permissions Setup"))
            val note = TextView(this@MainActivity).apply {
                text = "Grant each permission once so Argo works seamlessly over Wi-Fi and 4G/5G."
                textSize = 12.5f
                setTextColor(Color.parseColor("#8A867C"))
            }
            addView(note, lpBottom(10))
            addView(makeButton("Grant Runtime Permissions (GPS, Phone, Alerts)", "#252420") {
                requestRuntimePermissions()
            }, lpBottom(10))
            permContainer = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            addView(permContainer)
        }
        root.addView(permCard, lpBottom(16))
        val credit = TextView(this).apply {
            text = "Argo v3.4.0 • Created by Pramod Kumar Kohli (Ronnie)"
            textSize = 11.5f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#8A867C"))
        }
        root.addView(credit)

        setContentView(rootScroll)
    }

    private fun showPairError(msg: String) {
        pairErrorText.text = msg
        pairErrorText.visibility = View.VISIBLE
    }

    private fun clearPairError() {
        pairErrorText.visibility = View.GONE
    }

    private fun updatePairModeVisibility() {
        loginGroup.visibility = if (useLoginMode) View.VISIBLE else View.GONE
        codeGroup.visibility = if (useLoginMode) View.GONE else View.VISIBLE
    }

    private fun performPairing() {
        clearPairError()
        val rawUrl = serverUrlInput.text.toString().trim().trimEnd('/')
        val devName = deviceNameInput.text.toString().trim().ifBlank { Build.MODEL }
        if (!rawUrl.startsWith("http://") && !rawUrl.startsWith("https://")) {
            showPairError("Enter the https:// Public URL from the PC app (or scan the QR code).")
            return
        }

        val endpoint: String
        val bodyJson = JSONObject().apply {
            put("device_name", devName)
            put("model", Build.MODEL)
            put("manufacturer", Build.MANUFACTURER)
            put("android_version", Build.VERSION.RELEASE)
            if (prefs.deviceId.isNotBlank()) put("device_id", prefs.deviceId)
        }

        if (useLoginMode) {
            val email = emailInput.text.toString().trim()
            val pass = passwordInput.text.toString()
            if (email.isBlank() || pass.isBlank()) {
                showPairError("Enter your Argo account email and password.")
                return
            }
            endpoint = "$rawUrl/api/device/login-pair"
            bodyJson.put("email", email)
            bodyJson.put("password", pass)
        } else {
            val code = codeInput.text.toString().trim()
            if (code.length < 4) {
                showPairError("Enter the 6-digit pairing code shown on your PC.")
                return
            }
            endpoint = "$rawUrl/api/pairing/redeem"
            bodyJson.put("code", code)
        }

        Thread {
            try {
                val req = Request.Builder()
                    .url(endpoint)
                    .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                http.newCall(req).execute().use { resp ->
                    val respText = resp.body?.string().orEmpty()
                    val json = runCatching { JSONObject(respText) }.getOrNull()
                    if (!resp.isSuccessful || json == null) {
                        val err = json?.optString("detail") ?: "HTTP ${resp.code}"
                        runOnUiThread { showPairError("Pair failed: $err") }
                        return@use
                    }
                    prefs.serverUrl = rawUrl
                    prefs.deviceId = json.getString("device_id")
                    prefs.deviceToken = json.getString("device_token")
                    prefs.deviceName = json.optString("device_name", devName)
                    prefs.ownerEmail = json.optString("owner_email", "")
                    prefs.discoverySecret = json.optString("discovery_secret", "")
                    val localsArr = json.optJSONArray("local_urls")
                    if (localsArr != null) {
                        val list = (0 until localsArr.length()).mapNotNull { localsArr.optString(it).takeIf { s -> s.isNotBlank() } }
                        prefs.localUrlsCsv = list.joinToString(",")
                    }
                    runOnUiThread {
                        clearPairError()
                        WatchdogJobService.schedule(this)
                        AgentService.start(this)
                        Toast.makeText(this, "Paired & connected!", Toast.LENGTH_SHORT).show()
                        refreshUi()
                    }
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    showPairError("Cannot reach server ($rawUrl): ${t.message}")
                }
            }
        }.start()
    }

    private fun requestRuntimePermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_CONTACTS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            perms.add(Manifest.permission.ANSWER_PHONE_CALLS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
            perms.add(Manifest.permission.READ_MEDIA_IMAGES)
            perms.add(Manifest.permission.READ_MEDIA_VIDEO)
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        runtimePermLauncher.launch(perms.toTypedArray())
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }
    }

    private fun requestDeviceAdmin() {
        val comp = ComponentName(this, AgentDeviceAdminReceiver::class.java)
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, comp)
            putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, getString(R.string.device_admin_description))
        }
        adminLauncher.launch(intent)
    }

    private fun requestScreenCapture() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCapLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun refreshUi() {
        val state = AgentService.connectionState
        val isOnline = state.contains("Connected", ignoreCase = true) && !state.contains("Disconnected", ignoreCase = true)
        val dotColor = if (isOnline) "#D46B43" else "#8A867C"
        val bannerText = "● Agent Status: $state"
        statusBanner.text = SpannableString(bannerText).apply {
            setSpan(ForegroundColorSpan(Color.parseColor(dotColor)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        pairCard.visibility = if (prefs.isPaired) View.GONE else View.VISIBLE
        pairedCard.visibility = if (prefs.isPaired) View.VISIBLE else View.GONE
        if (prefs.isPaired) {
            pairedInfoText.text = "Account: ${prefs.ownerEmail}\nDevice: ${prefs.deviceName}"
            if (pairedServerInput.text.isNullOrBlank()) {
                pairedServerInput.setText(prefs.serverUrl)
            }
        }

        val caps = controller.collectCapabilities()
        permContainer.removeAllViews()
        addPermRow("Location & Background GPS", caps.optBoolean("location")) { requestRuntimePermissions() }
        addPermRow("Battery Optimization Exempt", caps.optBoolean("battery_exempt")) { requestBatteryExemption() }
        addPermRow("Accessibility (Full Remote Control)", caps.optBoolean("accessibility")) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        addPermRow("Device Admin (Lock & Policies)", caps.optBoolean("device_admin")) { requestDeviceAdmin() }
        addPermRow("Notification Access", caps.optBoolean("notifications")) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        addPermRow("SMS, Contacts, Camera & Media", caps.optBoolean("sms") && caps.optBoolean("media") && caps.optBoolean("camera")) {
            requestRuntimePermissions()
        }
        addPermRow("All Files Access (Share / Edit / Delete)", caps.optBoolean("all_files")) {
            requestAllFilesAccess()
        }
        addPermRow("OEM Autostart & Battery No Restrictions", false, btnText = "Open") {
            openOemAutostartSettings()
        }
        addPermRow("Screen Capture Stream", ScreenCaptureService.isRunning || ScreenCaptureService.hasToken()) {
            requestScreenCapture()
        }
    }

    private fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            runCatching { startActivity(intent) }.onFailure {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            requestRuntimePermissions()
        }
    }

    private fun openOemAutostartSettings() {
        val candidates = listOf(
            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
            Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")),
            Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")),
            Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity")),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = runCatching { startActivity(intent); true }.getOrDefault(false)
            if (ok) return
        }
    }

    private fun addPermRow(label: String, granted: Boolean, btnText: String? = null, onClick: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = pillBg(if (granted) "#E7ECE4" else "#FAF8F4", if (granted) "#CBD5C6" else "#DDD8CD", 18)
        }
        val tv = TextView(this).apply {
            text = if (granted) "● $label" else "○ $label"
            setTextColor(if (granted) Color.parseColor("#3D573E") else Color.parseColor("#252420"))
            textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val btn = Button(this).apply {
            text = btnText ?: if (granted) "OK" else "Enable"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.parseColor("#FAF8F4"))
            background = pillBg(if (granted) "#5E7D5F" else "#D46B43", "#00000000", 99)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener { onClick() }
        }
        row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(btn)
        permContainer.addView(row, lpBottom(8))
    }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = pillBg("#EFECE5", "#DDD8CD", 24)
        elevation = dp(1).toFloat()
    }

    private fun sectionHeader(textStr: String): TextView = TextView(this).apply {
        text = textStr
        textSize = 16.5f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#252420"))
        setPadding(0, 0, 0, dp(8))
    }

    private fun makeInput(hintStr: String, type: Int): EditText = EditText(this).apply {
        hint = hintStr
        inputType = type
        setHintTextColor(Color.parseColor("#8A867C"))
        setTextColor(Color.parseColor("#252420"))
        setPadding(dp(14), dp(11), dp(14), dp(11))
        background = pillBg("#FAF8F4", "#DDD8CD", 16)
    }

    private fun makeButton(label: String, hexBg: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(Color.parseColor("#FAF8F4"))
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        background = pillBg(hexBg, "#00000000", 99)
        setPadding(dp(14), dp(11), dp(14), dp(11))
        setOnClickListener { onClick() }
    }

    private fun pillBg(fillHex: String, strokeHex: String, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(Color.parseColor(fillHex))
        setStroke(dp(1), Color.parseColor(strokeHex))
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun cardBg(fillHex: String, strokeHex: String): GradientDrawable = pillBg(fillHex, strokeHex, 18)

    private fun lpBottom(bottomDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(bottomDp)
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
