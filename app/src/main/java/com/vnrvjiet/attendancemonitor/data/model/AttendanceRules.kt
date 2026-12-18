package com.vnrvjiet.attendancemonitor.data.model

import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceRecordEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.EduPrimeAttendanceEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.util.TimeUtils

internal object AttendanceRules {
    const val MINIMUM_PERCENT = 75.0
    const val SAFE_PERCENT = 80.0

    fun eligible(entry: TimetableEntryEntity, subject: SubjectEntity?): Boolean =
        entry.archiveId == null && entry.isAttendanceTracked &&
            subject?.isAttendanceSubject == true && subject.archiveId == null && subject.id == entry.subjectId

    fun units(entry: TimetableEntryEntity): Int {
        val start = TimeUtils.parsePeriodTime(entry.startTime) ?: return 0
        val end = TimeUtils.parsePeriodTime(entry.endTime) ?: return 0
        return if (end > start) (end - start + 30) / 60 else 0
    }

    fun officialTotals(
        rows: List<EduPrimeAttendanceEntity>, subjects: List<SubjectEntity>
    ): List<EduPrimeAttendanceEntity> {
        val active = subjects.filter { it.archiveId == null }.groupBy { it.subjectCode }
        return rows.filter { row ->
            row.conductedClasses >= 0 && row.attendedClasses in 0..row.conductedClasses &&
                active[row.subjectCode]?.any { it.isAttendanceSubject } != false
        }
    }
}

internal val AttendanceStatus.requiresVerification: Boolean
    get() = this != AttendanceStatus.HOLIDAY && this != AttendanceStatus.CLASS_CANCELLED

internal val AttendanceStatus.isOrdinaryAttendance: Boolean
    get() = this == AttendanceStatus.PRESENT || this == AttendanceStatus.ABSENT || this == AttendanceStatus.BUNK

internal fun AttendanceRecordEntity.canReplaceInWholeDay(): Boolean =
    status.isOrdinaryAttendance && verificationState != VerificationState.VERIFIED && remarks.isNullOrBlank()

internal fun AttendanceStatus.displayName(): String =
    name.split('_').joinToString(" ") { it.lowercase().replaceFirstChar(Char::uppercaseChar) }
