package com.fleet.controller.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.util.LinkedList

class AgentNotificationService : NotificationListenerService() {

    companion object {
        @Volatile
        var instance: AgentNotificationService? = null

        private const val MAX_SOCIAL_HISTORY = 200
        private val socialLock = Any()
        private val socialHistory = LinkedList<JSONObject>()
        private val lastFingerprints = LinkedList<String>()

        private val SOCIAL_APPS = mapOf(
            "com.whatsapp" to "WhatsApp",
            "com.whatsapp.w4b" to "WhatsApp Business",
            "org.telegram.messenger" to "Telegram",
            "org.telegram.messenger.web" to "Telegram",
            "org.thunderdog.challegram" to "Telegram X",
            "com.instagram.android" to "Instagram",
            "com.facebook.orca" to "Messenger",
            "com.facebook.katana" to "Facebook",
            "com.snapchat.android" to "Snapchat",
            "org.thoughtcrime.securesms" to "Signal",
            "com.discord" to "Discord",
            "com.Slack" to "Slack",
            "com.twitter.android" to "X",
            "com.google.android.gm" to "Gmail",
            "com.linkedin.android" to "LinkedIn",
            "com.microsoft.teams" to "Teams",
            "jp.naver.line.android" to "LINE",
            "com.viber.voip" to "Viber"
        )

        fun getSocialMessagesStatic(): JSONArray {
            val arr = JSONArray()
            synchronized(socialLock) {
                for (item in socialHistory) arr.put(item)
            }
            return arr
        }

        fun clearSocialMessagesStatic() {
            synchronized(socialLock) {
                socialHistory.clear()
                lastFingerprints.clear()
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        // Backfill currently active social notifications
        runCatching {
            activeNotifications?.forEach { captureIfSocial(it, emitLive = false) }
        }
    }

    override fun onListenerDisconnected() {
        instance = null
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn != null) captureIfSocial(sbn, emitLive = true)
    }

    private fun captureIfSocial(sbn: StatusBarNotification, emitLive: Boolean) {
        val pkg = sbn.packageName ?: return
        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val appLabel = SOCIAL_APPS[pkg]
            ?: if (notif.category == Notification.CATEGORY_MESSAGE || notif.category == Notification.CATEGORY_SOCIAL) {
                pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
            } else {
                return
            }

        val extras = notif.extras ?: return
        val title = extras.getCharSequence("android.title")?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence("android.bigText")?.toString()?.trim().orEmpty()
        val shortText = extras.getCharSequence("android.text")?.toString()?.trim().orEmpty()
        val body = bigText.ifBlank { shortText }
        if (title.isBlank() && body.isBlank()) return
        if (body.matches(Regex("^\\d+ new messages?.*", RegexOption.IGNORE_CASE))) return

        val subText = extras.getCharSequence("android.subText")?.toString()?.trim().orEmpty()
        val fp = "$pkg|$title|$body|${sbn.postTime / 3000L}"
        val entry = JSONObject().apply {
            put("key", sbn.key)
            put("package", pkg)
            put("app", appLabel)
            put("sender", title.ifBlank { appLabel })
            put("group", subText)
            put("text", body)
            put("post_time", sbn.postTime / 1000L)
        }

        synchronized(socialLock) {
            if (lastFingerprints.contains(fp)) return
            lastFingerprints.addFirst(fp)
            if (lastFingerprints.size > 80) lastFingerprints.removeLast()
            socialHistory.addFirst(entry)
            while (socialHistory.size > MAX_SOCIAL_HISTORY) socialHistory.removeLast()
        }

        if (emitLive) {
            AgentService.sendSocialMessage(entry)
        }
    }

    fun getNotificationsJson(): JSONArray {
        val arr = JSONArray()
        val list: Array<StatusBarNotification> = runCatching { activeNotifications }.getOrNull() ?: return arr
        for (sbn in list) {
            val extras = sbn.notification?.extras
            val title = extras?.getCharSequence("android.title")?.toString() ?: ""
            val text = extras?.getCharSequence("android.text")?.toString() ?: ""
            arr.put(JSONObject().apply {
                put("key", sbn.key)
                put("package", sbn.packageName)
                put("app", SOCIAL_APPS[sbn.packageName] ?: sbn.packageName.substringAfterLast('.'))
                put("title", title)
                put("text", text)
                put("post_time", sbn.postTime / 1000L)
            })
        }
        return arr
    }

    fun getSocialMessagesJson(): JSONArray {
        // Also scan active notifications in case listener reconnected
        runCatching {
            activeNotifications?.forEach { captureIfSocial(it, emitLive = false) }
        }
        return getSocialMessagesStatic()
    }

    fun clearAll() {
        runCatching { cancelAllNotifications() }
    }
}
