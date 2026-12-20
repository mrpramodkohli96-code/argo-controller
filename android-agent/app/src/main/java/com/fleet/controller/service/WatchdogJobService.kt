package com.fleet.controller.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.fleet.controller.data.AgentPrefs

class WatchdogJobService : JobService() {

    companion object {
        private const val JOB_ID = 4401

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            val comp = ComponentName(context, WatchdogJobService::class.java)
            val job = JobInfo.Builder(JOB_ID, comp)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setPeriodic(15 * 60 * 1000L)
                .build()
            runCatching { scheduler.schedule(job) }
        }
    }

    override fun onStartJob(params: JobParameters?): Boolean {
        val prefs = AgentPrefs(this)
        if (prefs.isPaired && !AgentService.isRunning) {
            AgentService.start(this)
        }
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}
