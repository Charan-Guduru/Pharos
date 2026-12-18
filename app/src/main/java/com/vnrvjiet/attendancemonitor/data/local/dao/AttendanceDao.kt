package com.vnrvjiet.attendancemonitor.data.local.dao

import androidx.room.*
import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceRecordEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AttendanceDao {
    @Query("SELECT * FROM attendance_records ORDER BY date DESC, lastModified DESC")
    fun getAllRecords(): Flow<List<AttendanceRecordEntity>>

    @Query("SELECT * FROM attendance_records")
    suspend fun getAllRecordsList(): List<AttendanceRecordEntity>

    @Query("SELECT * FROM attendance_records WHERE date = :date")
    fun getRecordsForDate(date: Long): Flow<List<AttendanceRecordEntity>>

    @Query("SELECT * FROM attendance_records WHERE date = :date")
    suspend fun getRecordsForDateList(date: Long): List<AttendanceRecordEntity>

    @Query("SELECT attendance_records.* FROM attendance_records JOIN timetable ON timetable.id = timetableEntryId WHERE timetable.archiveId IS NULL")
    fun observeActiveRecords(): Flow<List<AttendanceRecordEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecord(record: AttendanceRecordEntity): Long

    @Update
    suspend fun updateRecord(record: AttendanceRecordEntity)

    @Query("UPDATE attendance_records SET verificationState = :state, verificationMessage = :message WHERE id = :id")
    suspend fun updateVerification(id: Long, state: com.vnrvjiet.attendancemonitor.data.model.VerificationState, message: String?)

    @Query("SELECT EXISTS (SELECT 1 FROM timetable WHERE id = :entryId AND archiveId IS NULL)")
    suspend fun isActiveEntry(entryId: Long): Boolean

    @Transaction
    suspend fun insertActiveRecord(record: AttendanceRecordEntity): Long =
        if (isActiveEntry(record.timetableEntryId)) insertRecord(record) else 0L

    @Transaction
    suspend fun updateActiveRecord(record: AttendanceRecordEntity) {
        if (isActiveEntry(record.timetableEntryId)) updateRecord(record)
    }

    @Query("SELECT * FROM attendance_records WHERE date = :date AND timetableEntryId = :entryId LIMIT 1")
    suspend fun getRecordForEntryAndDate(entryId: Long, date: Long): AttendanceRecordEntity?

    @Query("DELETE FROM attendance_records")
    suspend fun clearAllRecords()
}
