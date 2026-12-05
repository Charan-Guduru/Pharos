package com.vnrvjiet.attendancemonitor.data.repository

import android.util.Log
import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceRecordEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.data.model.AttendanceStatus
import com.vnrvjiet.attendancemonitor.data.model.ComparisonResult
import com.vnrvjiet.attendancemonitor.data.model.ComparisonStatus
import com.vnrvjiet.attendancemonitor.data.model.EduPrimeAttendanceRecord
import com.vnrvjiet.attendancemonitor.data.model.MatchStatus
import com.vnrvjiet.attendancemonitor.data.model.VerificationState

import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceSnapshotEntity
import com.vnrvjiet.attendancemonitor.util.TimeUtils

class AttendanceComparisonRepository {
    private val TAG = "AttendanceComparison"

    private val ATTENDANCE_SEEKING_STATUSES = setOf(
        AttendanceStatus.PRESENT,
        AttendanceStatus.SPORTS_EVENT,
        AttendanceStatus.COLLEGE_EVENT,
        AttendanceStatus.HACKATHON,
        AttendanceStatus.VOLUNTEER
    )

    fun compare(
        localRecords: List<AttendanceRecordEntity>,
        timetable: List<TimetableEntryEntity>,
        subjects: List<SubjectEntity>,
        eduPrimeData: List<EduPrimeAttendanceRecord>,
        snapshots: List<AttendanceSnapshotEntity> = emptyList(),
        lastSyncedAt: Long = System.currentTimeMillis()
    ): Pair<List<ComparisonResult>, List<AttendanceRecordEntity>> {
        Log.d(TAG, "Starting comparison for ${eduPrimeData.size} subjects")
        
        // 1. Map timetable entry ID to subject details (code + end time)
        val timetableInfo = timetable.associate { entry ->
            val subject = subjects.find { it.id == entry.subjectId }
            entry.id to Pair(subject?.subjectCode ?: "UNKNOWN", entry.endTime)
        }

        val snapshotMap = snapshots.associateBy { it.subjectCode }

        // 2. State Machine Logic for VerificationState
        val updatedLocalRecords = mutableListOf<AttendanceRecordEntity>()
        val budgets = eduPrimeData.associateBy { it.subjectCode }
        
        // Group and sort records per subject
        // IMPORTANT Phase 3 Rule: Exclude untracked timetable entries from verification to prevent null crashes
        val subjectRecords = localRecords.filter { record -> 
            val entry = timetable.find { it.id == record.timetableEntryId }
            entry?.isAttendanceTracked == true
        }.groupBy { timetableInfo[it.timetableEntryId]?.first ?: "UNKNOWN" }

        subjectRecords.forEach { (code, records) ->
            if (code == "UNKNOWN") {
                updatedLocalRecords.addAll(records)
                return@forEach
            }

            val remote = budgets[code]
            val snapshot = snapshotMap[code]

            // Sort subject records chronologically (Date then Time)
            val sorted = records.sortedWith { r1, r2 ->
                if (r1.date != r2.date) r1.date.compareTo(r2.date)
                else {
                    val t1 = timetableInfo[r1.timetableEntryId]?.second ?: ""
                    val t2 = timetableInfo[r2.timetableEntryId]?.second ?: ""
                    TimeUtils.parseTimeToMinutes(t1).compareTo(TimeUtils.parseTimeToMinutes(t2))
                }
            }

            if (remote == null || snapshot == null) {
                // If no remote data or baseline snapshot yet, we cannot safely verify.
                updatedLocalRecords.addAll(sorted.map { it.copy(verificationState = VerificationState.PENDING) })
                return@forEach
            }

            // Identify records occurring AFTER the snapshot baseline
            val recordsAfterSnapshot = sorted.filter { 
                val endTimeStr = timetableInfo[it.timetableEntryId]?.second ?: ""
                val endMillis = it.date + (TimeUtils.parseTimeToMinutes(endTimeStr) * 60 * 1000L)
                endMillis > snapshot.lastUpdated 
            }
            
            val countBeforeSnapshot = sorted.size - recordsAfterSnapshot.size
            val basePortalConducted = snapshot.conductedClasses
            val basePortalAttended = snapshot.attendedClasses

            sorted.forEachIndexed { i, record ->
                val localPos = i + 1
                val isAfterSnapshot = localPos > countBeforeSnapshot
                
                val endTimeStr = timetableInfo[record.timetableEntryId]?.second ?: ""
                val recordEndMillis = record.date + (TimeUtils.parseTimeToMinutes(endTimeStr) * 60 * 1000L)

                val expectedPortalConducted = if (isAfterSnapshot) {
                    basePortalConducted + (localPos - countBeforeSnapshot)
                } else {
                    basePortalConducted - (countBeforeSnapshot - localPos)
                }

                val newState: Pair<VerificationState, String> = when {
                    // Rule 1: Temporal Guard (Cannot verify if sync happened before/during class)
                    recordEndMillis >= lastSyncedAt -> VerificationState.PENDING to "Class ends after the last portal sync."
                    
                    // Rule 2: Portal Reach
                    // If the portal's total conducted classes haven't reached this index, we cannot verify anything.
                    remote.conductedClasses < expectedPortalConducted -> VerificationState.PENDING to "EduPrime has not reflected this class yet."
                    
                    // Rule 3: Attendance Comparison
                    else -> {
                        if (isAfterSnapshot) {
                            // Delta Logic (Immune to historical surplus)
                            val deltaLocalPresent = recordsAfterSnapshot
                                .take(localPos - countBeforeSnapshot)
                                .count { it.status in ATTENDANCE_SEEKING_STATUSES }
                            
                            val deltaPortalAttended = remote.attendedClasses - basePortalAttended
                            val deltaPortalConducted = remote.conductedClasses - basePortalConducted
                            val currentPosInDelta = localPos - countBeforeSnapshot
                            
                            // Determine expected outcome based on status
                            val expectsAttendance = record.status in ATTENDANCE_SEEKING_STATUSES
                            
                            // We only evaluate if the portal has published enough classes
                            if (deltaPortalConducted >= currentPosInDelta) {
                                // If the student claims attendance, the portal must have granted it
                                // deltaPortalAttended must cover all claimed attendance up to this point
                                if (expectsAttendance) {
                                    if (deltaPortalAttended >= deltaLocalPresent) {
                                        VerificationState.VERIFIED to "Portal attendance increased, confirming your record."
                                    } else {
                                        VerificationState.MISMATCH to "EduPrime did not record the expected attendance for this class."
                                    }
                                } else {
                                    // If student claims absence/bunk/holiday
                                    // The portal must NOT have granted attendance for this specific slot.
                                    // Meaning: Total attended <= Total claimed presents
                                    if (deltaPortalAttended <= deltaLocalPresent) {
                                        VerificationState.VERIFIED to "EduPrime did not record attendance, matching your record."
                                    } else {
                                        VerificationState.MISMATCH to "Portal attendance increased unexpectedly."
                                    }
                                }
                            } else {
                                VerificationState.PENDING to "EduPrime has not reflected this class yet."
                            }
                        } else {
                            // Historical Logic (Records BEFORE the snapshot)
                            val localPresentCount = sorted.take(localPos).count { it.status in ATTENDANCE_SEEKING_STATUSES }
                            val expectsAttendance = record.status in ATTENDANCE_SEEKING_STATUSES
                            
                            if (expectsAttendance) {
                                if (remote.attendedClasses >= localPresentCount) {
                                    VerificationState.VERIFIED to "Historical total matches."
                                } else {
                                    VerificationState.MISMATCH to "EduPrime did not record the expected attendance for this class."
                                }
                            } else {
                                if (remote.attendedClasses <= localPresentCount) {
                                    VerificationState.VERIFIED to "EduPrime did not record attendance, matching your record."
                                } else {
                                    VerificationState.MISMATCH to "Portal attendance increased unexpectedly."
                                }
                            }
                        }
                    }
                }
                updatedLocalRecords.add(record.copy(verificationState = newState.first, verificationMessage = newState.second))
            }
        }

        // 3. Generate UI Comparison Results (using current simple logic)
        val localAggregates = updatedLocalRecords.groupBy { record ->
            timetableInfo[record.timetableEntryId]?.first ?: "UNKNOWN"
        }.mapValues { (_, records) ->
            val attended = records.count { it.status in ATTENDANCE_SEEKING_STATUSES }
            val conducted = records.size
            Pair(attended, conducted)
        }

        val results = eduPrimeData.map { remote ->
            val local = localAggregates[remote.subjectCode] ?: Pair(0, 0)
            
            val prevAttended = local.first
            val prevConducted = local.second
            val currAttended = remote.attendedClasses
            val currConducted = remote.conductedClasses

            val comparisonStatus = when {
                prevConducted == currConducted && prevAttended == currAttended -> ComparisonStatus.NO_CHANGE
                currConducted > prevConducted -> ComparisonStatus.ATTENDANCE_INCREASED
                currConducted < prevConducted -> ComparisonStatus.ATTENDANCE_DECREASED
                else -> ComparisonStatus.ATTENDANCE_UPDATED
            }

            val matchStatus = if (prevConducted == currConducted && prevAttended == currAttended) {
                MatchStatus.MATCH
            } else {
                MatchStatus.MISMATCH
            }

            ComparisonResult(
                subjectCode = remote.subjectCode,
                subjectName = remote.subjectName,
                prevConducted = prevConducted,
                currConducted = currConducted,
                prevAttended = prevAttended,
                currAttended = currAttended,
                comparisonStatus = comparisonStatus,
                matchStatus = matchStatus
            )
        }
        
        return Pair(results, updatedLocalRecords)
    }
}
