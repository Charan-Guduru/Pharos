package com.vnrvjiet.attendancemonitor.data.repository

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.dao.AttendanceSnapshotDao
import com.vnrvjiet.attendancemonitor.data.local.dao.EduPrimeAttendanceDao
import com.vnrvjiet.attendancemonitor.data.local.dao.SubjectMappingDao
import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceSnapshotEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.EduPrimeAttendanceEntity
import com.vnrvjiet.attendancemonitor.data.model.EduPrimeAttendanceRecord
import com.vnrvjiet.attendancemonitor.util.NotificationHelper
import com.vnrvjiet.attendancemonitor.worker.AttendanceSyncWorker
import com.vnrvjiet.attendancemonitor.worker.BackgroundSyncPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.concurrent.TimeUnit

class SyncRepository(
    private val eduPrimeRepo: EduPrimeRepository,
    private val attendanceDao: EduPrimeAttendanceDao,
    private val mappingDao: SubjectMappingDao,
    private val notificationRepo: NotificationRepository,
    private val snapshotDao: AttendanceSnapshotDao,
    private val settingsRepo: SettingsRepository,
    private val context: Context? = null
) {
    private val TAG = "SyncRepository"
    val syncedAttendance: Flow<List<EduPrimeAttendanceEntity>> = attendanceDao.getAllAttendance()
    
    companion object {
        internal const val SYNC_LOG_TAG = "PharosSync"
        private const val SYNC_FAILURE_NOTIFICATION_ID = 999
        internal val coordinator = SyncCoordinator(log = { Log.i(SYNC_LOG_TAG, it) })
    }

    suspend fun performSync(source: SyncSource, workerAttempt: Int = 1): SyncOutcome = withContext(Dispatchers.IO) {
        val credentialsRevision = settingsRepo.syncCredentialsRevision
        var publishAttendanceUpdate: suspend () -> Unit = {}
        coordinator.run(
            source = source,
            autoEnabled = { settingsRepo.autoSync.value },
            lastSuccessAt = {
                maxOf(
                    settingsRepo.lastManualSyncAt.value,
                    settingsRepo.lastAutoSyncAt.value,
                    settingsRepo.lastStartupSyncAt.value
                )
            },
            recordSuccess = { timestamp ->
                when (source) {
                    SyncSource.MANUAL -> settingsRepo.setLastManualSyncAt(timestamp)
                    SyncSource.PERIODIC -> settingsRepo.setLastAutoSyncAt(timestamp)
                    SyncSource.STARTUP, SyncSource.CONNECTIVITY -> settingsRepo.setLastStartupSyncAt(timestamp)
                }
                settingsRepo.setLastVerified(timestamp)
            },
            refreshCache = {
                checkNetwork(source, workerAttempt)
                val retryAt = settingsRepo.portalRetryAtMillis
                if (retryAt > System.currentTimeMillis()) {
                    throw SyncException(SyncFailure.RATE_LIMITED, retryAtMillis = retryAt, deferred = true)
                }
                refreshCache { publishAttendanceUpdate = it }
            },
            verify = {
                context?.let { VerificationEngine(AppDatabase.getDatabase(it), it).run() }
            },
            skipAutomaticWork = {
                if (source == SyncSource.PERIODIC && settingsRepo.isBackgroundAuthenticationPaused) {
                    SyncSkipReason.AUTHENTICATION_PAUSED
                } else null
            },
            onComplete = { outcome ->
                handleSyncCompletion(source, workerAttempt, credentialsRevision, outcome)
                if (outcome is SyncOutcome.Success) publishAttendanceUpdate()
            }
        )
    }

    private suspend fun handleSyncCompletion(
        source: SyncSource,
        workerAttempt: Int,
        credentialsRevision: Long,
        outcome: SyncOutcome
    ) {
        fun notificationDecision(decision: String) {
            Log.i(SYNC_LOG_TAG, "source=$source attempt_number=$workerAttempt phase=notification decision=$decision")
        }

        when (outcome) {
            is SyncOutcome.Success -> {
                settingsRepo.clearBackgroundSyncFailure()
                val cleared = notificationRepo.clearSyncFailures()
                context?.let { NotificationManagerCompat.from(it).cancel(SYNC_FAILURE_NOTIFICATION_ID) }
                if (cleared > 0) notificationDecision("resolved")
            }
            is SyncOutcome.Failed -> {
                outcome.retryAtMillis?.let { retryAt ->
                    settingsRepo.portalRetryAtMillis = maxOf(settingsRepo.portalRetryAtMillis, retryAt)
                }
                if (source != SyncSource.PERIODIC) return
                if (outcome.deferred) {
                    notificationDecision("silent")
                    return
                }

                val decision = BackgroundSyncPolicy.decide(outcome, workerAttempt)
                if (outcome.category == SyncFailure.AUTHENTICATION) {
                    if (credentialsRevision != settingsRepo.syncCredentialsRevision) {
                        notificationDecision("superseded_credentials")
                        return
                    }
                    settingsRepo.pauseBackgroundAuthentication(credentialsRevision)
                }
                val consecutiveFailures = settingsRepo.recordBackgroundSyncFailure(outcome.category)

                if (!BackgroundSyncPolicy.shouldNotify(decision, consecutiveFailures)) {
                    notificationDecision("silent")
                    return
                }

                val message = outcome.category.message
                if (notificationRepo.recordSyncFailure(message)) {
                    context?.let {
                        NotificationHelper.showNotification(it, "Synchronization Failed", message, SYNC_FAILURE_NOTIFICATION_ID)
                    }
                    notificationDecision("recorded")
                } else {
                    notificationDecision("deduplicated")
                }
            }
            is SyncOutcome.Skipped -> Unit
        }
    }

    private fun checkNetwork(source: SyncSource, workerAttempt: Int) {
        val manager = context?.getSystemService(ConnectivityManager::class.java) ?: return
        val active = manager.activeNetwork
        val validated = active?.let(manager::getNetworkCapabilities)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val state = when {
            active == null -> "none"
            validated -> "validated"
            else -> "unvalidated"
        }
        Log.i(SYNC_LOG_TAG, "source=$source attempt_number=$workerAttempt phase=network eligibility=$state")
        if (active == null || (source == SyncSource.PERIODIC && !validated)) {
            throw SyncException(SyncFailure.NO_INTERNET)
        }
    }

    private suspend fun refreshCache(onCommittedUpdate: (suspend () -> Unit) -> Unit): Boolean {
        val user = settingsRepo.getUsername()
        val pass = settingsRepo.getPassword()
        val dob = settingsRepo.getDob()
        if (user.isEmpty() || pass.isEmpty()) throw SyncException(SyncFailure.MISSING_CREDENTIALS)

        val incoming = eduPrimeRepo.fetchAttendance(user, pass, dob)
        val remoteRecords = incoming.records
        val previous = attendanceDao.getAllAttendanceList()
        val database = context?.let(AppDatabase::getDatabase)
        val semesters = database?.let(::SemesterRepository)
        when (semesters?.assess(incoming, previous)) {
            SemesterDecision.REVIEW -> throw SyncDeferred(SyncSkipReason.SEMESTER_REVIEW)
            SemesterDecision.KEEP_CACHE -> throw SyncDeferred(SyncSkipReason.INCOMPLETE_SUBJECT_SET)
            else -> Unit
        }
        val timestamp = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val day = AttendanceDay.at(timestamp, zone)
        val entities = remoteRecords.map { remote ->
            EduPrimeAttendanceEntity(
                subjectCode = remote.subjectCode,
                subjectName = remote.subjectName,
                conductedClasses = remote.conductedClasses,
                attendedClasses = remote.attendedClasses,
                attendancePercentage = remote.attendancePercentage,
                lastSyncedAt = timestamp
            )
        }

        val baseline = ensureDailyBaseline(day, previous)
        if (previous.isEmpty()) {
            saveDailyBaseline(DailyAttendanceBaseline.capture(day, entities).copy(generation = baseline.generation), "initialize_first_sync")
        } else if (baseline.cacheTimestamp >= timestamp) {
            saveDailyBaseline(baseline.copy(cacheTimestamp = timestamp - 1), "clock_adjustment")
        }

        var hasMissingMappings = false
        val updateVerificationAndCache: suspend () -> Unit = {
            val snapshots = snapshotDao.getAllSnapshotsList()
            if (snapshots.isEmpty() || AttendanceDay.at(snapshots.first().lastUpdated, zone) != day) {
                val verificationBaseline = previous.ifEmpty { entities }.map { entry ->
                    AttendanceSnapshotEntity(
                        entry.subjectCode, entry.conductedClasses, entry.attendedClasses, entry.lastSyncedAt
                    )
                }
                snapshotDao.updateSnapshot(verificationBaseline)
            }
            attendanceDao.syncAttendance(entities)
            database?.let {
                SubjectMappingRepository(it).reconcile(previous.associate { row -> row.subjectCode to row.subjectName })
            }
            semesters?.recordActivePortalId(incoming.semesterId)
            val mappedCodes = mappingDao.getAllMappingsList().map { it.subjectCode }.toSet()
            hasMissingMappings = remoteRecords.any { it.subjectCode !in mappedCodes }
        }
        context?.let { AppDatabase.getDatabase(it).withTransaction { updateVerificationAndCache() } }
            ?: updateVerificationAndCache()

        val oldByCode = previous.associateBy { it.subjectCode }
        val newlyChanged = remoteRecords.filter { remote ->
            oldByCode[remote.subjectCode]?.let {
                it.conductedClasses != remote.conductedClasses || it.attendedClasses != remote.attendedClasses
            } == true
        }
        if (newlyChanged.isNotEmpty() && settingsRepo.eduPrimeUpdates.value) {
            onCommittedUpdate { sendAttendanceUpdateNotification(newlyChanged, previous) }
        }
        return hasMissingMappings
    }

    /**
     * Sends a notification for attendance updates detected on EduPrime.
     */
    private suspend fun sendAttendanceUpdateNotification(
        newlyChanged: List<EduPrimeAttendanceRecord>,
        lastSyncedData: List<EduPrimeAttendanceEntity>
    ) {
        if (newlyChanged.isEmpty()) return

        val mappings = mappingDao.getAllMappings().first()
        val mappingMap = mappings.associate { it.subjectCode to it.subjectName }

        val title = "Attendance Updated"
        val message = if (newlyChanged.size == 1) {
            val remote = newlyChanged.first()
            val last = lastSyncedData.find { it.subjectCode == remote.subjectCode }
            val subjectName = mappingMap[remote.subjectCode] ?: remote.subjectName ?: remote.subjectCode
            
            if (last != null && remote.conductedClasses == last.conductedClasses + 1) {
                if (remote.attendedClasses == last.attendedClasses + 1) {
                    "$subjectName: Attendance marked Present"
                } else if (remote.attendedClasses == last.attendedClasses) {
                    "$subjectName: Attendance marked Absent"
                } else {
                    "Attendance has been published for $subjectName."
                }
            } else {
                "Attendance has been published for $subjectName."
            }
        } else {
            "Attendance has been updated for ${newlyChanged.size} subjects on EduPrime."
        }

        notificationRepo.addNotification(title, message, "EDUPRIME_UPDATE")

        context?.let {
            NotificationHelper.showNotification(it, title, message, 1001)
        }
    }

    internal suspend fun rolloverDailyComparison() = withContext(Dispatchers.IO) {
        coordinator.withExclusiveAccess {
            ensureDailyBaseline(AttendanceDay.at(), attendanceDao.getAllAttendanceList())
        }
    }

    internal suspend fun acknowledgeChanges(expectedDay: AttendanceDay, expectedCacheTimestamp: Long) =
        withContext(Dispatchers.IO) {
            coordinator.withExclusiveAccess {
                val current = attendanceDao.getAllAttendanceList()
                val day = AttendanceDay.at()
                val baseline = ensureDailyBaseline(day, current)
                val acknowledged = DailyAttendanceBaseline.acknowledge(expectedDay, expectedCacheTimestamp, day, current)
                if (acknowledged != null) {
                    saveDailyBaseline(acknowledged.copy(generation = baseline.generation), "acknowledged")
                } else {
                    Log.i(SYNC_LOG_TAG, "phase=daily_comparison decision=skip reason=stale_acknowledgment")
                }
            }
        }

    private suspend fun ensureDailyBaseline(
        day: AttendanceDay,
        cache: List<EduPrimeAttendanceEntity>
    ): DailyAttendanceBaseline {
        val existing = settingsRepo.dailyAttendanceBaseline.value
        val generation = context?.let { AppDatabase.getDatabase(it).semesterDao().getState()?.generation } ?: 0L
        val matching = existing?.takeIf { it.generation == generation }
        val current = DailyAttendanceBaseline.forDay(matching, day, cache).copy(generation = generation)
        if (existing == current) {
            Log.i(SYNC_LOG_TAG, "phase=daily_comparison decision=skip reason=same_day")
            return current
        }

        val reason = if (existing == null) "initialize_or_recover" else "day_or_timezone_changed"
        Log.i(SYNC_LOG_TAG, "phase=daily_comparison decision=rollover reason=$reason stale_comparison=invalidated")
        return current.also { saveDailyBaseline(it, reason) }
    }

    private fun saveDailyBaseline(baseline: DailyAttendanceBaseline, reason: String) {
        val saved = settingsRepo.saveDailyAttendanceBaseline(baseline)
        Log.i(SYNC_LOG_TAG, "phase=daily_comparison reason=$reason baseline_update=${if (saved) "committed" else "failed"}")
        check(saved) { "Unable to persist daily attendance comparison" }
    }

    /**
     * Ensures the periodic background worker is scheduled if enabled.
     */
    suspend fun initializeBackgroundWorker() {
        val enabled = settingsRepo.autoSync.first()
        if (!enabled) {
            Log.d(TAG, "Background worker check: Disabled in settings")
            return
        }

        context?.let { ctx ->
            val workManager = WorkManager.getInstance(ctx)
            
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val syncRequest = PeriodicWorkRequestBuilder<AttendanceSyncWorker>(1, TimeUnit.HOURS)
                .setConstraints(constraints)
                .addTag("AttendanceSync")
                .build()

            workManager.enqueueUniquePeriodicWork(
                "AttendanceSync",
                ExistingPeriodicWorkPolicy.KEEP,
                syncRequest
            )
            Log.i(TAG, "Background worker initialization check complete (KEEP policy used)")
        }
    }
}
