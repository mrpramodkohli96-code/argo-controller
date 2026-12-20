package com.fleet.controller.data

import android.content.Context
import android.content.SharedPreferences

class AgentPrefs(context: Context) {
    private val appCtx = context.applicationContext
    private val deCtx: Context = appCtx.createDeviceProtectedStorageContext()
    private val prefs: SharedPreferences =
        deCtx.getSharedPreferences("fleetpulse_agent_prefs", Context.MODE_PRIVATE)

    init {
        migrateFromLegacyIfNeeded()
    }

    private fun migrateFromLegacyIfNeeded() {
        if (prefs.contains("device_token")) return
        runCatching {
            val legacy = appCtx.getSharedPreferences("fleetpulse_agent_prefs", Context.MODE_PRIVATE)
            if (legacy.contains("device_token")) {
                prefs.edit().apply {
                    legacy.all.forEach { (k, v) ->
                        when (v) {
                            is String -> putString(k, v)
                            is Long -> putLong(k, v)
                            is Int -> putInt(k, v)
                            is Boolean -> putBoolean(k, v)
                        }
                    }
                }.apply()
            }
        }
    }

    var serverUrl: String
        get() = prefs.getString("server_url", "") ?: ""
        set(value) = prefs.edit().putString("server_url", value.trim().trimEnd('/')).apply()

    var deviceId: String
        get() = prefs.getString("device_id", "") ?: ""
        set(value) = prefs.edit().putString("device_id", value).apply()

    var deviceToken: String
        get() = prefs.getString("device_token", "") ?: ""
        set(value) = prefs.edit().putString("device_token", value).apply()

    var deviceName: String
        get() = prefs.getString("device_name", "") ?: ""
        set(value) = prefs.edit().putString("device_name", value).apply()

    var ownerEmail: String
        get() = prefs.getString("owner_email", "") ?: ""
        set(value) = prefs.edit().putString("owner_email", value).apply()

    var discoverySecret: String
        get() = prefs.getString("discovery_secret", "") ?: ""
        set(value) = prefs.edit().putString("discovery_secret", value.trim()).apply()

    var localUrlsCsv: String
        get() = prefs.getString("local_urls_csv", "") ?: ""
        set(value) = prefs.edit().putString("local_urls_csv", value).apply()

    var locationIntervalMs: Long
        get() = prefs.getLong("location_interval_ms", 10_000L)
        set(value) = prefs.edit().putLong("location_interval_ms", value.coerceIn(1_000L, 3_600_000L)).apply()

    var locationTrackingEnabled: Boolean
        get() = prefs.getBoolean("location_tracking_enabled", true)
        set(value) = prefs.edit().putBoolean("location_tracking_enabled", value).apply()

    var tsnetEnabled: Boolean
        get() = prefs.getBoolean("tsnet_enabled", false)
        set(value) = prefs.edit().putBoolean("tsnet_enabled", value).apply()

    var tsnetHostname: String
        get() = prefs.getString("tsnet_hostname", "argo-agent") ?: "argo-agent"
        set(value) = prefs.edit().putString("tsnet_hostname", value.trim()).apply()

    var tsnetAuthKey: String
        get() = prefs.getString("tsnet_auth_key", "") ?: ""
        set(value) = prefs.edit().putString("tsnet_auth_key", value.trim()).apply()

    val isPaired: Boolean
        get() = serverUrl.isNotBlank() && deviceId.isNotBlank() && deviceToken.isNotBlank()

    fun wsUrl(baseUrl: String = serverUrl): String {
        val base = baseUrl.trimEnd('/')
        val wsBase = when {
            base.startsWith("https://", ignoreCase = true) -> "wss://" + base.substring(8)
            base.startsWith("http://", ignoreCase = true) -> "ws://" + base.substring(7)
            base.startsWith("wss://", ignoreCase = true) || base.startsWith("ws://", ignoreCase = true) -> base
            else -> "ws://$base"
        }
        return "$wsBase/ws/device"
    }

    fun clearPairing() {
        prefs.edit()
            .remove("device_token")
            .remove("owner_email")
            .remove("discovery_secret")
            .remove("local_urls_csv")
            .apply()
    }
}
