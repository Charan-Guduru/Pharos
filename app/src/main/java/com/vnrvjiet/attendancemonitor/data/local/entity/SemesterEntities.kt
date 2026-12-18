package com.vnrvjiet.attendancemonitor.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "semester_state")
data class SemesterStateEntity(
    @PrimaryKey val id: Int = 1,
    val generation: Long = 0,
    val portalId: String? = null,
    val candidateKey: String? = null,
    val candidateJson: String? = null,
    val postponed: Boolean = false
)

@Entity(tableName = "semester_archives")
data class SemesterArchiveEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val archivedAt: Long,
    val portalId: String?,
    val cumulativeJson: String,
    val mappingsJson: String,
    val snapshotsJson: String
)
