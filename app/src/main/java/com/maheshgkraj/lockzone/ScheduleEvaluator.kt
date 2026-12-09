package com.maheshgkraj.lockzone

import java.util.Calendar
import java.util.Locale

object ScheduleEvaluator {

    fun isScheduleCurrentlyActive(prefs: LockPrefs): Boolean {
        if (!prefs.isScheduleEnabled) return false
        val cal = Calendar.getInstance()
        val nowMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val start = prefs.scheduleStartMinutes
        val end = prefs.scheduleEndMinutes

        return if (start <= end) {
            // Same-day window (e.g., 09:00 to 17:00)
            nowMinutes in start until end
        } else {
            // Overnight window (e.g., 23:00 to 06:00)
            nowMinutes >= start || nowMinutes < end
        }
    }

    fun isPackageLockedBySchedule(prefs: LockPrefs, pkg: String): Boolean {
        if (!isScheduleCurrentlyActive(prefs)) return false
        return prefs.getScheduledPackages().contains(pkg)
    }

    fun formatMinutes(totalMinutes: Int): String {
        val h24 = (totalMinutes / 60) % 24
        val m = totalMinutes % 60
        val amPm = if (h24 < 12) "AM" else "PM"
        val h12 = when {
            h24 == 0 -> 12
            h24 > 12 -> h24 - 12
            else -> h24
        }
        return String.format(Locale.US, "%02d:%02d %s", h12, m, amPm)
    }
}