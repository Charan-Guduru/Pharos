package com.vnrvjiet.attendancemonitor.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.vnrvjiet.attendancemonitor.data.local.entity.SemesterArchiveEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SemesterStateEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SemesterDao {
    @Query("SELECT * FROM semester_state WHERE id = 1")
    fun observeState(): Flow<SemesterStateEntity?>

    @Query("SELECT * FROM semester_state WHERE id = 1")
    suspend fun getState(): SemesterStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveState(state: SemesterStateEntity)

    @Insert
    suspend fun insertArchive(archive: SemesterArchiveEntity): Long

    @Query("SELECT * FROM semester_archives ORDER BY id")
    suspend fun getArchives(): List<SemesterArchiveEntity>
}
