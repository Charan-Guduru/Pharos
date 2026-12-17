package com.vnrvjiet.attendancemonitor.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.repository.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class AttendanceSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val attemptNumber = runAttemptCount + 1
        fun log(fields: String) {
            Log.i(SyncRepository.SYNC_LOG_TAG, "source=PERIODIC attempt_number=$attemptNumber phase=worker $fields")
        }

        log("outcome=started")
        val outcome = try {
            synchronize(attemptNumber)
        } catch (exception: CancellationException) {
            log("outcome=cancelled")
            throw exception
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            SyncOutcome.Failed(SyncFailure.INTERNAL)
        }

        val decision = BackgroundSyncPolicy.decide(outcome, attemptNumber)
        val result = when (outcome) {
            is SyncOutcome.Success -> "outcome=success"
            is SyncOutcome.Skipped -> "outcome=skipped reason=${outcome.reason} network=not_checked notification=none"
            is SyncOutcome.Failed -> if (outcome.deferred) {
                "outcome=deferred category=${outcome.category}"
            } else {
                "outcome=failure category=${outcome.category}"
            }
        }
        log("$result retry_decision=$decision")
        return if (decision == BackgroundSyncPolicy.Decision.RETRY) Result.retry() else Result.success()
    }

    private suspend fun synchronize(attemptNumber: Int): SyncOutcome {
        val database = AppDatabase.getDatabase(applicationContext)
        val syncRepo = SyncRepository(
            EduPrimeRepository(),
            database.eduPrimeAttendanceDao(),
            database.subjectMappingDao(),
            NotificationRepository(database.notificationDao()),
            database.attendanceSnapshotDao(),
            SettingsRepository.getInstance(applicationContext),
            applicationContext
        )

        return syncRepo.performSync(SyncSource.PERIODIC, workerAttempt = attemptNumber)
    }
}

