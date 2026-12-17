package com.vnrvjiet.attendancemonitor.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.vnrvjiet.attendancemonitor.util.SecurePreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository private constructor(context: Context) {
    private val prefs = SecurePreferences.getPrefs(context)
    
    companion object {
        @Volatile
        private var INSTANCE: SettingsRepository? = null

        fun getInstance(context: Context): SettingsRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SettingsRepository(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val _autoSync = MutableStateFlow(prefs.getBoolean("auto_sync", true))
    val autoSync: StateFlow<Boolean> = _autoSync.asStateFlow()

    private val _attendanceAlerts = MutableStateFlow(prefs.getBoolean("alerts_attendance", true))
    val attendanceAlerts: StateFlow<Boolean> = _attendanceAlerts.asStateFlow()

    private val _milestoneAlerts = MutableStateFlow(prefs.getBoolean("alerts_milestone", true))
    val milestoneAlerts: StateFlow<Boolean> = _milestoneAlerts.asStateFlow()

    private val _mismatchAlerts = MutableStateFlow(prefs.getBoolean("alerts_mismatch", true))
    val mismatchAlerts: StateFlow<Boolean> = _mismatchAlerts.asStateFlow()

    private val _eduPrimeUpdates = MutableStateFlow(prefs.getBoolean("eduprime_updates", false))
    val eduPrimeUpdates: StateFlow<Boolean> = _eduPrimeUpdates.asStateFlow()

    private val _showAttendancePercentage = MutableStateFlow(prefs.getBoolean("show_attendance_percentage", false))
    val showAttendancePercentage: StateFlow<Boolean> = _showAttendancePercentage.asStateFlow()

    private val _theme = MutableStateFlow(prefs.getString("app_theme", "System") ?: "System")
    val theme: StateFlow<String> = _theme.asStateFlow()

    private val comparisonGson = Gson()
    private val _dailyAttendanceBaseline = MutableStateFlow(readDailyAttendanceBaseline())
    internal val dailyAttendanceBaseline = _dailyAttendanceBaseline.asStateFlow()
    
    // Non-Flow flag. This is transient and only true DURING the execution block of a backup restore.
    var isRestoringBackup: Boolean
        get() = prefs.getBoolean("is_restoring_backup", false)
        set(value) = prefs.edit().putBoolean("is_restoring_backup", value).apply()

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { sharedPrefs, key ->
        when (key) {
            "auto_sync" -> _autoSync.value = sharedPrefs.getBoolean(key, true)
            "alerts_attendance" -> _attendanceAlerts.value = sharedPrefs.getBoolean(key, true)
            "alerts_milestone" -> _milestoneAlerts.value = sharedPrefs.getBoolean(key, true)
            "alerts_mismatch" -> _mismatchAlerts.value = sharedPrefs.getBoolean(key, true)
            "eduprime_updates" -> _eduPrimeUpdates.value = sharedPrefs.getBoolean(key, false)
            "show_attendance_percentage" -> _showAttendancePercentage.value = sharedPrefs.getBoolean(key, false)
            "app_theme" -> _theme.value = sharedPrefs.getString(key, "System") ?: "System"
            "last_verified" -> _lastVerified.value = sharedPrefs.getLong(key, 0L)
            "last_backup_at" -> _lastBackupAt.value = sharedPrefs.getLong(key, 0L)
            "last_auto_sync_at" -> _lastAutoSyncAt.value = sharedPrefs.getLong(key, 0L)
            "last_manual_sync_at" -> _lastManualSyncAt.value = sharedPrefs.getLong(key, 0L)
            "last_startup_sync_at" -> _lastStartupSyncAt.value = sharedPrefs.getLong(key, 0L)
            "last_update_prompt_at" -> _lastUpdatePromptAt.value = sharedPrefs.getLong(key, 0L)
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    private val _lastVerified = MutableStateFlow(prefs.getLong("last_verified", 0L))
    val lastVerified: StateFlow<Long> = _lastVerified.asStateFlow()

    private val _lastBackupAt = MutableStateFlow(prefs.getLong("last_backup_at", 0L))
    val lastBackupAt: StateFlow<Long> = _lastBackupAt.asStateFlow()

    private val _lastAutoSyncAt = MutableStateFlow(prefs.getLong("last_auto_sync_at", 0L))
    val lastAutoSyncAt: StateFlow<Long> = _lastAutoSyncAt.asStateFlow()

    private val _lastManualSyncAt = MutableStateFlow(prefs.getLong("last_manual_sync_at", 0L))
    val lastManualSyncAt: StateFlow<Long> = _lastManualSyncAt.asStateFlow()

    private val _lastStartupSyncAt = MutableStateFlow(prefs.getLong("last_startup_sync_at", 0L))
    val lastStartupSyncAt: StateFlow<Long> = _lastStartupSyncAt.asStateFlow()

    private val _lastUpdatePromptAt = MutableStateFlow(prefs.getLong("last_update_prompt_at", 0L))
    val lastUpdatePromptAt: StateFlow<Long> = _lastUpdatePromptAt.asStateFlow()

    fun getUsername(): String = prefs.getString("eduprime_user", "") ?: ""
    fun getPassword(): String = prefs.getString("eduprime_pass", "") ?: ""
    fun getDob(): String = prefs.getString("eduprime_dob", "") ?: ""

    fun saveCredentials(user: String, pass: String, dob: String = "") {
        val credentialsChanged = user != getUsername() || pass != getPassword() ||
            (dob.isNotEmpty() && dob != getDob())
        prefs.edit().apply {
            if (credentialsChanged) putLong("sync_credentials_revision", syncCredentialsRevision + 1)
            putString("eduprime_user", user)
            putString("eduprime_pass", pass)
            if (dob.isNotEmpty()) putString("eduprime_dob", dob)
            // Reset verification on credential change
            putLong("last_verified", 0L)
        }.apply()
        _lastVerified.value = 0L
    }

    internal val syncCredentialsRevision: Long
        get() = prefs.getLong("sync_credentials_revision", 0L)

    internal val isBackgroundAuthenticationPaused: Boolean
        get() = prefs.getLong("sync_rejected_credentials_revision", -1L) == syncCredentialsRevision

    internal fun pauseBackgroundAuthentication(revision: Long) {
        prefs.edit().putLong("sync_rejected_credentials_revision", revision).apply()
    }

    internal var portalRetryAtMillis: Long
        get() = prefs.getLong("sync_portal_retry_at", 0L)
        set(value) = prefs.edit().putLong("sync_portal_retry_at", value).apply()

    internal fun recordBackgroundSyncFailure(category: SyncFailure): Int {
        val count = if (prefs.getString("sync_background_failure_category", null) == category.name) {
            (prefs.getInt("sync_background_failure_count", 0) + 1).coerceAtMost(3)
        } else 1
        prefs.edit()
            .putString("sync_background_failure_category", category.name)
            .putInt("sync_background_failure_count", count)
            .apply()
        return count
    }

    internal fun clearBackgroundSyncFailure() {
        prefs.edit()
            .remove("sync_background_failure_category")
            .remove("sync_background_failure_count")
            .remove("sync_rejected_credentials_revision")
            .remove("sync_portal_retry_at")
            .apply()
    }

    fun setLastVerified(timestamp: Long) {
        prefs.edit().putLong("last_verified", timestamp).apply()
        _lastVerified.value = timestamp
    }

    fun setLastBackupAt(timestamp: Long) {
        prefs.edit().putLong("last_backup_at", timestamp).apply()
        _lastBackupAt.value = timestamp
    }

    fun setLastAutoSyncAt(timestamp: Long) {
        prefs.edit().putLong("last_auto_sync_at", timestamp).apply()
        _lastAutoSyncAt.value = timestamp
    }

    fun setLastManualSyncAt(timestamp: Long) {
        prefs.edit().putLong("last_manual_sync_at", timestamp).apply()
        _lastManualSyncAt.value = timestamp
    }

    fun setLastStartupSyncAt(timestamp: Long) {
        prefs.edit().putLong("last_startup_sync_at", timestamp).apply()
        _lastStartupSyncAt.value = timestamp
    }

    fun setLastUpdatePromptAt(timestamp: Long) {
        prefs.edit().putLong("last_update_prompt_at", timestamp).apply()
        _lastUpdatePromptAt.value = timestamp
    }

    fun setAutoSync(enabled: Boolean) {
        prefs.edit().putBoolean("auto_sync", enabled).apply()
        _autoSync.value = enabled
    }

    fun setAttendanceAlerts(enabled: Boolean) {
        prefs.edit().putBoolean("alerts_attendance", enabled).apply()
        _attendanceAlerts.value = enabled
    }

    fun setMilestoneAlerts(enabled: Boolean) {
        prefs.edit().putBoolean("alerts_milestone", enabled).apply()
        _milestoneAlerts.value = enabled
    }

    fun setMismatchAlerts(enabled: Boolean) {
        prefs.edit().putBoolean("alerts_mismatch", enabled).apply()
        _mismatchAlerts.value = enabled
    }

    fun setEduPrimeUpdates(enabled: Boolean) {
        prefs.edit().putBoolean("eduprime_updates", enabled).apply()
        _eduPrimeUpdates.value = enabled
    }

    fun setShowAttendancePercentage(enabled: Boolean) {
        prefs.edit().putBoolean("show_attendance_percentage", enabled).apply()
        _showAttendancePercentage.value = enabled
    }

    fun setTheme(theme: String) {
        prefs.edit().putString("app_theme", theme).apply()
        _theme.value = theme
    }

    private fun readDailyAttendanceBaseline(): DailyAttendanceBaseline? {
        val saved = prefs.getString("daily_attendance_baseline", null) ?: return null
        return try {
            comparisonGson.fromJson(saved, DailyAttendanceBaseline::class.java)
        } catch (_: JsonParseException) {
            null
        }
    }

    internal fun saveDailyAttendanceBaseline(baseline: DailyAttendanceBaseline): Boolean {
        val saved = prefs.edit()
            .putString("daily_attendance_baseline", comparisonGson.toJson(baseline))
            .remove("has_unviewed_changes")
            .commit()
        if (saved) _dailyAttendanceBaseline.value = baseline
        return saved
    }
}
