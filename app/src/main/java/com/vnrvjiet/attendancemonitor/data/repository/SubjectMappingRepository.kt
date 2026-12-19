package com.vnrvjiet.attendancemonitor.data.repository

import androidx.room.withTransaction
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectMappingEntity

internal class SubjectMappingRepository(private val db: AppDatabase) {
    private val subjects = db.subjectDao()
    private val mappings = db.subjectMappingDao()

    suspend fun saveNames(names: Map<String, String>, generation: Long): Boolean =
        SyncRepository.coordinator.withExclusiveAccess {
            db.withTransaction {
                if ((db.semesterDao().getState()?.generation ?: 0L) != generation) return@withTransaction false
                val remote = db.eduPrimeAttendanceDao().getAllAttendanceList().map { it.subjectCode }.toSet()
                val allowed = remote + subjects.getCatalogue().map { it.subjectCode }
                if (names.any { (code, name) -> code !in allowed || name.isBlank() }) return@withTransaction false
                val previous = mappings.getAllMappingsList().associateBy { it.subjectCode }
                val now = System.currentTimeMillis()
                val changes = names.mapNotNull { (code, rawName) ->
                    val name = rawName.trim()
                    val old = previous[code]
                    if (old?.subjectName == name) null
                    else SubjectMappingEntity(code, name, old?.createdAt ?: now, now)
                }
                if (changes.isNotEmpty()) mappings.insertAll(changes)
                reconcile()
                true
            }
        }

    // Runs in the caller's Room transaction so names, IDs and timetable links are published together.
    suspend fun reconcile(previousNames: Map<String, String?> = emptyMap()) {
        val portal = db.eduPrimeAttendanceDao().getAllAttendanceList()
        val mapped = mappings.getAllMappingsList().associateBy { it.subjectCode }
        val current = subjects.getAllSubjectsList().groupBy { it.subjectCode }
        for (remote in portal) {
            if (current[remote.subjectCode].isNullOrEmpty()) {
                subjects.insertSubject(newSubject(remote.subjectCode,
                    mapped[remote.subjectCode]?.subjectName ?: remote.subjectName ?: remote.subjectCode))
            }
        }
        val catalogue = subjects.getCatalogue()
        val storedById = current.values.flatten().associateBy { it.id }
        val portalNames = portal.associate { it.subjectCode to it.subjectName }
        for (subject in catalogue) {
            val stored = storedById[subject.id] ?: continue
            val code = subject.subjectCode
            val canRefresh = code !in mapped && (subject.subjectName == code || subject.subjectName == previousNames[code])
            val name = if (canRefresh) portalNames[code]?.takeUnless { it == code } ?: subject.subjectName
                else subject.subjectName
            if (name != stored.subjectName) subjects.updateSubject(stored.copy(subjectName = name))
        }
        for (identity in catalogue.groupBy { it.subjectCode }.values) {
            // Equal codes and attendance roles are safe to reconcile. Conflicting roles keep their own IDs.
            for (equivalent in identity.groupBy { it.isAttendanceSubject }.values) {
                val canonical = equivalent.first()
                for (duplicate in equivalent.drop(1)) {
                    db.timetableDao().reassignActiveSubject(duplicate.id, canonical.id)
                }
            }
        }
    }

    companion object {
        fun newSubject(code: String, name: String) = SubjectEntity(
            subjectCode = code, subjectName = name, facultyName = "", roomNumber = "",
            color = 0xFF2196F3.toInt(), isAttendanceSubject = true
        )
    }
}

internal fun List<SubjectEntity>.distinctSubjectCodes(): List<SubjectEntity> =
    sortedWith(compareByDescending<SubjectEntity> { it.isAttendanceSubject }.thenBy { it.id }).distinctBy { it.subjectCode }
