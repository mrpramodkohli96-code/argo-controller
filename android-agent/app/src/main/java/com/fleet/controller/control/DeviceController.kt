package com.fleet.controller.control

import android.Manifest
import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.util.Base64
import android.util.Size
import androidx.core.content.ContextCompat
import com.fleet.controller.data.AgentPrefs
import com.fleet.controller.data.TsnetBridge
import com.fleet.controller.service.AgentDeviceAdminReceiver
import com.fleet.controller.service.AgentNotificationService
import com.fleet.controller.service.RemoteAccessibilityService
import com.fleet.controller.service.ScreenCaptureService
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

class DeviceController(private val context: Context) {

    private var activeRingtone: Ringtone? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    fun isAccessibilityEnabledInSettings(): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.contains("${context.packageName}/${RemoteAccessibilityService::class.java.name}") ||
            enabled.contains("${context.packageName}/.service.RemoteAccessibilityService")
    }

    fun ensureAccessibilityIfPermitted() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        runCatching {
            val comp = "${context.packageName}/${RemoteAccessibilityService::class.java.name}"
            val current = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val list = current.split(":").filter { it.isNotBlank() }.toMutableList()
            if (!list.contains(comp)) {
                list.add(comp)
                Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.joinToString(":"))
                Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            }
            val nComp = "${context.packageName}/${AgentNotificationService::class.java.name}"
            val nCurr = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            val nList = nCurr.split(":").filter { it.isNotBlank() }.toMutableList()
            if (!nList.contains(nComp)) {
                nList.add(nComp)
                Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", nList.joinToString(":"))
            }
        }
    }

    fun collectTelemetry(): JSONObject {
        val batIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val (netType, netDetail) = readNetworkState()
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val ringerMode = when (audio.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "Silent"
            AudioManager.RINGER_MODE_VIBRATE -> "Vibrate"
            else -> "Normal"
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val healthCode = batIntent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
            ?: BatteryManager.BATTERY_HEALTH_UNKNOWN
        val batteryHealth = when (healthCode) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheat"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Dead"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Over Voltage"
            BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "Failure"
            else -> "Unknown"
        }
        val batTempC = (batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val batVoltageMv = batIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val pluggedCode = batIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val chargeType = when (pluggedCode) {
            BatteryManager.BATTERY_PLUGGED_AC -> "AC Fast"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
            else -> if (charging) "Charging" else "Battery"
        }

        // Storage & RAM
        val stat = runCatching { android.os.StatFs(Environment.getDataDirectory().path) }.getOrNull()
        val storageTotalGb = stat?.let { (it.totalBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)) } ?: 0.0
        val storageFreeGb = stat?.let { (it.availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)) } ?: 0.0
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val memInfo = android.app.ActivityManager.MemoryInfo()
        runCatching { am.getMemoryInfo(memInfo) }
        val ramTotalGb = memInfo.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val ramFreeGb = memInfo.availMem.toDouble() / (1024.0 * 1024.0 * 1024.0)

        // SIM / Carrier info
        val tm = runCatching { context.getSystemService(Context.TELEPHONY_SERVICE) as android.telephony.TelephonyManager }.getOrNull()
        val sims = JSONArray()
        var primaryCarrier = runCatching { tm?.networkOperatorName.orEmpty().trim() }.getOrDefault("")
        if (primaryCarrier.isBlank()) {
            primaryCarrier = runCatching { tm?.simOperatorName.orEmpty().trim() }.getOrDefault("")
        }
        val canPhoneState = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        if (canPhoneState && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            runCatching {
                val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as android.telephony.SubscriptionManager
                val list = sm.activeSubscriptionInfoList.orEmpty()
                for (sub in list) {
                    val carrier = sub.carrierName?.toString().orEmpty().ifBlank { sub.displayName?.toString().orEmpty() }
                    sims.put(JSONObject().apply {
                        put("slot", sub.simSlotIndex + 1)
                        put("carrier", carrier)
                        put("country", sub.countryIso?.uppercase().orEmpty())
                        put("display", sub.displayName?.toString().orEmpty())
                    })
                    if (primaryCarrier.isBlank() && carrier.isNotBlank()) primaryCarrier = carrier
                }
            }
        }

        // System toggle states
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        val gpsEnabled = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm.isLocationEnabled
            else lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)
        }.getOrDefault(false)
        val devEnabled = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        }.getOrDefault(false)
        val wirelessAdb = runCatching {
            Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
        }.getOrDefault(false)
        val secPatch = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Build.VERSION.SECURITY_PATCH else ""
        val wifiIp = runCatching {
            val ifaces = java.net.NetworkInterface.getNetworkInterfaces()
            var found = ""
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is java.net.Inet4Address) {
                        val ip = addr.hostAddress.orEmpty()
                        if (iface.name.startsWith("wlan") || found.isBlank()) found = ip
                    }
                }
            }
            found
        }.getOrDefault("")
        val dm = context.resources.displayMetrics
        val displayObj = runCatching {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
            @Suppress("DEPRECATION")
            val disp = wm.defaultDisplay
            val real = android.graphics.Point()
            @Suppress("DEPRECATION")
            disp.getRealSize(real)
            Triple("${real.x}×${real.y}", disp.refreshRate.toInt(), dm.densityDpi)
        }.getOrDefault(Triple("${dm.widthPixels}×${dm.heightPixels}", 60, dm.densityDpi))
        val batTech = batIntent?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY).orEmpty()
        val cpuAbi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()

        return JSONObject().apply {
            put("battery", batteryPct)
            put("battery_health", batteryHealth)
            put("battery_temp_c", batTempC)
            put("battery_voltage_mv", batVoltageMv)
            put("battery_tech", batTech)
            put("charge_type", chargeType)
            put("charging", charging)
            put("network_type", netType)
            put("network_detail", netDetail)
            put("wifi_ip", wifiIp)
            put("carrier", primaryCarrier.ifBlank { "No SIM / Wi-Fi" })
            put("sims", sims)
            put("storage_total_gb", Math.round(storageTotalGb * 10.0) / 10.0)
            put("storage_free_gb", Math.round(storageFreeGb * 10.0) / 10.0)
            put("ram_total_gb", Math.round(ramTotalGb * 10.0) / 10.0)
            put("ram_free_gb", Math.round(ramFreeGb * 10.0) / 10.0)
            put("screen_resolution", displayObj.first)
            put("refresh_rate_hz", displayObj.second)
            put("screen_dpi", displayObj.third)
            put("cpu_abi", cpuAbi)
            put("hardware", Build.HARDWARE)
            put("build_id", Build.ID)
            put("build_display", Build.DISPLAY)
            put("device_codename", Build.DEVICE)
            put("ringer_mode", ringerMode)
            val callStateStr = runCatching {
                when (audio.mode) {
                    AudioManager.MODE_RINGTONE -> "Ringing"
                    AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION -> "In Call"
                    else -> "Idle"
                }
            }.getOrDefault("Idle")
            put("call_state", callStateStr)
            put("speaker_on", runCatching { audio.isSpeakerphoneOn }.getOrDefault(false))
            put("mic_muted", runCatching { audio.isMicrophoneMute }.getOrDefault(false))
            put("screen_on", pm.isInteractive)
            put("gps_enabled", gpsEnabled)
            put("developer_enabled", devEnabled)
            put("wireless_adb_enabled", wirelessAdb)
            put("uptime_sec", android.os.SystemClock.elapsedRealtime() / 1000L)
            put("sdk_int", Build.VERSION.SDK_INT)
            put("security_patch", secPatch)
            put("model", Build.MODEL)
            put("manufacturer", Build.MANUFACTURER)
            put("android_version", Build.VERSION.RELEASE)
        }
    }

    fun collectCapabilities(): JSONObject {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminComp = ComponentName(context, AgentDeviceAdminReceiver::class.java)
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasBg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val notifEnabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        )?.contains(context.packageName) == true

        val hasSms = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        val hasMedia = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        val hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        val gpsEnabled = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm.isLocationEnabled
            else lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
        }.getOrDefault(false)
        val agentPrefs = com.fleet.controller.data.AgentPrefs(context)

        return JSONObject().apply {
            put("location", hasFine && hasBg)
            put("gps_enabled", gpsEnabled)
            put("location_tracking", agentPrefs.locationTrackingEnabled)
            put("location_interval_sec", (agentPrefs.locationIntervalMs / 1000L).toInt().coerceIn(1, 3600))
            put("accessibility", RemoteAccessibilityService.instance != null || isAccessibilityEnabledInSettings())
            put("device_admin", dpm.isAdminActive(adminComp))
            put("device_owner", dpm.isDeviceOwnerApp(context.packageName))
            put("battery_exempt", pm.isIgnoringBatteryOptimizations(context.packageName))
            put("notifications", notifEnabled || AgentNotificationService.instance != null)
            put("sms", hasSms)
            put("media", hasMedia)
            put("all_files", hasAllFiles)
            put("camera", hasCamera)
            put("screen_active", ScreenCaptureService.isRunning)
        }
    }

    private fun readNetworkState(): Pair<String, String> {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return "Offline" to "No connection"
        val caps = cm.getNetworkCapabilities(network) ?: return "Offline" to "No capabilities"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi" to "Wi-Fi Connected"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                val carrier = tm?.networkOperatorName?.takeIf { it.isNotBlank() } ?: "Mobile Data"
                "Mobile Internet" to carrier
            }
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet" to "Wired"
            else -> "Online" to "Other"
        }
    }

    fun ringAlarm(): String {
        stopAlarm()
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)

        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val ringtone = RingtoneManager.getRingtone(context, uri)
        ringtone.audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        ringtone.play()
        activeRingtone = ringtone
        vibrate(1200)
        return "Alarm ringing"
    }

    fun stopAlarm(): String {
        activeRingtone?.stop()
        activeRingtone = null
        return "Alarm stopped"
    }

    fun vibrate(durationMs: Long = 500L): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            val vib = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            vib.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
        }
        return "Vibrated"
    }

    fun setTorch(enabled: Boolean): String {
        val camMgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        for (id in camMgr.cameraIdList) {
            val chars = camMgr.getCameraCharacteristics(id)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val lens = chars.get(CameraCharacteristics.LENS_FACING)
            if (hasFlash && lens == CameraCharacteristics.LENS_FACING_BACK) {
                camMgr.setTorchMode(id, enabled)
                return if (enabled) "Flashlight ON" else "Flashlight OFF"
            }
        }
        throw IllegalStateException("No back flashlight found")
    }

    fun setVolume(streamName: String, percent: Int): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = when (streamName.lowercase()) {
            "ring" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            else -> AudioManager.STREAM_MUSIC
        }
        val max = audio.getStreamMaxVolume(stream)
        val target = ((percent.coerceIn(0, 100) / 100f) * max).toInt()
        audio.setStreamVolume(stream, target, 0)
        return "Volume set to $percent%"
    }

    fun setClipboard(text: String): String {
        mainHandler.post {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("FleetPulse", text))
        }
        return "Clipboard updated"
    }

    fun getClipboard(): String {
        var result = ""
        val lock = Object()
        mainHandler.post {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            result = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: ""
            synchronized(lock) { lock.notifyAll() }
        }
        synchronized(lock) {
            runCatching { lock.wait(800) }
        }
        return result
    }

    @SuppressLint("QueryPermissionsNeeded")
    fun listInstalledApps(): JSONArray {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolved = pm.queryIntentActivities(intent, 0)
        val arr = JSONArray()
        val seen = HashSet<String>()
        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (!seen.add(pkg)) continue
            val label = ri.loadLabel(pm)?.toString() ?: pkg
            val iconB64 = runCatching {
                val drawable = ri.loadIcon(pm)
                val size = 48
                val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bmp)
                drawable.setBounds(0, 0, size, size)
                drawable.draw(canvas)
                val out = java.io.ByteArrayOutputStream()
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 85, out)
                bmp.recycle()
                Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            }.getOrDefault("")
            arr.put(JSONObject().apply {
                put("package", pkg)
                put("label", label)
                if (iconB64.isNotEmpty()) put("icon", iconB64)
            })
        }
        return arr
    }

    fun launchApp(packageName: String): String {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: throw IllegalArgumentException("App not launchable: $packageName")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        context.startActivity(intent)
        return "Launched $packageName"
    }

    fun dialNumber(number: String): String {
        val cleaned = number.trim().replace(" ", "")
        val hasCall = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val action = if (hasCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:${Uri.encode(cleaned)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return if (hasCall) "Calling $cleaned" else "Opened dialer for $cleaned"
    }

    @SuppressLint("MissingPermission")
    fun endCall(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val canAnswer = ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
            if (canAnswer) {
                val tm = context.getSystemService(Context.TELECOM_SERVICE) as android.telecom.TelecomManager
                @Suppress("DEPRECATION")
                val ended = runCatching { tm.endCall() }.getOrDefault(false)
                if (ended) return "Call ended"
            }
        }
        // Fallback: try clicking Hangup / End Call button via Accessibility
        val acc = RemoteAccessibilityService.instance
        if (acc != null) {
            val tree = acc.dumpUiTree()
            for (i in 0 until tree.length()) {
                val n = tree.getJSONObject(i)
                val label = "${n.optString("text")} ${n.optString("desc")} ${n.optString("view_id")}".lowercase()
                if (label.contains("end call") || label.contains("hang up") || label.contains("decline") || label.contains("reject")) {
                    acc.tap(n.optDouble("nx", 0.5), n.optDouble("ny", 0.85))
                    return "Tapped End Call"
                }
            }
        }
        throw IllegalStateException("Grant ANSWER_PHONE_CALLS or connect ADB to end call")
    }

    @SuppressLint("MissingPermission")
    fun answerCall(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val canAnswer = ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
            if (canAnswer) {
                val tm = context.getSystemService(Context.TELECOM_SERVICE) as android.telecom.TelecomManager
                @Suppress("DEPRECATION")
                val ok = runCatching { tm.acceptRingingCall(); true }.getOrDefault(false)
                if (ok) return "Call answered"
            }
        }
        val acc = RemoteAccessibilityService.instance
        if (acc != null) {
            val tree = acc.dumpUiTree()
            for (i in 0 until tree.length()) {
                val n = tree.getJSONObject(i)
                val label = "${n.optString("text")} ${n.optString("desc")}".lowercase()
                if (label.contains("answer") || label.contains("accept")) {
                    acc.tap(n.optDouble("nx", 0.5), n.optDouble("ny", 0.85))
                    return "Tapped Answer"
                }
            }
        }
        throw IllegalStateException("Grant ANSWER_PHONE_CALLS or connect ADB to answer call")
    }

    fun setSpeakerphone(enabled: Boolean): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        @Suppress("DEPRECATION")
        audio.isSpeakerphoneOn = enabled
        return if (enabled) "Speakerphone ON" else "Speakerphone OFF"
    }

    fun setMicMuted(muted: Boolean): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.isMicrophoneMute = muted
        return if (muted) "Microphone muted" else "Microphone unmuted"
    }

    fun openUrl(url: String): String {
        val raw = url.trim()
        val normalized = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) raw else "https://$raw"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        // Explicitly target the user's default browser if resolved
        val defaultBrowser = context.packageManager.resolveActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://")),
            PackageManager.MATCH_DEFAULT_ONLY
        )?.activityInfo?.packageName
        if (!defaultBrowser.isNullOrBlank() && defaultBrowser != "android") {
            intent.setPackage(defaultBrowser)
        }
        runCatching { context.startActivity(intent) }.getOrElse {
            intent.setPackage(null)
            context.startActivity(intent)
        }
        return "Opened $normalized in default browser"
    }

    fun lockScreen(): String {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminComp = ComponentName(context, AgentDeviceAdminReceiver::class.java)
        if (dpm.isAdminActive(adminComp)) {
            dpm.lockNow()
            return "Device locked via Device Admin"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && RemoteAccessibilityService.instance != null) {
            RemoteAccessibilityService.instance?.performAction("lock_screen")
            return "Device locked via Accessibility"
        }
        throw IllegalStateException("Enable Device Admin or Accessibility to lock screen")
    }

    fun mdmSetCameraDisabled(disabled: Boolean): String {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminComp = ComponentName(context, AgentDeviceAdminReceiver::class.java)
        if (!dpm.isAdminActive(adminComp)) {
            throw IllegalStateException("Device Admin permission required")
        }
        dpm.setCameraDisabled(adminComp, disabled)
        return if (disabled) "Camera disabled" else "Camera enabled"
    }

    fun mdmSetAppHidden(packageName: String, hidden: Boolean): String {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminComp = ComponentName(context, AgentDeviceAdminReceiver::class.java)
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            throw IllegalStateException("Device Owner (MDM) provisioning required to hide apps")
        }
        dpm.setApplicationHidden(adminComp, packageName, hidden)
        return if (hidden) "Hid $packageName" else "Unhid $packageName"
    }

    fun mdmReboot(): String {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminComp = ComponentName(context, AgentDeviceAdminReceiver::class.java)
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            throw IllegalStateException("Device Owner (MDM) provisioning required to reboot")
        }
        dpm.reboot(adminComp)
        return "Rebooting device"
    }

    // ---- SMS Messages ----
    fun listMessages(limit: Int = 80): JSONArray {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            throw IllegalStateException("Grant SMS permission on phone")
        }
        val canContacts = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val contactCache = HashMap<String, String>()
        val arr = JSONArray()

        context.contentResolver.query(
            Uri.parse("content://sms"),
            arrayOf("_id", "address", "body", "date", "type", "read", "seen"),
            null,
            null,
            "date DESC"
        )?.use { c ->
            val idxId = c.getColumnIndex("_id")
            val idxAddr = c.getColumnIndex("address")
            val idxBody = c.getColumnIndex("body")
            val idxDate = c.getColumnIndex("date")
            val idxType = c.getColumnIndex("type")
            val idxRead = c.getColumnIndex("read")
            val idxSeen = c.getColumnIndex("seen")
            while (c.moveToNext() && arr.length() < limit) {
                val msgId = if (idxId >= 0) c.getString(idxId).orEmpty() else ""
                val addr = if (idxAddr >= 0) c.getString(idxAddr).orEmpty() else ""
                val body = if (idxBody >= 0) c.getString(idxBody).orEmpty() else ""
                val dateMs = if (idxDate >= 0) c.getLong(idxDate) else 0L
                val typeCode = if (idxType >= 0) c.getInt(idxType) else 1
                val isRead = if (idxRead >= 0) c.getInt(idxRead) == 1 else true
                val isSeen = if (idxSeen >= 0) c.getInt(idxSeen) == 1 else isRead
                val contact = if (canContacts && addr.isNotBlank()) {
                    contactCache.getOrPut(addr) { lookupContactName(addr) }
                } else {
                    ""
                }
                arr.put(JSONObject().apply {
                    put("id", msgId)
                    put("address", addr)
                    put("contact", contact)
                    put("body", body)
                    put("date", dateMs / 1000L)
                    put("kind", if (typeCode == 2) "sent" else "inbox")
                    put("read", isRead || typeCode == 2)
                    put("seen", isSeen || typeCode == 2)
                })
            }
        }
        return arr
    }

    fun markSmsRead(ids: List<String>): String {
        val values = android.content.ContentValues().apply {
            put("read", 1)
            put("seen", 1)
        }
        var updated = 0
        for (id in ids) {
            if (id.isBlank()) continue
            val count = runCatching {
                context.contentResolver.update(Uri.parse("content://sms/$id"), values, null, null)
            }.getOrDefault(0)
            updated += count
        }
        if (updated == 0) {
            throw IllegalStateException("Android blocks SMS edits unless set as Default SMS App (or connect ADB)")
        }
        return "Marked $updated message(s) as read"
    }

    fun markAllSmsRead(): String {
        val values = android.content.ContentValues().apply {
            put("read", 1)
            put("seen", 1)
        }
        val count = runCatching {
            context.contentResolver.update(Uri.parse("content://sms/inbox"), values, "read = 0 OR seen = 0", null)
        }.getOrDefault(0)
        if (count == 0) {
            return "All accessible inbox messages already read (or Default SMS role needed)"
        }
        return "Marked $count message(s) as read"
    }

    fun deleteSms(ids: List<String>): String {
        var deleted = 0
        for (id in ids) {
            if (id.isBlank()) continue
            val count = runCatching {
                context.contentResolver.delete(Uri.parse("content://sms/$id"), null, null)
            }.getOrDefault(0)
            deleted += count
        }
        if (deleted == 0) {
            throw IllegalStateException("Android blocks SMS delete unless set as Default SMS App (or connect ADB)")
        }
        return "Deleted $deleted message(s)"
    }

    fun deleteAllSms(): String {
        val count = runCatching {
            context.contentResolver.delete(Uri.parse("content://sms"), null, null)
        }.getOrDefault(0)
        if (count == 0) {
            throw IllegalStateException("Android blocks deleting all SMS unless set as Default SMS App (or connect ADB)")
        }
        return "Deleted $count message(s)"
    }

    fun openSystemSettings(section: String): String {
        val action = when (section.lowercase()) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "location", "gps" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "developer" -> Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "notifications" -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
            "battery" -> Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "app_info" -> {
                val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
                return "Opened D-argo App Info"
            }
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        context.startActivity(intent)
        return "Opened $section settings"
    }

    private fun lookupContactName(phone: String): String {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phone))
        return runCatching {
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0).orEmpty() else ""
            }.orEmpty()
        }.getOrDefault("")
    }

    fun sendSms(to: String, message: String): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            throw IllegalStateException("Grant SEND_SMS permission on phone")
        }
        val mgr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        val parts = mgr.divideMessage(message)
        if (parts.size > 1) {
            mgr.sendMultipartTextMessage(to, null, parts, null, null)
        } else {
            mgr.sendTextMessage(to, null, message, null, null)
        }
        return "SMS sent to $to"
    }

    // ---- Media Gallery ----
    fun listMedia(kind: String = "images", limit: Int = 60): JSONArray {
        val items = JSONArray()
        val queries = when (kind.lowercase()) {
            "images" -> listOf("image" to MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            "videos" -> listOf("video" to MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            "audio" -> listOf("audio" to MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
            else -> listOf(
                "image" to MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                "video" to MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                "audio" to MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            )
        }

        val perLimit = (limit / queries.size).coerceAtLeast(15)
        for ((k, uri) in queries) {
            val cols = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.WIDTH,
                MediaStore.MediaColumns.HEIGHT,
                MediaStore.MediaColumns.DURATION
            )
            runCatching {
                context.contentResolver.query(uri, cols, null, null, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { c ->
                    val iId = c.getColumnIndex(MediaStore.MediaColumns._ID)
                    val iName = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val iSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val iMime = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                    val iDate = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                    val iData = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                    val iW = c.getColumnIndex(MediaStore.MediaColumns.WIDTH)
                    val iH = c.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
                    val iDur = c.getColumnIndex(MediaStore.MediaColumns.DURATION)
                    var count = 0
                    while (c.moveToNext() && count < perLimit && items.length() < limit) {
                        val id = c.getLong(iId)
                        val itemUri = ContentUris.withAppendedId(uri, id)
                        val thumbB64 = if (k == "image" || k == "video") loadThumbBase64(itemUri) else ""
                        items.put(JSONObject().apply {
                            put("uri", itemUri.toString())
                            put("kind", k)
                            put("name", if (iName >= 0) c.getString(iName).orEmpty() else "media_$id")
                            put("size", if (iSize >= 0) c.getLong(iSize) else 0L)
                            put("mime", if (iMime >= 0) c.getString(iMime).orEmpty() else "application/octet-stream")
                            put("modified", if (iDate >= 0) c.getLong(iDate) else 0L)
                            put("path", if (iData >= 0) c.getString(iData).orEmpty() else "")
                            put("width", if (iW >= 0) c.getInt(iW) else 0)
                            put("height", if (iH >= 0) c.getInt(iH) else 0)
                            put("duration_ms", if (iDur >= 0) c.getLong(iDur) else 0L)
                            if (thumbB64.isNotEmpty()) put("thumb", thumbB64)
                        })
                        count++
                    }
                }
            }
        }
        return items
    }

    private fun loadThumbBase64(uri: Uri): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return ""
        return runCatching {
            val bmp = context.contentResolver.loadThumbnail(uri, Size(160, 160), null)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 60, out)
            bmp.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrDefault("")
    }

    fun deleteMedia(uriStr: String, pathStr: String): String {
        val deletedRows = if (uriStr.isNotBlank()) {
            runCatching { context.contentResolver.delete(Uri.parse(uriStr), null, null) }.getOrDefault(0)
        } else 0
        if (deletedRows > 0) return "Media deleted"
        if (pathStr.isNotBlank() && File(pathStr).delete()) return "Media file deleted"
        throw IllegalStateException("Unable to delete media (grant All Files Access on phone)")
    }

    // ---- File Manager ----
    fun listFiles(pathStr: String): JSONArray {
        val dir = File(pathStr.ifBlank { "/storage/emulated/0" })
        if (!dir.exists() || !dir.isDirectory) {
            throw IllegalArgumentException("Folder not found: ${dir.absolutePath}")
        }
        val children = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
        val arr = JSONArray()
        for (f in children.take(250)) {
            arr.put(JSONObject().apply {
                put("name", f.name)
                put("path", f.absolutePath)
                put("is_dir", f.isDirectory)
                put("size", if (f.isFile) f.length() else 0L)
                put("modified", f.lastModified() / 1000L)
            })
        }
        return arr
    }

    fun readTextFile(pathStr: String): String {
        val f = File(pathStr)
        if (!f.exists() || !f.isFile) throw IllegalArgumentException("File not found")
        if (f.length() > 512 * 1024) throw IllegalArgumentException("File exceeds 512 KB text limit")
        return f.readText(Charsets.UTF_8)
    }

    fun writeTextFile(pathStr: String, content: String): String {
        val f = File(pathStr)
        f.parentFile?.mkdirs()
        f.writeText(content, Charsets.UTF_8)
        return "Saved ${f.name}"
    }

    fun mkdir(pathStr: String): String {
        val f = File(pathStr)
        if (!f.exists() && !f.mkdirs()) throw IllegalStateException("Failed to create folder")
        return "Created ${f.name}"
    }

    fun renameFile(pathStr: String, newName: String): String {
        val f = File(pathStr)
        if (!f.exists()) throw IllegalArgumentException("File not found")
        val target = File(f.parentFile, newName)
        if (!f.renameTo(target)) throw IllegalStateException("Rename failed")
        return "Renamed to $newName"
    }

    fun deleteFile(pathStr: String): String {
        val f = File(pathStr)
        if (!f.exists()) throw IllegalArgumentException("Path not found")
        val ok = if (f.isDirectory) f.deleteRecursively() else f.delete()
        if (!ok) throw IllegalStateException("Delete failed (grant All Files Access on phone)")
        return "Deleted ${f.name}"
    }

    fun uploadFileToPc(
        http: OkHttpClient,
        prefs: AgentPrefs,
        filePath: String,
        kind: String = "file_download",
        mimeType: String = "application/octet-stream"
    ): String {
        val file = File(filePath)
        if (!file.exists() || !file.isFile) throw IllegalArgumentException("File not found: $filePath")
        val mediaType = mimeType.toMediaTypeOrNull()
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("kind", kind)
            .addFormDataPart("file", file.name, file.asRequestBody(mediaType))
            .build()
        val base = TsnetBridge.resolveHttpBase(context, prefs, prefs.serverUrl)
        val req = Request.Builder()
            .url("$base/api/device/upload?token=${Uri.encode(prefs.deviceToken)}")
            .post(body)
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Upload HTTP ${resp.code}")
        }
        return "Uploaded ${file.name}"
    }

    fun uploadContentUriToPc(
        http: OkHttpClient,
        prefs: AgentPrefs,
        uriStr: String,
        filename: String,
        mimeType: String
    ): String {
        val bytes = context.contentResolver.openInputStream(Uri.parse(uriStr))?.use { it.readBytes() }
            ?: throw IllegalStateException("Cannot open media URI")
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("kind", "media_preview")
            .addFormDataPart("file", filename.ifBlank { "media.bin" }, bytes.toRequestBody(mimeType.toMediaTypeOrNull()))
            .build()
        val base = TsnetBridge.resolveHttpBase(context, prefs, prefs.serverUrl)
        val req = Request.Builder()
            .url("$base/api/device/upload?token=${Uri.encode(prefs.deviceToken)}")
            .post(body)
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Upload HTTP ${resp.code}")
        }
        return "Uploaded $filename"
    }

    fun downloadOutboxFileFromPc(
        http: OkHttpClient,
        prefs: AgentPrefs,
        transferId: String,
        targetDir: String,
        filename: String
    ): String {
        val dir = File(targetDir.ifBlank { "/storage/emulated/0/Download" })
        if (!dir.exists()) dir.mkdirs()
        val outFile = File(dir, filename.ifBlank { "shared_file" })
        val base = TsnetBridge.resolveHttpBase(context, prefs, prefs.serverUrl)
        val req = Request.Builder()
            .url("$base/api/device/download/$transferId?token=${Uri.encode(prefs.deviceToken)}")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Download HTTP ${resp.code}")
            val stream = resp.body?.byteStream() ?: throw IllegalStateException("Empty body")
            outFile.outputStream().use { out -> stream.copyTo(out) }
        }
        return "Saved to ${outFile.absolutePath}"
    }

    fun listCameras(): JSONArray {
        val out = JSONArray()
        runCatching {
            val mgr = context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            var backIdx = 0
            var frontIdx = 0
            for (id in mgr.cameraIdList) {
                val chars = mgr.getCameraCharacteristics(id)
                val lens = chars.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING)
                val facing = when (lens) {
                    android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT -> "front"
                    android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK -> "back"
                    else -> "external"
                }
                val focals = chars.get(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                val focal = focals?.firstOrNull() ?: 0f
                val apertures = chars.get(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
                val aperture = apertures?.firstOrNull() ?: 0f
                val map = chars.get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val jpegMax = map?.getOutputSizes(android.graphics.ImageFormat.JPEG)
                    ?.maxByOrNull { it.width * it.height }
                val mp = if (jpegMax != null) Math.round((jpegMax.width.toDouble() * jpegMax.height.toDouble()) / 1_000_000.0) else 0
                val maxRes = if (jpegMax != null) "${jpegMax.width}×${jpegMax.height}" else ""

                val role = if (facing == "back") {
                    backIdx++
                    when {
                        focal in 0.1f..2.6f -> "Ultra-Wide"
                        focal >= 7.0f -> "Telephoto"
                        backIdx == 1 -> "Main"
                        else -> "Back #$backIdx"
                    }
                } else if (facing == "front") {
                    frontIdx++
                    if (frontIdx == 1) "Front" else "Front #$frontIdx"
                } else {
                    "External #$id"
                }
                val details = mutableListOf<String>()
                if (focal > 0f) details.add(String.format(java.util.Locale.US, "%.1fmm", focal))
                if (aperture > 0f) details.add(String.format(java.util.Locale.US, "f/%.1f", aperture))
                if (mp > 0) details.add("${mp}MP")
                val label = if (facing == "back") {
                    "Back $role (ID $id)" + if (details.isNotEmpty()) " • ${details.joinToString(" ")}" else ""
                } else {
                    "$role (ID $id)" + if (details.isNotEmpty()) " • ${details.joinToString(" ")}" else ""
                }
                out.put(JSONObject().apply {
                    put("id", id)
                    put("facing", facing)
                    put("role", role)
                    put("label", label)
                    put("focal_mm", focal.toDouble())
                    put("aperture", aperture.toDouble())
                    put("megapixels", mp)
                    put("max_res", maxRes)
                })
            }
        }
        return out
    }

    fun clearMemory(): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val before = android.app.ActivityManager.MemoryInfo()
        runCatching { am.getMemoryInfo(before) }
        val pm = context.packageManager
        val pkgs = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        var killed = 0
        for (app in pkgs) {
            if (app.packageName == context.packageName) continue
            if ((app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) continue
            runCatching {
                am.killBackgroundProcesses(app.packageName)
                killed++
            }
        }
        runCatching { System.gc() }
        val after = android.app.ActivityManager.MemoryInfo()
        runCatching { am.getMemoryInfo(after) }
        val beforeMb = before.availMem / (1024L * 1024L)
        val afterMb = after.availMem / (1024L * 1024L)
        val freedMb = (afterMb - beforeMb).coerceAtLeast(0L)
        return "Memory cleared (${killed} apps trimmed, +${freedMb} MB free — ${afterMb} MB avail)"
    }

    fun listCallLog(limit: Int = 80): JSONArray {
        val out = JSONArray()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            return out
        }
        runCatching {
            val cols = arrayOf(
                android.provider.CallLog.Calls._ID,
                android.provider.CallLog.Calls.NUMBER,
                android.provider.CallLog.Calls.CACHED_NAME,
                android.provider.CallLog.Calls.TYPE,
                android.provider.CallLog.Calls.DATE,
                android.provider.CallLog.Calls.DURATION
            )
            context.contentResolver.query(
                android.provider.CallLog.Calls.CONTENT_URI,
                cols, null, null,
                "${android.provider.CallLog.Calls.DATE} DESC"
            )?.use { c ->
                var n = 0
                while (c.moveToNext() && n < limit) {
                    val tCode = c.getInt(3)
                    val typeStr = when (tCode) {
                        android.provider.CallLog.Calls.INCOMING_TYPE -> "incoming"
                        android.provider.CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                        android.provider.CallLog.Calls.MISSED_TYPE -> "missed"
                        android.provider.CallLog.Calls.REJECTED_TYPE -> "rejected"
                        else -> "other"
                    }
                    out.put(JSONObject().apply {
                        put("id", c.getString(0).orEmpty())
                        put("number", c.getString(1).orEmpty())
                        put("name", c.getString(2).orEmpty())
                        put("type", typeStr)
                        put("date", c.getLong(4) / 1000L)
                        put("duration_sec", c.getLong(5))
                    })
                    n++
                }
            }
        }
        return out
    }

    fun listContacts(limit: Int = 150): JSONArray {
        val out = JSONArray()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return out
        }
        val seen = HashSet<String>()
        runCatching {
            val cols = arrayOf(
                android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            context.contentResolver.query(
                android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                cols, null, null,
                "${android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { c ->
                while (c.moveToNext() && out.length() < limit) {
                    val name = c.getString(0).orEmpty().trim()
                    val num = c.getString(1).orEmpty().trim()
                    val key = "$name|${num.replace(" ", "")}"
                    if (num.isNotBlank() && seen.add(key)) {
                        out.put(JSONObject().apply {
                            put("name", name.ifBlank { num })
                            put("number", num)
                        })
                    }
                }
            }
        }
        return out
    }

    fun getStorageStats(): JSONObject {
        val stat = runCatching { android.os.StatFs(Environment.getDataDirectory().path) }.getOrNull()
        val total = stat?.totalBytes ?: 0L
        val free = stat?.availableBytes ?: 0L
        val used = (total - free).coerceAtLeast(0L)

        fun dirSize(dir: File, maxFiles: Int = 4000): Long {
            if (!dir.exists() || !dir.isDirectory) return 0L
            var sum = 0L
            var count = 0
            val stack = ArrayDeque<File>()
            stack.add(dir)
            while (stack.isNotEmpty() && count < maxFiles) {
                val cur = stack.removeLast()
                val kids = runCatching { cur.listFiles() }.getOrNull() ?: continue
                for (f in kids) {
                    if (count >= maxFiles) break
                    if (f.isDirectory) stack.add(f) else { sum += f.length(); count++ }
                }
            }
            return sum
        }

        val root = Environment.getExternalStorageDirectory()
        val photosBytes = dirSize(File(root, "DCIM")) + dirSize(File(root, "Pictures"))
        val videosBytes = dirSize(File(root, "Movies"))
        val downloadsBytes = dirSize(File(root, "Download"))
        val audioBytes = dirSize(File(root, "Music")) + dirSize(File(root, "Recordings"))
        val waBytes = dirSize(File(root, "Android/media/com.whatsapp"))

        val largeList = mutableListOf<Triple<String, Long, String>>()
        fun scanLarge(dir: File, depth: Int) {
            if (depth > 3 || !dir.exists() || !dir.isDirectory) return
            val kids = runCatching { dir.listFiles() }.getOrNull() ?: return
            for (f in kids) {
                if (f.isDirectory && !f.name.startsWith(".")) scanLarge(f, depth + 1)
                else if (f.isFile && f.length() >= 8L * 1024L * 1024L) {
                    largeList.add(Triple(f.name, f.length(), f.absolutePath))
                }
            }
        }
        listOf("DCIM", "Movies", "Download", "Pictures").forEach { scanLarge(File(root, it), 0) }
        val topLarge = JSONArray()
        largeList.sortedByDescending { it.second }.take(12).forEach { (n, sz, p) ->
            topLarge.put(JSONObject().apply {
                put("name", n)
                put("size", sz)
                put("path", p)
            })
        }

        return JSONObject().apply {
            put("total_bytes", total)
            put("used_bytes", used)
            put("free_bytes", free)
            put("photos_bytes", photosBytes)
            put("videos_bytes", videosBytes)
            put("downloads_bytes", downloadsBytes)
            put("audio_bytes", audioBytes)
            put("whatsapp_bytes", waBytes)
            put("largest_files", topLarge)
        }
    }

    fun backupAppApk(http: OkHttpClient, prefs: AgentPrefs, pkg: String): String {
        if (pkg.isBlank()) throw IllegalArgumentException("Missing package name")
        val info = context.packageManager.getApplicationInfo(pkg, 0)
        val src = File(info.sourceDir)
        if (!src.exists()) throw IllegalStateException("APK file not accessible")
        val label = runCatching { context.packageManager.getApplicationLabel(info).toString() }.getOrDefault(pkg)
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
        val copyDir = File(context.cacheDir, "apk_backup").apply { mkdirs() }
        val dst = File(copyDir, "${label}.apk")
        src.copyTo(dst, overwrite = true)
        return uploadFileToPc(http, prefs, dst.absolutePath, "apk_backup", "application/vnd.android.package-archive")
    }
}
