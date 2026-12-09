package com.maheshgkraj.lockzone

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class LockMonitorService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var monitorJob: Job? = null
    private lateinit var prefs: LockPrefs
    private var lastForegroundPkg: String? = null

    companion object {
        const val CHANNEL_ID = "lockzone_protection_channel"
        const val NOTIF_ID = 1001
        private val unlockedTimestamps = ConcurrentHashMap<String, Long>()
        @Volatile var isOverlayShowing: Boolean = false

        private val TAMPER_PACKAGES = setOf(
            "com.android.settings",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller"
        )

        fun markAppUnlocked(pkg: String) {
            unlockedTimestamps[pkg] = System.currentTimeMillis()
        }

        fun clearAllUnlocks() {
            unlockedTimestamps.clear()
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                clearAllUnlocks()
                lastForegroundPkg = null
                isOverlayShowing = false
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = LockPrefs(this)
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())
        registerReceiver(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        startMonitoringLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateNotification()
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (prefs.isProtectionEnabled) {
            val restartIntent = Intent(applicationContext, LockMonitorService::class.java)
            val pi = PendingIntent.getService(
                applicationContext,
                1,
                restartIntent,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
            )
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 1000L, pi)
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun startMonitoringLoop() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager

            while (isActive) {
                if (pm.isInteractive && prefs.isProtectionEnabled && !isOverlayShowing) {
                    val currentPkg = detectTopPackage(usm)
                    if (!currentPkg.isNullOrBlank() && currentPkg != packageName) {
                        if (currentPkg != lastForegroundPkg) {
                            if (prefs.relockTimeoutMs == 0L && lastForegroundPkg != null) {
                                unlockedTimestamps.remove(lastForegroundPkg)
                            }
                            lastForegroundPkg = currentPkg
                            evaluateAndLockIfNeeded(currentPkg)
                        }
                    }
                }
                delay(300L)
            }
        }
    }

    private fun detectTopPackage(usm: UsageStatsManager): String? {
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(now - 3000L, now)
        val event = UsageEvents.Event()
        var topPkg: String? = lastForegroundPkg
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                topPkg = event.packageName
            }
        }
        return topPkg
    }

    private fun evaluateAndLockIfNeeded(targetPkg: String) {
        if (prefs.isSafeSpaceActive) {
            val allowedSafe = prefs.getSafeSpacePackages()
            if (allowedSafe.contains(targetPkg)) return
            val safeIntent = Intent(this, SafeSpaceActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            startActivity(safeIntent)
            return
        }

        val isTamperProtected = prefs.isAntiTamperEnabled && TAMPER_PACKAGES.contains(targetPkg)
        val isScheduledLock = ScheduleEvaluator.isPackageLockedBySchedule(prefs, targetPkg)
        val isMindful = prefs.getMindfulPackages().contains(targetPkg)
        val isGuest = prefs.isGuestModeActive

        val requiresPinLock = when {
            isTamperProtected -> true
            isScheduledLock -> true
            isGuest -> prefs.getGuestPackages().contains(targetPkg) || prefs.getLockedPackages().contains(targetPkg)
            !prefs.getLockedPackages().contains(targetPkg) -> false
            ZoneEvaluator.isInTrustedZone(this, prefs) -> false
            else -> true
        }

        if (!requiresPinLock && !isMindful) return

        val lastUnlock = unlockedTimestamps[targetPkg]
        if (lastUnlock != null) {
            val timeout = prefs.relockTimeoutMs
            if (timeout == -1L) return
            if (timeout > 0L && (System.currentTimeMillis() - lastUnlock) < timeout) return
        }

        isOverlayShowing = true
        val lockIntent = Intent(this, LockOverlayActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            putExtra(LockOverlayActivity.EXTRA_TARGET_PKG, targetPkg)
            putExtra(LockOverlayActivity.EXTRA_MINDFUL_PAUSE, isMindful && !isTamperProtected)
            putExtra(LockOverlayActivity.EXTRA_PIN_REQUIRED, requiresPinLock)
        }
        startActivity(lockIntent)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "LockZone Active Protection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps LockZone monitoring active so locked apps stay protected."
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val statusText = when {
            prefs.isSafeSpaceActive -> "Kid-Safe Space ACTIVE • Restricted launcher"
            prefs.isGuestModeActive -> "Guest Hand-Over Mode ACTIVE • Sensitive apps locked"
            ScheduleEvaluator.isScheduleCurrentlyActive(prefs) -> "Scheduled Focus Lock ACTIVE"
            ZoneEvaluator.isInTrustedZone(this, prefs) -> "Trusted Wi-Fi Zone • Auto-unlocked"
            else -> "Smart App Protection Active"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("LockZone")
            .setContentText(statusText)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification())
    }

    override fun onDestroy() {
        unregisterReceiver(screenReceiver)
        monitorJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}