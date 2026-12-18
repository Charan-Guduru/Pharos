package com.vnrvjiet.attendancemonitor.data.repository

import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceRecordEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.data.model.AttendanceRules
import com.vnrvjiet.attendancemonitor.data.model.AttendanceStatus
import com.vnrvjiet.attendancemonitor.data.model.requiresVerification
import com.vnrvjiet.attendancemonitor.data.model.ComparisonResult
import com.vnrvjiet.attendancemonitor.data.model.ComparisonStatus
import com.vnrvjiet.attendancemonitor.data.model.EduPrimeAttendanceRecord
import com.vnrvjiet.attendancemonitor.data.model.MatchStatus
import com.vnrvjiet.attendancemonitor.data.model.VerificationState

import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceSnapshotEntity
import com.vnrvjiet.attendancemonitor.util.TimeUtils
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class AttendanceComparisonRepository {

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
        
        val subjectsById = subjects.associateBy { it.id }
        val active = timetable.filter { AttendanceRules.eligible(it, subjectsById[it.subjectId]) }.associateBy { it.id }
        val snapshotMap = snapshots.associateBy { it.subjectCode }
        val remoteByCode = eduPrimeData.associateBy { it.subjectCode }
        val zone = ZoneId.systemDefault()
        val activeRecords = localRecords.filter { it.timetableEntryId in active }
        val recordedOccurrences = activeRecords.groupBy { dayFor(it.date, zone) to it.timetableEntryId }
        val entriesByCode = active.values.groupBy { subjectsById.getValue(checkNotNull(it.subjectId)).subjectCode }
        val records = activeRecords.filter { it.status.requiresVerification }
        val recordsByCode = records.groupBy { subjectsById.getValue(active.getValue(it.timetableEntryId).subjectId!!).subjectCode }
        val updatedLocalRecords = mutableListOf<AttendanceRecordEntity>()

        for ((code, claims) in recordsByCode) {
            val remote = remoteByCode[code]
            val baseline = snapshotMap[code]
            val occurrences = claims.associateWith { claim ->
                val entry = active.getValue(claim.timetableEntryId)
                occurrenceEnd(dayFor(claim.date, zone), entry, zone) to AttendanceRules.units(entry)
            }
            val candidates = if (baseline == null) emptyList() else claims.filter {
                val (end, units) = occurrences.getValue(it)
                units > 0 && end != null && end > baseline.lastUpdated && end < lastSyncedAt
            }.sortedBy { occurrences.getValue(it).first }

            val deltaConducted = if (baseline != null && remote != null) {
                remote.conductedClasses - baseline.conductedClasses
            } else 0
            val deltaAttended = if (baseline != null && remote != null) {
                remote.attendedClasses - baseline.attendedClasses
            } else 0
            var coveredUnits = 0
            val covered = candidates.takeWhile {
                coveredUnits += occurrences.getValue(it).second
                coveredUnits <= deltaConducted
            }.toSet()
            val lastCoveredEnd = covered.mapNotNull { occurrences.getValue(it).first }.maxOrNull()
            // Cumulative totals cannot identify a period if an earlier scheduled occurrence has no unique local record.
            val hasUnrecordedPeriod = baseline != null && lastCoveredEnd != null &&
                generateSequence(dayFor(baseline.lastUpdated, zone)) { it.plusDays(1) }
                    .takeWhile { it <= dayFor(lastCoveredEnd, zone) }
                    .any { day ->
                        entriesByCode.getValue(code).any { entry ->
                            entry.dayOfWeek == day.dayOfWeek.value && AttendanceRules.units(entry) > 0 &&
                                occurrenceEnd(day, entry, zone)?.let { it > baseline.lastUpdated && it <= lastCoveredEnd } == true &&
                                recordedOccurrences[day to entry.id]?.size != 1
                        }
                    }
            val exactlyCovered = !hasUnrecordedPeriod &&
                covered.sumOf { occurrences.getValue(it).second } == deltaConducted &&
                deltaAttended in 0..deltaConducted &&
                covered.size == covered.map { occurrences.getValue(it).first }.toSet().size &&
                candidates.filter { it !in covered }.none { next ->
                    covered.any { occurrences.getValue(it).first == occurrences.getValue(next).first }
                }

            for (claim in claims) {
                val (end, units) = occurrences.getValue(claim)
                val result = when {
                    end == null || units == 0 -> VerificationState.PENDING to VerificationEvidence.INVALID_PERIOD
                    remote == null || baseline == null -> VerificationState.PENDING to VerificationEvidence.MISSING_BASELINE
                    end >= lastSyncedAt -> VerificationState.PENDING to "This period ends after the last portal sync."
                    end <= baseline.lastUpdated -> {
                        if (claim.verificationState != VerificationState.PENDING) {
                            updatedLocalRecords.add(claim)
                            continue
                        }
                        VerificationState.PENDING to VerificationEvidence.HISTORICAL
                    }
                    !exactlyCovered -> VerificationState.PENDING to VerificationEvidence.AMBIGUOUS
                    claim !in covered -> VerificationState.PENDING to "EduPrime has not reflected this period yet."
                    else -> {
                        val minimumAttended = maxOf(0, deltaAttended - (deltaConducted - units))
                        val maximumAttended = minOf(units, deltaAttended)
                        val expectsAttendance = claim.status in ATTENDANCE_SEEKING_STATUSES
                        when {
                            expectsAttendance && minimumAttended == units || !expectsAttendance && maximumAttended == 0 ->
                                VerificationState.VERIFIED to "The portal change matches the recorded attendance units."
                            expectsAttendance && maximumAttended < units || !expectsAttendance && minimumAttended > 0 ->
                                VerificationState.MISMATCH to "The portal change conflicts with the recorded attendance units."
                            else -> VerificationState.PENDING to VerificationEvidence.AMBIGUOUS
                        }
                    }
                }
                val retainVerdict = result.first == VerificationState.PENDING &&
                    claim.verificationState != VerificationState.PENDING
                updatedLocalRecords.add(
                    if (retainVerdict) claim else claim.copy(verificationState = result.first, verificationMessage = result.second)
                )
            }
        }

        val localAggregates = recordsByCode.mapValues { (_, claims) ->
            val attended = claims.filter { it.status in ATTENDANCE_SEEKING_STATUSES }
                .sumOf { AttendanceRules.units(active.getValue(it.timetableEntryId)) }
            val conducted = claims.sumOf { AttendanceRules.units(active.getValue(it.timetableEntryId)) }
            attended to conducted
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

    private fun dayFor(timestamp: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()

    private fun occurrenceEnd(day: LocalDate, entry: TimetableEntryEntity, zone: ZoneId): Long? =
        TimeUtils.parsePeriodTime(entry.endTime)?.let { minute ->
            day.atStartOfDay().plusMinutes(minute.toLong()).atZone(zone).toInstant().toEpochMilli()
        }
}
