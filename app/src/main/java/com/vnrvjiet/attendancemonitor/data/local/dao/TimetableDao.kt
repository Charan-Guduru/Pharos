package com.vnrvjiet.attendancemonitor.data.local.dao

import androidx.room.*
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TimetableDao {
    @Query("SELECT * FROM timetable WHERE dayOfWeek = :day AND archiveId IS NULL")
    fun getTimetableForDay(day: Int): Flow<List<TimetableEntryEntity>>

    @Query("SELECT * FROM timetable WHERE archiveId IS NULL")
    fun getAllTimetableEntries(): Flow<List<TimetableEntryEntity>>

    @Query("SELECT * FROM timetable WHERE archiveId IS NULL")
    suspend fun getAllTimetableEntriesList(): List<TimetableEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTimetableEntries(entries: List<TimetableEntryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTimetableEntry(entry: TimetableEntryEntity): Long

    @Query("SELECT EXISTS (SELECT 1 FROM subjects WHERE id = :id AND archiveId IS NULL)")
    suspend fun isActiveSubject(id: Long): Boolean

    @Transaction
    suspend fun insertActiveEntry(entry: TimetableEntryEntity): Long {
        val subjectId = entry.subjectId
        return if (subjectId == null || isActiveSubject(subjectId)) insertTimetableEntry(entry) else 0L
    }

    @Transaction
    suspend fun insertActiveEntries(entries: List<TimetableEntryEntity>) {
        val current = mutableListOf<TimetableEntryEntity>()
        for (entry in entries) {
            val subjectId = entry.subjectId
            if (subjectId == null || isActiveSubject(subjectId)) current.add(entry)
        }
        insertTimetableEntries(current)
    }

    @Query("SELECT * FROM timetable")
    fun observeHistoryTimetable(): Flow<List<TimetableEntryEntity>>

    @Query("SELECT * FROM timetable")
    suspend fun getBackupTimetable(): List<TimetableEntryEntity>

    @Query("UPDATE timetable SET subjectId = :canonical WHERE archiveId IS NULL AND subjectId = :duplicate")
    suspend fun reassignActiveSubject(duplicate: Long, canonical: Long): Int

    @Query("UPDATE timetable SET archiveId = :archiveId WHERE archiveId IS NULL")
    suspend fun archiveActive(archiveId: Long)

    @Query("UPDATE timetable SET startTime = :start, endTime = :end, subjectId = :subjectId, customName = :customName, isAttendanceTracked = :tracked WHERE id = :id AND archiveId IS NULL AND (:subjectId IS NULL OR EXISTS (SELECT 1 FROM subjects WHERE id = :subjectId AND archiveId IS NULL))")
    suspend fun updateActiveEntry(id: Long, start: String, end: String, subjectId: Long?, customName: String?, tracked: Boolean)

    @Query("SELECT EXISTS (SELECT 1 FROM attendance_records WHERE timetableEntryId = :id)")
    suspend fun hasAttendanceHistory(id: Long): Boolean

    @Query("DELETE FROM timetable WHERE id = :id AND archiveId IS NULL AND NOT EXISTS (SELECT 1 FROM attendance_records WHERE timetableEntryId = :id)")
    suspend fun deleteActiveEntryWithoutHistory(id: Long): Int

    @Query("UPDATE timetable SET archiveId = :archiveId, subjectId = :archivedSubjectId WHERE id = :id AND archiveId IS NULL")
    suspend fun archiveActiveEntry(id: Long, archiveId: Long, archivedSubjectId: Long?): Int
}
