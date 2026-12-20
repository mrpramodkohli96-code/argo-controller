package com.argo.admin.data

import android.content.Context
import org.json.JSONObject
import tsnetbridge.Tsnetbridge
import java.io.File
import java.net.URI

/**
 * Embedded app-only Tailscale (tsnet) bridge for Argo Admin.
 * Runs purely inside this app process — NO Android VpnService, NO VPN icon,
 * NO separate Tailscale app required.
 */
object TsnetBridge {
    @Volatile
    private var lastTarget: String = ""

    fun isTailscaleUrl(url: String): Boolean {
        val host = runCatching { URI(url.trim()).host?.lowercase().orEmpty() }.getOrDefault("")
        if (host.endsWith(".ts.net")) return true
        return Regex("""^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d{1,3}\.\d{1,3}$""").matches(host)
    }

    fun startIfNeeded(context: Context, prefs: AdminPrefs, targetUrl: String): String {
        if (!prefs.tsnetEnabled || !isTailscaleUrl(targetUrl)) return targetUrl
        val targetHostPort = runCatching {
            val u = URI(targetUrl.trim())
            val p = if (u.port > 0) u.port else if (u.scheme.equals("https", true) || u.scheme.equals("wss", true)) 443 else 80
            "${u.host}:$p"
        }.getOrNull() ?: return targetUrl

        val existing = Tsnetbridge.localProxyUrl().orEmpty()
        if (existing.isNotBlank()) {
            if (lastTarget != targetHostPort) {
                Tsnetbridge.setTarget(targetHostPort)
                lastTarget = targetHostPort
            }
            return existing
        }

        val stateDir = File(context.filesDir, "tsnet").apply { mkdirs() }
        val host = prefs.tsnetHostname.ifBlank { "argo-admin" }
        Tsnetbridge.start(stateDir.absolutePath, host, prefs.tsnetAuthKey, targetHostPort)
        lastTarget = targetHostPort
        return Tsnetbridge.localProxyUrl().ifBlank { targetUrl }
    }

    fun resolveHttpBase(context: Context, prefs: AdminPrefs, baseUrl: String): String {
        if (!prefs.tsnetEnabled || !isTailscaleUrl(baseUrl)) return baseUrl.trimEnd('/')
        return runCatching { startIfNeeded(context, prefs, baseUrl) }.getOrDefault(baseUrl).trimEnd('/')
    }

    fun resolveWsUrl(context: Context, prefs: AdminPrefs): String {
        val base = resolveHttpBase(context, prefs, prefs.serverUrl)
        return when {
            base.startsWith("https://") -> "wss://" + base.removePrefix("https://") + "/ws/client"
            base.startsWith("http://") -> "ws://" + base.removePrefix("http://") + "/ws/client"
            else -> "ws://$base/ws/client"
        }
    }

    fun statusJson(): JSONObject =
        runCatching { JSONObject(Tsnetbridge.statusJson()) }.getOrDefault(JSONObject().put("state", "stopped"))

    fun stop() {
        runCatching { Tsnetbridge.stop() }
        lastTarget = ""
    }
}
