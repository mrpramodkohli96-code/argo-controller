package com.argo.admin.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

class ArgoApi(private val context: Context, private val prefs: AdminPrefs) {

    val http: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(10, TimeUnit.SECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val wsClient: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(10, TimeUnit.SECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    fun requestJson(
        method: String,
        path: String,
        body: JSONObject? = null,
        baseUrlOverride: String? = null,
        withAuth: Boolean = true
    ): JSONObject {
        val rawBase = (baseUrlOverride ?: prefs.serverUrl).trim().trimEnd('/')
        if (rawBase.isBlank()) throw IllegalStateException("Server URL is not set")
        val base = TsnetBridge.resolveHttpBase(context, prefs, rawBase)
        val builder = Request.Builder().url("$base$path")
        if (withAuth && prefs.authToken.isNotBlank()) {
            builder.header("Authorization", "Bearer ${prefs.authToken}")
        }
        val reqBody = body?.toString()?.toRequestBody(jsonMedia)
            ?: if (method in listOf("POST", "PUT", "PATCH")) "{}".toRequestBody(jsonMedia) else null

        when (method.uppercase()) {
            "GET" -> builder.get()
            "DELETE" -> if (reqBody != null) builder.delete(reqBody) else builder.delete()
            "POST" -> builder.post(reqBody!!)
            "PUT" -> builder.put(reqBody!!)
            "PATCH" -> builder.patch(reqBody!!)
            else -> builder.method(method.uppercase(), reqBody)
        }

        http.newCall(builder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: JSONObject()
            if (!resp.isSuccessful) {
                val msg = obj.optString("detail").ifBlank { obj.optString("error") }
                    .ifBlank { "HTTP ${resp.code}" }
                throw IllegalStateException(msg)
            }
            return obj
        }
    }

    fun uploadUri(
        path: String,
        fileUri: Uri,
        extraFields: Map<String, String> = emptyMap(),
        fallbackName: String = "upload.bin"
    ): JSONObject {
        val rawBase = prefs.serverUrl.trim().trimEnd('/')
        if (rawBase.isBlank()) throw IllegalStateException("Server URL is not set")
        val base = TsnetBridge.resolveHttpBase(context, prefs, rawBase)
        val name = resolveFileName(fileUri) ?: fallbackName
        val mime = context.contentResolver.getType(fileUri) ?: "application/octet-stream"
        val bytes = context.contentResolver.openInputStream(fileUri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Could not read selected file")

        val mp = MultipartBody.Builder().setType(MultipartBody.FORM)
        for ((k, v) in extraFields) {
            mp.addFormDataPart(k, v)
        }
        mp.addFormDataPart("file", name, bytes.toRequestBody(mime.toMediaTypeOrNull()))

        val req = Request.Builder()
            .url("$base$path")
            .header("Authorization", "Bearer ${prefs.authToken}")
            .post(mp.build())
            .build()

        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: JSONObject()
            if (!resp.isSuccessful) {
                val msg = obj.optString("detail").ifBlank { obj.optString("error") }
                    .ifBlank { "HTTP ${resp.code}" }
                throw IllegalStateException(msg)
            }
            return obj
        }
    }

    fun downloadToDeviceDownloads(relativeUrl: String, filename: String, mime: String): String {
        val base = TsnetBridge.resolveHttpBase(context, prefs, prefs.serverUrl)
        val sep = if (relativeUrl.contains("?")) "&" else "?"
        val fullUrl = "$base$relativeUrl${sep}token=${Uri.encode(prefs.authToken)}&download=1"
        val req = Request.Builder().url(fullUrl).get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Download HTTP ${resp.code}")
            val bodyStream = resp.body?.byteStream() ?: throw IllegalStateException("Empty download")
            val safeName = filename.ifBlank { "argo_file_${System.currentTimeMillis()}" }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mime.ifBlank { "application/octet-stream" })
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/ArgoAdmin")
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Unable to create file in Downloads")
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    bodyStream.copyTo(out)
                } ?: throw IllegalStateException("Unable to write file")
                return "Downloads/ArgoAdmin/$safeName"
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "ArgoAdmin")
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, safeName)
                outFile.outputStream().use { out -> bodyStream.copyTo(out) }
                return outFile.absolutePath
            }
        }
    }

    fun resolveBestServerUrl(): String? {
        val candidates = prefs.allCandidateUrls()
        for (url in candidates) {
            if (checkHealth(url)) return url
        }
        if (prefs.discoverySecret.isNotBlank()) {
            val disc = DiscoveryClient.fetchLatestEndpoint(http, prefs.discoverySecret)
            if (disc != null) {
                val merged = (disc.localUrls + listOf(disc.publicUrl)).distinct()
                prefs.localUrlsCsv = disc.localUrls.joinToString(",")
                for (u in merged) {
                    if (checkHealth(u)) {
                        prefs.serverUrl = u
                        return u
                    }
                }
                if (disc.publicUrl.isNotBlank()) {
                    prefs.serverUrl = disc.publicUrl
                    return disc.publicUrl
                }
            }
        }
        return null
    }

    fun checkHealth(baseUrl: String): Boolean {
        val rawClean = baseUrl.trim().trimEnd('/')
        if (rawClean.isBlank()) return false
        val clean = TsnetBridge.resolveHttpBase(context, prefs, rawClean)
        return runCatching {
            val req = Request.Builder().url("$clean/api/health").get().build()
            val shortClient = http.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS).build()
            shortClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    fun connectWebSocket(
        onOpen: () -> Unit,
        onMessage: (JSONObject) -> Unit,
        onClosedOrFailed: (String) -> Unit
    ) {
        disconnectWebSocket()
        if (!prefs.isSignedIn) return
        val wsUrl = "${TsnetBridge.resolveWsUrl(context, prefs)}?token=${Uri.encode(prefs.authToken)}"
        val req = Request.Builder().url(wsUrl).build()
        webSocket = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onOpen()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
                onMessage(obj)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onClosedOrFailed("Closed ($code)")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onClosedOrFailed(t.message ?: t.javaClass.simpleName)
            }
        })
    }

    fun sendWsJson(obj: JSONObject): Boolean {
        return webSocket?.send(obj.toString()) == true
    }

    fun disconnectWebSocket() {
        runCatching { webSocket?.close(1000, "Client closed") }
        webSocket = null
    }

    private fun resolveFileName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    fun authUrl(relativePath: String): String {
        val base = TsnetBridge.resolveHttpBase(context, prefs, prefs.serverUrl)
        val sep = if (relativePath.contains("?")) "&" else "?"
        return "$base$relativePath${sep}token=${Uri.encode(prefs.authToken)}"
    }
}

fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    return List(length()) { optString(it) }.filter { it.isNotBlank() }
}
