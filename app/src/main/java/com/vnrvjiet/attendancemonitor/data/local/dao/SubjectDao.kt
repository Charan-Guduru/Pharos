package com.vnrvjiet.attendancemonitor.data.local.dao

import androidx.room.*
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SubjectDao {
    @Query(ACTIVE_CATALOGUE)
    fun getAllSubjects(): Flow<List<SubjectEntity>>

    @Query(ACTIVE_CATALOGUE)
    suspend fun getCatalogue(): List<SubjectEntity>

    @Query("SELECT * FROM subjects WHERE archiveId IS NULL")
    suspend fun getAllSubjectsList(): List<SubjectEntity>

    @Query("SELECT * FROM subjects WHERE id = :id AND archiveId IS NULL")
    suspend fun getActiveSubject(id: Long): SubjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSubjects(subjects: List<SubjectEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSubject(subject: SubjectEntity): Long

    @Query("SELECT * FROM subjects WHERE id = :id")
    suspend fun getSubject(id: Long): SubjectEntity?

    @Query("SELECT * FROM subjects")
    fun observeHistorySubjects(): Flow<List<SubjectEntity>>

    @Query("SELECT * FROM subjects")
    suspend fun getBackupSubjects(): List<SubjectEntity>

    @Query("UPDATE subjects SET archiveId = :archiveId, subjectName = COALESCE((SELECT subjectName FROM subject_mappings WHERE subjectCode = subjects.subjectCode), subjectName) WHERE archiveId IS NULL")
    suspend fun archiveActive(archiveId: Long)

    @Update
    suspend fun updateSubject(subject: SubjectEntity)

    @Delete
    suspend fun deleteSubject(subject: SubjectEntity)

    @Query("DELETE FROM subjects")
    suspend fun deleteAll()
}

private const val ACTIVE_CATALOGUE = """
        SELECT s.id, s.subjectCode, COALESCE(m.subjectName, (
            SELECT same.subjectName FROM subjects same
            WHERE same.archiveId IS NULL AND same.subjectCode = s.subjectCode
                  AND same.isAttendanceSubject = s.isAttendanceSubject
            ORDER BY same.id LIMIT 1
        ), s.subjectName) AS subjectName,
               s.facultyName, s.roomNumber, s.color, s.isAttendanceSubject, s.archiveId
        FROM subjects s LEFT JOIN subject_mappings m ON m.subjectCode = s.subjectCode
        WHERE s.archiveId IS NULL AND (
            s.isAttendanceSubject = 0 OR NOT EXISTS (SELECT 1 FROM eduprime_attendance)
            OR EXISTS (SELECT 1 FROM eduprime_attendance e WHERE e.subjectCode = s.subjectCode)
        )
        ORDER BY s.id
"""
