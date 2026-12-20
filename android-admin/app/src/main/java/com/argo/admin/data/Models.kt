package com.argo.admin.data

import org.json.JSONObject

data class SimInfo(
    val slot: Int,
    val carrier: String,
    val country: String
)

data class DeviceTelemetry(
    val battery: Int = -1,
    val batteryHealth: String = "--",
    val batteryTempC: Double = 0.0,
    val batteryVoltageMv: Int = 0,
    val chargeType: String = "",
    val charging: Boolean = false,
    val networkType: String = "--",
    val networkDetail: String = "",
    val wifiIp: String = "",
    val carrier: String = "--",
    val sims: List<SimInfo> = emptyList(),
    val storageTotalGb: Double = 0.0,
    val storageFreeGb: Double = 0.0,
    val ramTotalGb: Double = 0.0,
    val ramFreeGb: Double = 0.0,
    val screenResolution: String = "--",
    val refreshRateHz: Int = 60,
    val screenDpi: Int = 0,
    val cpuAbi: String = "",
    val hardware: String = "",
    val buildId: String = "",
    val ringerMode: String = "--",
    val callState: String = "Idle",
    val speakerOn: Boolean = false,
    val micMuted: Boolean = false,
    val screenOn: Boolean = false,
    val gpsEnabled: Boolean = false,
    val developerEnabled: Boolean = false,
    val wirelessAdbEnabled: Boolean = false,
    val uptimeSec: Long = 0L,
    val sdkInt: Int = 0,
    val securityPatch: String = "",
    val model: String = "",
    val manufacturer: String = "",
    val androidVersion: String = ""
)

data class DeviceCapabilities(
    val location: Boolean = false,
    val gpsEnabled: Boolean = false,
    val locationTracking: Boolean = true,
    val locationIntervalSec: Int = 10,
    val accessibility: Boolean = false,
    val deviceAdmin: Boolean = false,
    val deviceOwner: Boolean = false,
    val batteryExempt: Boolean = false,
    val notifications: Boolean = false,
    val sms: Boolean = false,
    val media: Boolean = false,
    val allFiles: Boolean = false,
    val camera: Boolean = false,
    val screenActive: Boolean = false
)

data class LocationPoint(
    val lat: Double,
    val lon: Double,
    val accuracy: Double = 0.0,
    val speed: Double = 0.0,
    val bearing: Double = 0.0,
    val altitude: Double = 0.0,
    val provider: String = "",
    val recordedAt: Long = 0L
)

data class DeviceInfo(
    val id: String,
    val name: String,
    val model: String = "",
    val manufacturer: String = "",
    val androidVersion: String = "",
    val online: Boolean = false,
    val lastSeen: Long = 0L,
    val hasPasscode: Boolean = false,
    val telemetry: DeviceTelemetry = DeviceTelemetry(),
    val capabilities: DeviceCapabilities = DeviceCapabilities(),
    val lastLocation: LocationPoint? = null
)

data class ReverseGeoInfo(
    val place: String = "",
    val suburb: String = "",
    val road: String = "",
    val district: String = "",
    val state: String = "",
    val country: String = "",
    val postcode: String = "",
    val displayName: String = ""
)

data class GeofenceZone(
    val id: String,
    val deviceId: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val radiusM: Double,
    val enabled: Boolean,
    val lastState: String
)

data class AppEntry(
    val name: String,
    val packageName: String,
    val iconBase64: String = ""
)

data class CameraInfo(
    val id: String,
    val facing: String,
    val role: String,
    val label: String,
    val megapixels: Int = 0,
    val maxRes: String = ""
)

data class CaptureItem(
    val transferId: String,
    val kind: String,
    val filename: String,
    val mime: String,
    val size: Long,
    val savedPath: String = "",
    val transcript: String = "",
    val createdAt: Long = 0L,
    val url: String = ""
)

data class BatteryPoint(
    val battery: Int,
    val tempC: Double,
    val charging: Boolean,
    val recordedAt: Long
)

data class MediaItem(
    val uri: String,
    val kind: String,
    val name: String,
    val size: Long,
    val mime: String,
    val modified: Long,
    val path: String,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val thumbBase64: String = ""
)

data class FileEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long
)

data class SmsMessage(
    val id: String,
    val address: String,
    val contact: String,
    val body: String,
    val type: String,
    val read: Boolean,
    val date: Long
)

data class SocialMessage(
    val app: String,
    val packageName: String,
    val sender: String,
    val text: String,
    val timestamp: Long,
    val key: String = "",
    val canReply: Boolean = false
)

data class CallLogEntry(
    val id: String,
    val number: String,
    val name: String,
    val type: String,
    val date: Long,
    val durationSec: Long
)

data class ContactEntry(
    val name: String,
    val number: String
)

data class NotificationEntry(
    val packageName: String,
    val app: String,
    val title: String,
    val text: String,
    val key: String = "",
    val timestamp: Long = 0L
)

data class UiTreeNode(
    val text: String,
    val desc: String,
    val className: String,
    val clickable: Boolean,
    val editable: Boolean,
    val nx: Double,
    val ny: Double
)

data class LargeFileItem(
    val name: String,
    val size: Long,
    val path: String
)

data class StorageStats(
    val totalBytes: Long = 0L,
    val usedBytes: Long = 0L,
    val freeBytes: Long = 0L,
    val photosBytes: Long = 0L,
    val videosBytes: Long = 0L,
    val downloadsBytes: Long = 0L,
    val audioBytes: Long = 0L,
    val whatsappBytes: Long = 0L,
    val largestFiles: List<LargeFileItem> = emptyList()
)

data class AutomationRule(
    val id: String,
    val name: String,
    val triggerType: String,
    val triggerValue: String,
    val actionType: String,
    val enabled: Boolean
)

data class AuditLogEntry(
    val id: Long,
    val action: String,
    val payload: String,
    val status: String,
    val createdAt: Long
)

data class LanDevice(
    val ip: String,
    val mac: String,
    val hostname: String,
    val openPorts: List<Int>,
    val role: String,
    val hasAdbPort: Boolean,
    val hasWebUi: Boolean,
    val adbConnected: Boolean
)

data class PairingResult(
    val code: String,
    val serverUrl: String,
    val qrPayload: String,
    val qrBase64: String,
    val expiresAt: Long
)

data class LiveDeviceSettings(
    val source: String = "telemetry",
    val adbSerial: String = "",
    val note: String = "",
    val wifiOn: Boolean = false,
    val bluetoothOn: Boolean = false,
    val mobileData: Boolean = false,
    val airplaneModeOn: Boolean = false,
    val gpsEnabled: Boolean = false,
    val developerEnabled: Boolean = false,
    val wirelessAdbEnabled: Boolean = false,
    val autoRotate: Boolean = false,
    val autoBrightness: Boolean = false,
    val autoTime: Boolean = false,
    val screenBrightness: Int = 128,
    val screenOffTimeout: Int = 60000,
    val fontScale: Double = 1.0,
    val animatorDurationScale: Double = 1.0,
    val buildId: String = ""
)

data class ServerSettings(
    val publicUrl: String = "",
    val effectiveUrl: String = "",
    val cloudflareTunnelToken: String = "",
    val autoTunnel: Boolean = true,
    val locationIntervalSec: Int = 10,
    val saveDir: String = "",
    val saveSubdirByType: Boolean = true,
    val localUrls: List<String> = emptyList(),
    val tunnelRunning: Boolean = false,
    val tunnelPublicUrl: String = "",
    val tunnelError: String = ""
)

data class ChangelogRelease(
    val version: String,
    val date: String,
    val title: String,
    val items: List<String>
)

data class AppInfoData(
    val version: String = "4.0.0",
    val creator: String = "Pramod Kumar Kohli (Ronnie)",
    val adbAvailable: Boolean = false,
    val changelog: List<ChangelogRelease> = emptyList(),
    val logs: List<String> = emptyList()
)

object JsonParsers {
    fun parseDevice(o: JSONObject): DeviceInfo {
        val telObj = o.optJSONObject("last_telemetry") ?: JSONObject()
        val capObj = o.optJSONObject("capabilities") ?: JSONObject()
        val locObj = o.optJSONObject("last_location")
        val simsArr = telObj.optJSONArray("sims")
        val sims = buildList {
            if (simsArr != null) {
                for (i in 0 until simsArr.length()) {
                    val s = simsArr.optJSONObject(i) ?: continue
                    add(SimInfo(s.optInt("slot", i + 1), s.optString("carrier"), s.optString("country")))
                }
            }
        }
        val telemetry = DeviceTelemetry(
            battery = telObj.optInt("battery", -1),
            batteryHealth = telObj.optString("battery_health", "--"),
            batteryTempC = telObj.optDouble("battery_temp_c", 0.0),
            batteryVoltageMv = telObj.optInt("battery_voltage_mv", 0),
            chargeType = telObj.optString("charge_type", ""),
            charging = telObj.optBoolean("charging", false),
            networkType = telObj.optString("network_type", "--"),
            networkDetail = telObj.optString("network_detail", ""),
            wifiIp = telObj.optString("wifi_ip", ""),
            carrier = telObj.optString("carrier", "--"),
            sims = sims,
            storageTotalGb = telObj.optDouble("storage_total_gb", 0.0),
            storageFreeGb = telObj.optDouble("storage_free_gb", 0.0),
            ramTotalGb = telObj.optDouble("ram_total_gb", 0.0),
            ramFreeGb = telObj.optDouble("ram_free_gb", 0.0),
            screenResolution = telObj.optString("screen_resolution", "--"),
            refreshRateHz = telObj.optInt("refresh_rate_hz", 60),
            screenDpi = telObj.optInt("screen_dpi", 0),
            cpuAbi = telObj.optString("cpu_abi", ""),
            hardware = telObj.optString("hardware", ""),
            buildId = telObj.optString("build_id", ""),
            ringerMode = telObj.optString("ringer_mode", "--"),
            callState = telObj.optString("call_state", "Idle"),
            speakerOn = telObj.optBoolean("speaker_on", false),
            micMuted = telObj.optBoolean("mic_muted", false),
            screenOn = telObj.optBoolean("screen_on", false),
            gpsEnabled = telObj.optBoolean("gps_enabled", false),
            developerEnabled = telObj.optBoolean("developer_enabled", false),
            wirelessAdbEnabled = telObj.optBoolean("wireless_adb_enabled", false),
            uptimeSec = telObj.optLong("uptime_sec", 0L),
            sdkInt = telObj.optInt("sdk_int", 0),
            securityPatch = telObj.optString("security_patch", ""),
            model = telObj.optString("model", o.optString("model", "")),
            manufacturer = telObj.optString("manufacturer", o.optString("manufacturer", "")),
            androidVersion = telObj.optString("android_version", o.optString("android_version", ""))
        )
        val capabilities = parseCapabilities(capObj)
        val lastLoc = locObj?.let { parseLocation(it) }
        return DeviceInfo(
            id = o.optString("id"),
            name = o.optString("name", o.optString("model", "Android Device")),
            model = o.optString("model", ""),
            manufacturer = o.optString("manufacturer", ""),
            androidVersion = o.optString("android_version", ""),
            online = o.optBoolean("online", false),
            lastSeen = o.optLong("last_seen", 0L),
            hasPasscode = o.optBoolean("has_passcode", false) || o.optString("saved_passcode").isNotBlank(),
            telemetry = telemetry,
            capabilities = capabilities,
            lastLocation = lastLoc
        )
    }

    fun parseCapabilities(c: JSONObject): DeviceCapabilities = DeviceCapabilities(
        location = c.optBoolean("location", false),
        gpsEnabled = c.optBoolean("gps_enabled", false),
        locationTracking = c.optBoolean("location_tracking", true),
        locationIntervalSec = c.optInt("location_interval_sec", 10),
        accessibility = c.optBoolean("accessibility", false),
        deviceAdmin = c.optBoolean("device_admin", false),
        deviceOwner = c.optBoolean("device_owner", false),
        batteryExempt = c.optBoolean("battery_exempt", false),
        notifications = c.optBoolean("notifications", false),
        sms = c.optBoolean("sms", false),
        media = c.optBoolean("media", false),
        allFiles = c.optBoolean("all_files", false),
        camera = c.optBoolean("camera", false),
        screenActive = c.optBoolean("screen_active", false)
    )

    fun parseLocation(o: JSONObject): LocationPoint = LocationPoint(
        lat = o.optDouble("lat", 0.0),
        lon = o.optDouble("lon", 0.0),
        accuracy = o.optDouble("accuracy", 0.0),
        speed = o.optDouble("speed", 0.0),
        bearing = o.optDouble("bearing", 0.0),
        altitude = o.optDouble("altitude", 0.0),
        provider = o.optString("provider", ""),
        recordedAt = o.optLong("recorded_at", o.optLong("timestamp", 0L))
    )
}
