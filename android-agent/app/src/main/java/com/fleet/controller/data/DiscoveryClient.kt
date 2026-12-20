package com.fleet.controller.data

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class DiscoveredEndpoint(
    val publicUrl: String,
    val localUrls: List<String>,
    val timestamp: Long
)

object DiscoveryClient {
    private const val NTFY_BASE = "https://ntfy.sh"

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    fun topicForSecret(secretHex: String): String {
        val digest = sha256("$secretHex:topic".toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "fp-${hex.take(24)}"
    }

    private fun keystream(key: ByteArray, nonce: ByteArray, length: Int): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        var counter = 0
        while (offset < length) {
            val md = MessageDigest.getInstance("SHA-256")
            md.update(key)
            md.update(nonce)
            md.update(ByteBuffer.allocate(4).putInt(counter).array())
            val block = md.digest()
            val take = minOf(block.size, length - offset)
            System.arraycopy(block, 0, out, offset, take)
            offset += take
            counter++
        }
        return out
    }

    fun decryptPacket(secretHex: String, token: String): DiscoveredEndpoint? {
        val parts = token.trim().split(".")
        if (parts.size != 4 || parts[0] != "v1") return null
        val flags = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
        val nonce = runCatching { Base64.decode(parts[1], flags) }.getOrNull() ?: return null
        val cipher = runCatching { Base64.decode(parts[2], flags) }.getOrNull() ?: return null
        val sig = runCatching { Base64.decode(parts[3], flags) }.getOrNull() ?: return null

        val macKey = sha256("$secretHex:mac".toByteArray(Charsets.UTF_8))
        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(macKey, "HmacSHA256"))
            update("v1.".toByteArray(Charsets.UTF_8))
            update(nonce)
            update(cipher)
        }
        val expectedSig = mac.doFinal()
        if (!MessageDigest.isEqual(sig, expectedSig)) return null

        val encKey = sha256("$secretHex:enc".toByteArray(Charsets.UTF_8))
        val stream = keystream(encKey, nonce, cipher.size)
        val plain = ByteArray(cipher.size) { i -> (cipher[i].toInt() xor stream[i].toInt()).toByte() }
        val json = runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull() ?: return null
        val pubUrl = json.optString("public_url").trim().trimEnd('/')
        if (pubUrl.isBlank()) return null

        val locals = mutableListOf<String>()
        val arr = json.optJSONArray("local_urls")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val u = arr.optString(i).trim().trimEnd('/')
                if (u.isNotBlank()) locals.add(u)
            }
        }
        return DiscoveredEndpoint(pubUrl, locals, json.optLong("ts", 0L))
    }

    fun fetchLatestEndpoint(http: OkHttpClient, secretHex: String): DiscoveredEndpoint? {
        if (secretHex.isBlank()) return null
        val topic = topicForSecret(secretHex)
        val req = Request.Builder()
            .url("$NTFY_BASE/$topic/json?poll=1&since=all")
            .get()
            .build()
        val body = runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string().orEmpty()
            }
        }.getOrNull() ?: return null

        var latest: DiscoveredEndpoint? = null
        for (line in body.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val evt = runCatching { JSONObject(trimmed) }.getOrNull() ?: continue
            if (evt.optString("event") != "message") continue
            val decoded = decryptPacket(secretHex, evt.optString("message")) ?: continue
            if (latest == null || decoded.timestamp >= latest.timestamp) {
                latest = decoded
            }
        }
        return latest
    }
}
