package com.vnrvjiet.attendancemonitor.data.repository

import androidx.room.withTransaction
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.SemesterArchiveEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.util.TimeUtils
import kotlinx.coroutines.flow.Flow

internal data class ScreenshotSchedulePlan(
    val generation: Long,
    val entries: List<TimetableEntryEntity>,
    val existing: List<TimetableEntryEntity>,
    val conflicts: Int
)

class RoomTimetableRepository(private val database: AppDatabase) {
    private val timetableDao = database.timetableDao()

    fun getTimetableForDay(day: Int): Flow<List<TimetableEntryEntity>> = timetableDao.getTimetableForDay(day)

    fun getAllTimetableEntries(): Flow<List<TimetableEntryEntity>> = timetableDao.getAllTimetableEntries()

    suspend fun insertTimetableEntry(entry: TimetableEntryEntity): Long = timetableDao.insertActiveEntry(entry)
    suspend fun insertTimetableEntries(entries: List<TimetableEntryEntity>) = timetableDao.insertActiveEntries(entries)
    internal suspend fun editPeriod(existing: TimetableEntryEntity, entry: TimetableEntryEntity) {
        if (existing.subjectId != entry.subjectId &&
            timetableDao.hasAttendanceHistory(existing.id)) {
            removeActiveEntries(listOf(existing))
            check(timetableDao.insertActiveEntry(entry.copy(id = 0)) != 0L)
        } else {
            timetableDao.updateActiveEntry(entry.id, entry.startTime, entry.endTime,
                entry.subjectId, entry.customName, entry.isAttendanceTracked)
        }
    }
    internal suspend fun removePeriod(id: Long, expectedGeneration: Long): Boolean = changeSchedule(expectedGeneration) {
        val entry = timetableDao.getAllTimetableEntriesList().find { it.id == id } ?: return@changeSchedule false
        removeActiveEntries(listOf(entry))
        true
    }

    internal suspend fun copyMonday(day: Int, expectedGeneration: Long): Boolean = changeSchedule(expectedGeneration) {
        if (day !in 2..6) return@changeSchedule false
        val active = timetableDao.getAllTimetableEntriesList()
        val monday = active.filter { it.dayOfWeek == 1 }
        val eligible = database.subjectDao().getCatalogue().map { it.id }.toSet()
        if (monday.any { it.subjectId != null && it.subjectId !in eligible }) return@changeSchedule false
        removeActiveEntries(active.filter { it.dayOfWeek == day })
        timetableDao.insertActiveEntries(monday.map {
            it.copy(id = 0, dayOfWeek = day)
        })
        true
    }

    internal suspend fun planScreenshotImport(
        entries: List<TimetableEntryEntity>, expectedGeneration: Long
    ): ScreenshotSchedulePlan? = changeSchedule(expectedGeneration, null) {
        loadScreenshotPlan(entries, expectedGeneration)
    }

    internal suspend fun importScreenshot(plan: ScreenshotSchedulePlan, replaceDays: Boolean): Boolean =
        changeSchedule(plan.generation) {
            if (loadScreenshotPlan(plan.entries, plan.generation) != plan || (!replaceDays && plan.conflicts > 0)) {
                return@changeSchedule false
            }
            if (replaceDays) removeActiveEntries(plan.existing)
            timetableDao.insertTimetableEntries(plan.entries)
            true
        }

    private suspend fun loadScreenshotPlan(
        entries: List<TimetableEntryEntity>, generation: Long
    ): ScreenshotSchedulePlan? {
        if (entries.isEmpty()) return null
        val subjects = database.subjectDao().getCatalogue().associateBy { it.id }
        if (entries.any { entry ->
                val subject = subjects[entry.subjectId]
                entry.dayOfWeek !in 1..6 || entry.id != 0L || entry.archiveId != null || interval(entry) == null ||
                    if (entry.subjectId == null) entry.isAttendanceTracked || entry.customName.isNullOrBlank()
                    else subject == null || entry.customName != null || entry.isAttendanceTracked != subject.isAttendanceSubject
            }) return null
        if (entries.indices.any { i -> entries.subList(0, i).any { conflicts(entries[i], it) } }) return null
        val days = entries.map { it.dayOfWeek }.toSet()
        val existing = timetableDao.getAllTimetableEntriesList().filter { it.dayOfWeek in days }.sortedBy { it.id }
        return ScreenshotSchedulePlan(generation, entries, existing,
            entries.count { incoming -> existing.any { conflicts(incoming, it) } })
    }

    private fun interval(entry: TimetableEntryEntity): Pair<Int, Int>? {
        val start = TimeUtils.parsePeriodTime(entry.startTime) ?: return null
        val end = TimeUtils.parsePeriodTime(entry.endTime) ?: return null
        return (start to end).takeIf { start < end }
    }

    private fun conflicts(first: TimetableEntryEntity, second: TimetableEntryEntity): Boolean {
        if (first.dayOfWeek != second.dayOfWeek) return false
        val a = interval(first) ?: return true
        val b = interval(second) ?: return true
        return a.first < b.second && b.first < a.second
    }

    private suspend fun changeSchedule(expectedGeneration: Long, action: suspend () -> Boolean): Boolean =
        changeSchedule(expectedGeneration, false, action)

    private suspend fun <T> changeSchedule(expectedGeneration: Long, stale: T, action: suspend () -> T): T =
        SyncRepository.coordinator.withExclusiveAccess {
            database.withTransaction {
                if ((database.semesterDao().getState()?.generation ?: 0L) == expectedGeneration) action() else stale
            }
        }

    private suspend fun removeActiveEntries(entries: List<TimetableEntryEntity>) {
        val subjects = database.subjectDao()
        val mappings = database.subjectMappingDao()
        val semesters = database.semesterDao()
        val archivedSubjects = mutableMapOf<Long, Long>()
        var removalArchiveId: Long? = null
        for (entry in entries) {
            if (timetableDao.deleteActiveEntryWithoutHistory(entry.id) == 1) continue

            val archiveId = removalArchiveId ?: semesters.insertArchive(SemesterArchiveEntity(
                archivedAt = System.currentTimeMillis(),
                portalId = semesters.getState()?.portalId,
                cumulativeJson = "[]",
                mappingsJson = "[]",
                snapshotsJson = "[]"
            )).also { removalArchiveId = it }
            val archivedSubjectId = entry.subjectId?.let { subjectId ->
                archivedSubjects.getOrPut(subjectId) {
                    val original = checkNotNull(subjects.getSubject(subjectId))
                    val name = if (original.archiveId == null) {
                        mappings.getBySubjectCode(original.subjectCode)?.subjectName ?: original.subjectName
                    } else original.subjectName
                    subjects.insertSubject(original.copy(id = 0, subjectName = name, archiveId = archiveId))
                }
            }
            check(timetableDao.archiveActiveEntry(entry.id, archiveId, archivedSubjectId) == 1)
        }
    }
}
