package com.maheshgkraj.lockzone

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.work.Worker
import androidx.work.WorkerParameters

class ServiceWatchdogWorker(
    private val appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        val prefs = LockPrefs(appContext)
        if (prefs.isProtectionEnabled) {
            val intent = Intent(appContext, LockMonitorService::class.java)
            ContextCompat.startForegroundService(appContext, intent)
        }
        return Result.success()
    }
}
