package com.maheshgkraj.lockzone

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.text.TextUtils
import androidx.core.app.NotificationCompat

class NotificationShieldService : NotificationListenerService() {

    companion object {
        const val SHIELD_CHANNEL_ID = "lockzone_notif_shield_channel"

        fun isNotificationAccessEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val myComponent = ComponentName(context, NotificationShieldService::class.java).flattenToString()
            return flat.split(":").any {
                TextUtils.equals(it, myComponent) || it.contains(context.packageName)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notificationSbn = sbn ?: return
        val pkg = notificationSbn.packageName ?: return
        if (pkg == packageName || notificationSbn.isOngoing) return

        val prefs = LockPrefs(this)
        if (!prefs.isProtectionEnabled || !prefs.isNotificationShieldEnabled) return

        val shouldShield = when {
            prefs.isSafeSpaceActive -> !prefs.getSafeSpacePackages().contains(pkg)
            prefs.isGuestModeActive -> prefs.getGuestPackages().contains(pkg) || prefs.getLockedPackages().contains(pkg)
            ZoneEvaluator.isInTrustedZone(this, prefs) -> false
            else -> prefs.getLockedPackages().contains(pkg)
        }

        if (!shouldShield) return

        try {
            cancelNotification(notificationSbn.key)
            postMaskedNotification(pkg)
        } catch (_: Exception) {
        }
    }

    private fun postMaskedNotification(sourcePkg: String) {
        val appLabel = try {
            val info = packageManager.getApplicationInfo(sourcePkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            "Protected App"
        }

        val openAppIntent = packageManager.getLaunchIntentForPackage(sourcePkg)
            ?: Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this,
            sourcePkg.hashCode(),
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val masked = NotificationCompat.Builder(this, SHIELD_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(appLabel)
            .setContentText("Protected notification • Tap to unlock & view")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(sourcePkg.hashCode(), masked)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                SHIELD_CHANNEL_ID,
                "Shielded App Notifications",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Replaces sensitive notification text from locked apps."
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }
}