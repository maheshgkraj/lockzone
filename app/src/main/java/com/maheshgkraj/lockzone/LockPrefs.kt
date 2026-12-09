package com.maheshgkraj.lockzone

import android.content.Context
import java.security.MessageDigest

class LockPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("lockzone_prefs", Context.MODE_PRIVATE)

    // Monetization Entitlements
    var isLifetimePro: Boolean
        get() = prefs.getBoolean("is_lifetime_pro", false)
        set(value) = prefs.edit().putBoolean("is_lifetime_pro", value).apply()

    var rewardedProExpiresAt: Long
        get() = prefs.getLong("rewarded_pro_expires_at", 0L)
        set(value) = prefs.edit().putLong("rewarded_pro_expires_at", value).apply()

    fun grantRewardedPro24Hours() {
        rewardedProExpiresAt = System.currentTimeMillis() + 24L * 60L * 60L * 1000L
    }

    fun hasProAccess(): Boolean =
        isLifetimePro || System.currentTimeMillis() < rewardedProExpiresAt

    fun hasMasterPin(): Boolean = prefs.getString("master_pin_hash", null) != null

    fun setMasterPin(pin: String) {
        prefs.edit().putString("master_pin_hash", hashText(pin)).apply()
    }

    fun verifyMasterPin(pin: String): Boolean {
        val saved = prefs.getString("master_pin_hash", null) ?: return false
        return saved == hashText(pin)
    }

    fun hasMasterPattern(): Boolean = prefs.getString("master_pattern_hash", null) != null

    fun setMasterPattern(patternSequence: String) {
        prefs.edit()
            .putString("master_pattern_hash", hashText(patternSequence))
            .putBoolean("use_pattern_lock", true)
            .apply()
    }

    fun verifyMasterPattern(patternSequence: String): Boolean {
        val saved = prefs.getString("master_pattern_hash", null) ?: return false
        return saved == hashText(patternSequence)
    }

    var isPatternLockEnabled: Boolean
        get() = prefs.getBoolean("use_pattern_lock", false) && hasMasterPattern()
        set(value) = prefs.edit().putBoolean("use_pattern_lock", value).apply()

    var isInvisiblePatternEnabled: Boolean
        get() = prefs.getBoolean("invisible_pattern_path", false)
        set(value) = prefs.edit().putBoolean("invisible_pattern_path", value).apply()

    fun hasDecoyPin(): Boolean = prefs.getString("decoy_pin_hash", null) != null

    fun setDecoyPin(pin: String) {
        prefs.edit().putString("decoy_pin_hash", hashText(pin)).apply()
    }

    fun clearDecoyPin() {
        prefs.edit().remove("decoy_pin_hash").apply()
    }

    fun verifyDecoyPin(pin: String): Boolean {
        val saved = prefs.getString("decoy_pin_hash", null) ?: return false
        return saved == hashText(pin)
    }

    fun hasRecoveryQuestion(): Boolean =
        !prefs.getString("recovery_question", null).isNullOrBlank() &&
        !prefs.getString("recovery_answer_hash", null).isNullOrBlank()

    fun getRecoveryQuestion(): String =
        prefs.getString("recovery_question", "") ?: ""

    fun setRecoveryQuestion(question: String, answer: String) {
        val cleanQ = question.trim()
        val cleanA = answer.trim().lowercase()
        if (cleanQ.isEmpty() || cleanA.isEmpty()) return
        prefs.edit()
            .putString("recovery_question", cleanQ)
            .putString("recovery_answer_hash", hashText(cleanA))
            .apply()
    }

    fun verifyRecoveryAnswer(answer: String): Boolean {
        val saved = prefs.getString("recovery_answer_hash", null) ?: return false
        return saved == hashText(answer.trim().lowercase())
    }

    var isScheduleEnabled: Boolean
        get() = prefs.getBoolean("schedule_enabled", false)
        set(value) = prefs.edit().putBoolean("schedule_enabled", value).apply()

    var scheduleStartMinutes: Int
        get() = prefs.getInt("schedule_start_min", 9 * 60)
        set(value) = prefs.edit().putInt("schedule_start_min", value).apply()

    var scheduleEndMinutes: Int
        get() = prefs.getInt("schedule_end_min", 17 * 60)
        set(value) = prefs.edit().putInt("schedule_end_min", value).apply()

    fun getScheduledPackages(): Set<String> =
        prefs.getStringSet("scheduled_packages", emptySet())?.toSet() ?: emptySet()

    fun toggleScheduledPackage(pkg: String) {
        val current = getScheduledPackages().toMutableSet()
        if (current.contains(pkg)) current.remove(pkg) else current.add(pkg)
        prefs.edit().putStringSet("scheduled_packages", current).apply()
    }

    var isProtectionEnabled: Boolean
        get() = prefs.getBoolean("protection_enabled", false)
        set(value) = prefs.edit().putBoolean("protection_enabled", value).apply()

    var isAntiTamperEnabled: Boolean
        get() = prefs.getBoolean("anti_tamper_enabled", false)
        set(value) = prefs.edit().putBoolean("anti_tamper_enabled", value).apply()

    var isGuestModeActive: Boolean
        get() = prefs.getBoolean("guest_mode_active", false)
        set(value) = prefs.edit().putBoolean("guest_mode_active", value).apply()

    var isSafeSpaceActive: Boolean
        get() = prefs.getBoolean("safe_space_active", false)
        set(value) = prefs.edit().putBoolean("safe_space_active", value).apply()

    var isBiometricEnabled: Boolean
        get() = prefs.getBoolean("biometric_enabled", true)
        set(value) = prefs.edit().putBoolean("biometric_enabled", value).apply()

    var isIntruderSelfieEnabled: Boolean
        get() = prefs.getBoolean("intruder_selfie_enabled", false)
        set(value) = prefs.edit().putBoolean("intruder_selfie_enabled", value).apply()

    var isNotificationShieldEnabled: Boolean
        get() = prefs.getBoolean("notif_shield_enabled", true)
        set(value) = prefs.edit().putBoolean("notif_shield_enabled", value).apply()

    var isCalculatorDisguised: Boolean
        get() = prefs.getBoolean("calc_disguise_enabled", false)
        set(value) = prefs.edit().putBoolean("calc_disguise_enabled", value).apply()

    var relockTimeoutMs: Long
        get() = prefs.getLong("relock_timeout_ms", 0L)
        set(value) = prefs.edit().putLong("relock_timeout_ms", value).apply()

    fun getLockedPackages(): Set<String> =
        prefs.getStringSet("locked_packages", emptySet())?.toSet() ?: emptySet()

    fun toggleLockedPackage(pkg: String) {
        val current = getLockedPackages().toMutableSet()
        if (current.contains(pkg)) current.remove(pkg) else current.add(pkg)
        prefs.edit().putStringSet("locked_packages", current).apply()
    }

    fun getGuestPackages(): Set<String> =
        prefs.getStringSet("guest_packages", emptySet())?.toSet() ?: emptySet()

    fun toggleGuestPackage(pkg: String) {
        val current = getGuestPackages().toMutableSet()
        if (current.contains(pkg)) current.remove(pkg) else current.add(pkg)
        prefs.edit().putStringSet("guest_packages", current).apply()
    }

    fun getSafeSpacePackages(): Set<String> =
        prefs.getStringSet("safe_space_packages", emptySet())?.toSet() ?: emptySet()

    fun toggleSafeSpacePackage(pkg: String) {
        val current = getSafeSpacePackages().toMutableSet()
        if (current.contains(pkg)) current.remove(pkg) else current.add(pkg)
        prefs.edit().putStringSet("safe_space_packages", current).apply()
    }

    fun getMindfulPackages(): Set<String> =
        prefs.getStringSet("mindful_packages", emptySet())?.toSet() ?: emptySet()

    fun toggleMindfulPackage(pkg: String) {
        val current = getMindfulPackages().toMutableSet()
        if (current.contains(pkg)) current.remove(pkg) else current.add(pkg)
        prefs.edit().putStringSet("mindful_packages", current).apply()
    }

    fun getTrustedWifiSsids(): Set<String> =
        prefs.getStringSet("trusted_wifis", emptySet())?.toSet() ?: emptySet()

    fun addTrustedWifi(ssid: String) {
        val clean = ssid.trim().removeSurrounding("\"")
        if (clean.isEmpty()) return
        val current = getTrustedWifiSsids().toMutableSet()
        current.add(clean)
        prefs.edit().putStringSet("trusted_wifis", current).apply()
    }

    fun removeTrustedWifi(ssid: String) {
        val current = getTrustedWifiSsids().toMutableSet()
        current.remove(ssid)
        prefs.edit().putStringSet("trusted_wifis", current).apply()
    }

    private fun hashText(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}