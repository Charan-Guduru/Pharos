package com.vnrvjiet.attendancemonitor.data.repository

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.model.VerificationState
import com.vnrvjiet.attendancemonitor.data.model.AttendanceRules
import com.vnrvjiet.attendancemonitor.util.NotificationHelper

class VerificationEngine(private val db: AppDatabase, private val context: Context) {
    private val TAG = "VerificationEngine"
    private val settingsRepo = SettingsRepository.getInstance(context)

    suspend fun run() {
        Log.d(TAG, "Starting verification engine")
        val comparisonRepo = AttendanceComparisonRepository()
        val notificationRepo = NotificationRepository(db.notificationDao())

        db.withTransaction {
            val localRecords = db.attendanceDao().getAllRecordsList()
            val timetable = db.timetableDao().getAllTimetableEntriesList()
            val subjects = db.subjectDao().getAllSubjectsList()
            val remoteData = AttendanceRules.officialTotals(db.eduPrimeAttendanceDao().getAllAttendanceList(), subjects)
            val mappings = db.subjectMappingDao().getAllMappingsList()
            val snapshots = db.attendanceSnapshotDao().getAllSnapshotsList()

            val lastSyncedAt = remoteData.firstOrNull()?.lastSyncedAt ?: 0L
            val mappingMap = mappings.associate { it.subjectCode to it.subjectName }

            val remoteRecords = remoteData.map {
                com.vnrvjiet.attendancemonitor.data.model.EduPrimeAttendanceRecord(
                    subjectCode = it.subjectCode,
                    subjectName = mappingMap[it.subjectCode] ?: it.subjectName ?: it.subjectCode,
                    conductedClasses = it.conductedClasses,
                    attendedClasses = it.attendedClasses,
                    attendancePercentage = it.attendancePercentage
                )
            }

            // Filter tracked records robustly using the double-condition
            val trackedRecords = localRecords.filter { record ->
                val entry = timetable.find { it.id == record.timetableEntryId }
                val subject = subjects.find { it.id == entry?.subjectId }
                entry != null && AttendanceRules.eligible(entry, subject)
            }

            val (_, updatedRecords) = comparisonRepo.compare(
                localRecords = trackedRecords,
                timetable = timetable,
                subjects = subjects,
                eduPrimeData = remoteRecords,
                snapshots = snapshots,
                lastSyncedAt = lastSyncedAt
            )

            val timetableToSubjectCode = timetable.associate { it.id to (subjects.find { s -> s.id == it.subjectId }?.subjectCode ?: "UNKNOWN") }

            updatedRecords.forEach { new ->
                val old = localRecords.find { it.id == new.id }
                if (old != null && (old.verificationState != new.verificationState || old.verificationMessage != new.verificationMessage)) {

                    db.attendanceDao().updateVerification(new.id, new.verificationState, new.verificationMessage)

                    val subjectCode = timetableToSubjectCode[new.timetableEntryId] ?: "UNKNOWN"
                    val subjectName = mappingMap[subjectCode] ?: subjectCode

                    // Only push UI notifications if we are NOT in the middle of a massive backup restore.
                    if (!settingsRepo.isRestoringBackup) {
                        when {
                            old.verificationState == VerificationState.PENDING && new.verificationState == VerificationState.VERIFIED -> {
                                notificationRepo.addNotification("Attendance Verified", "Your attendance for $subjectName has been verified.", "VERIFIED")
                                NotificationHelper.showNotification(context, "Attendance Verified", "Your attendance for $subjectName has been verified.", new.id.toInt())
                            }
                            old.verificationState == VerificationState.PENDING && new.verificationState == VerificationState.MISMATCH -> {
                                notificationRepo.addNotification("Attendance Mismatch", "Your attendance for $subjectName differs from EduPrime.", "MISMATCH")
                                NotificationHelper.showNotification(context, "Attendance Mismatch", "Your attendance for $subjectName differs from EduPrime.", new.id.toInt())
                            }
                        }
                    }
                }
            }
        }
        Log.d(TAG, "Verification engine finished")
    }
}
