package com.argo.admin.data

import android.content.Context

class AdminPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("argo_admin_prefs", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString("server_url", "")?.trim()?.trimEnd('/') ?: ""
        set(value) = prefs.edit().putString("server_url", value.trim().trimEnd('/')).apply()

    var localUrlsCsv: String
        get() = prefs.getString("local_urls_csv", "") ?: ""
        set(value) = prefs.edit().putString("local_urls_csv", value).apply()

    var authToken: String
        get() = prefs.getString("auth_token", "") ?: ""
        set(value) = prefs.edit().putString("auth_token", value).apply()

    var userEmail: String
        get() = prefs.getString("user_email", "") ?: ""
        set(value) = prefs.edit().putString("user_email", value).apply()

    var userName: String
        get() = prefs.getString("user_name", "") ?: ""
        set(value) = prefs.edit().putString("user_name", value).apply()

    var discoverySecret: String
        get() = prefs.getString("discovery_secret", "") ?: ""
        set(value) = prefs.edit().putString("discovery_secret", value).apply()

    var selectedDeviceId: String
        get() = prefs.getString("selected_device_id", "") ?: ""
        set(value) = prefs.edit().putString("selected_device_id", value).apply()

    var darkMode: Boolean
        get() = prefs.getBoolean("dark_mode", false)
        set(value) = prefs.edit().putBoolean("dark_mode", value).apply()

    var paletteKey: String
        get() = prefs.getString("palette_key", "terracotta") ?: "terracotta"
        set(value) = prefs.edit().putString("palette_key", value).apply()

    var tsnetEnabled: Boolean
        get() = prefs.getBoolean("tsnet_enabled", false)
        set(value) = prefs.edit().putBoolean("tsnet_enabled", value).apply()

    var tsnetHostname: String
        get() = prefs.getString("tsnet_hostname", "argo-admin") ?: "argo-admin"
        set(value) = prefs.edit().putString("tsnet_hostname", value.trim()).apply()

    var tsnetAuthKey: String
        get() = prefs.getString("tsnet_auth_key", "") ?: ""
        set(value) = prefs.edit().putString("tsnet_auth_key", value.trim()).apply()

    val isSignedIn: Boolean
        get() = serverUrl.isNotBlank() && authToken.isNotBlank()

    fun allCandidateUrls(): List<String> {
        val list = mutableListOf<String>()
        if (serverUrl.isNotBlank()) list.add(serverUrl)
        localUrlsCsv.split(",").map { it.trim().trimEnd('/') }.filter { it.isNotBlank() }.forEach {
            if (!list.contains(it)) list.add(it)
        }
        return list
    }

    fun wsUrl(): String {
        val base = serverUrl
        return when {
            base.startsWith("https://") -> "wss://" + base.removePrefix("https://") + "/ws/client"
            base.startsWith("http://") -> "ws://" + base.removePrefix("http://") + "/ws/client"
            else -> "ws://$base/ws/client"
        }
    }

    fun clearSession() {
        prefs.edit()
            .remove("auth_token")
            .remove("selected_device_id")
            .apply()
    }
}
