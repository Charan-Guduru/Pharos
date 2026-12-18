package com.vnrvjiet.attendancemonitor.data.repository

import androidx.room.withTransaction
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceRecordEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.data.model.*

internal data class WholeDayPeriod(val entry: TimetableEntryEntity, val records: List<AttendanceRecordEntity>)

internal data class WholeDayPlan(val date: Long, val weekday: Int, val status: AttendanceStatus, val periods: List<WholeDayPeriod>) {
    val protectedCount get() = periods.count { it.isProtected() }
    val replacements get() = periods.count { !it.isProtected() && it.records.singleOrNull()?.let { record -> record.status != status } == true }
    val affectedCount get() = periods.count { !it.isProtected() && it.records.singleOrNull()?.status != status }
}

private fun WholeDayPeriod.isProtected(): Boolean =
    records.size > 1 || records.any { !it.canReplaceInWholeDay() }

internal class DashboardAttendanceRepository(private val db: AppDatabase) {
    private val attendance = db.attendanceDao()

    suspend fun plan(date: Long, weekday: Int, status: AttendanceStatus): WholeDayPlan {
        require(status == AttendanceStatus.ABSENT || status == AttendanceStatus.HOLIDAY)
        return db.withTransaction { loadPlan(date, weekday, status) }
    }

    suspend fun apply(plan: WholeDayPlan): Boolean = db.withTransaction {
        require(plan.status == AttendanceStatus.ABSENT || plan.status == AttendanceStatus.HOLIDAY)
        if (loadPlan(plan.date, plan.weekday, plan.status) != plan) return@withTransaction false
        for (period in plan.periods) {
            val record = period.records.singleOrNull()
            if (!period.isProtected() && record?.status != plan.status) {
                save(period.entry.id, plan.date, plan.status, record, null)
            }
        }
        true
    }

    suspend fun record(entryId: Long, date: Long, weekday: Int, status: AttendanceStatus, remarks: String?): Boolean =
        db.withTransaction {
            if (eligibleEntries(weekday).none { it.id == entryId }) return@withTransaction false
            val existing = attendance.getRecordsForDateList(date).filter { it.timetableEntryId == entryId }
            if (existing.size > 1) return@withTransaction false
            save(entryId, date, status, existing.singleOrNull(), remarks)
            true
        }

    private suspend fun loadPlan(date: Long, weekday: Int, status: AttendanceStatus): WholeDayPlan {
        val records = attendance.getRecordsForDateList(date).groupBy { it.timetableEntryId }
        val periods = eligibleEntries(weekday).sortedBy { it.id }.map {
            WholeDayPeriod(it, records[it.id].orEmpty().sortedBy { record -> record.id })
        }
        return WholeDayPlan(date, weekday, status, periods)
    }

    private suspend fun eligibleEntries(weekday: Int): List<TimetableEntryEntity> {
        val subjects = db.subjectDao().getAllSubjectsList().associateBy { it.id }
        return db.timetableDao().getAllTimetableEntriesList().filter {
            it.dayOfWeek == weekday && AttendanceRules.eligible(it, subjects[it.subjectId])
        }
    }

    private suspend fun save(entryId: Long, date: Long, status: AttendanceStatus, existing: AttendanceRecordEntity?, remarks: String?) {
        val note = remarks?.trim()?.takeIf { it.isNotEmpty() }
        val now = System.currentTimeMillis()
        if (existing == null) {
            attendance.insertRecord(AttendanceRecordEntity(date = date, timetableEntryId = entryId, status = status,
                syncStatus = SyncStatus.PENDING, remarks = note, lastModified = now))
        } else {
            val statusChanged = existing.status != status
            attendance.updateRecord(existing.copy(
                status = status,
                remarks = if (remarks == null) existing.remarks else note,
                lastModified = now,
                syncStatus = if (statusChanged) SyncStatus.PENDING else existing.syncStatus,
                verificationState = if (statusChanged) VerificationState.PENDING else existing.verificationState,
                verificationMessage = if (statusChanged) null else existing.verificationMessage
            ))
        }
    }
}
