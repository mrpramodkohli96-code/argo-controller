package com.fleet.controller.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fleet.controller.data.AgentPrefs
import com.fleet.controller.service.AgentService
import com.fleet.controller.service.WatchdogJobService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val allowed = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )
        if (action in allowed) {
            val prefs = AgentPrefs(context)
            if (prefs.isPaired) {
                WatchdogJobService.schedule(context)
                AgentService.start(context)
            }
        }
    }
}
