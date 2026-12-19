package com.vnrvjiet.attendancemonitor.data.repository

import androidx.room.withTransaction
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.*
import com.vnrvjiet.attendancemonitor.data.model.*
import kotlinx.coroutines.CancellationException

class BackupRepository(
    private val database: AppDatabase,
    private val settingsRepo: SettingsRepository
) {
    private val gson = Gson()
    private val subjects = database.subjectDao()
    private val timetable = database.timetableDao()
    private val attendance = database.attendanceDao()
    private val mappings = database.subjectMappingDao()
    private val semesters = database.semesterDao()

    suspend fun createBackupJson(): String = database.withTransaction {
        val savedSubjects = subjects.getBackupSubjects()
        val savedTimetable = timetable.getBackupTimetable()
        val byId = savedSubjects.associateBy { it.id }
        val backup = BackupData(
            version = 3,
            createdAt = System.currentTimeMillis(),
            subjectMappings = mappings.getAllMappingsList(),
            settings = AppSettingsBackup(
                settingsRepo.autoSync.value, settingsRepo.attendanceAlerts.value, settingsRepo.milestoneAlerts.value,
                settingsRepo.mismatchAlerts.value, settingsRepo.theme.value
            ),
            subjects = savedSubjects,
            timetable = savedTimetable,
            attendanceHistory = attendance.getAllRecordsList(),
            portableTimetable = savedTimetable.filter { it.archiveId == null }.map { entry ->
                val subject = byId[entry.subjectId]
                PortableTimetableEntry(entry.dayOfWeek, entry.startTime, entry.endTime, subject?.subjectCode.orEmpty(),
                    subject?.subjectName ?: entry.customName.orEmpty(), entry.isAttendanceTracked)
            },
            semesterArchives = semesters.getArchives(),
            portalAttendance = database.eduPrimeAttendanceDao().getAllAttendanceList(),
            verificationSnapshots = database.attendanceSnapshotDao().getAllSnapshotsList(),
            portalSemesterId = semesters.getState()?.portalId
        )
        gson.toJson(backup)
    }

    suspend fun restoreFromJson(json: String): Result<Unit> {
        return try {
            val raw = JsonParser.parseString(json).asJsonObject
            val version = raw.getAsJsonPrimitive("version")
            require(version != null && version.isNumber && version.asString in setOf("1", "2", "3")) {
                "Unsupported backup version."
            }
            val backup = gson.fromJson(raw, BackupData::class.java)
            val restoredSettings = requireNotNull(backup.settings) { "Backup settings are missing." }
            require(restoredSettings.theme in setOf("System", "Light", "Dark")) { "Invalid backup theme." }
            require(backup.subjectMappings.map { it.subjectCode }.toSet().size == backup.subjectMappings.size) {
                "This backup contains conflicting subject mappings."
            }
            val portalAttendance = backup.portalAttendance.orEmpty()
            val snapshots = backup.verificationSnapshots.orEmpty()
            require(portalAttendance.map { it.subjectCode }.toSet().size == portalAttendance.size &&
                snapshots.map { it.subjectCode }.toSet().size == snapshots.size) {
                "This backup contains conflicting portal records."
            }
            SyncRepository.coordinator.withExclusiveAccess {
                settingsRepo.isRestoringBackup = true
                try {
                    database.withTransaction {
                        val generation = semesters.getState()?.generation ?: 0L
                        SemesterRepository(database).archiveActive(System.currentTimeMillis())
                        when (backup.version) {
                            1, 3 -> {
                                val rawEntries = raw.getAsJsonArray("timetable")
                                val entries = requireNotNull(backup.timetable).mapIndexed { index, entry ->
                                    if (backup.version == 1 && !rawEntries[index].asJsonObject.has("isAttendanceTracked")) {
                                        entry.copy(isAttendanceTracked = entry.subjectId != null)
                                    } else entry
                                }
                                restoreGraph(requireNotNull(backup.subjects), entries, requireNotNull(backup.attendanceHistory),
                                    if (backup.version == 3) requireNotNull(backup.semesterArchives) else emptyList())
                            }
                            2 -> restorePortable(backup)
                        }
                        mappings.insertAll(backup.subjectMappings)
                        database.eduPrimeAttendanceDao().syncAttendance(portalAttendance)
                        SubjectMappingRepository(database).reconcile()
                        database.attendanceSnapshotDao().updateSnapshot(snapshots)
                        semesters.saveState(SemesterStateEntity(generation = generation + 1, portalId = backup.portalSemesterId))
                        database.notificationDao().resolveSemesterNotifications()
                    }
                    settingsRepo.setAutoSync(restoredSettings.autoSync)
                    settingsRepo.setAttendanceAlerts(restoredSettings.attendanceAlerts)
                    settingsRepo.setMilestoneAlerts(restoredSettings.milestoneAlerts)
                    settingsRepo.setMismatchAlerts(restoredSettings.mismatchAlerts)
                    settingsRepo.setTheme(restoredSettings.theme)
                } finally {
                    settingsRepo.isRestoringBackup = false
                }
            }
            Result.success(Unit)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Result.failure(exception)
        }
    }

    private suspend fun restoreGraph(
        savedSubjects: List<SubjectEntity>,
        savedTimetable: List<TimetableEntryEntity>,
        records: List<AttendanceRecordEntity>,
        archives: List<SemesterArchiveEntity>
    ) {
        require(archives.distinctBy { it.id }.size == archives.size)
        require(savedSubjects.distinctBy { it.id }.size == savedSubjects.size)
        require(savedTimetable.distinctBy { it.id }.size == savedTimetable.size)
        require(records.distinctBy { it.id }.size == records.size) {
            "This backup contains conflicting attendance record IDs."
        }
        val archiveIds = archives.associate { it.id to semesters.insertArchive(it.copy(id = 0)) }
        val subjectIds = savedSubjects.associate { subject ->
            subject.id to subjects.insertSubject(subject.copy(id = 0, archiveId = subject.archiveId?.let(archiveIds::getValue)))
        }
        val originals = savedSubjects.associateBy { it.id }
        val historicalCopies = mutableMapOf<Pair<Long, Long>, Long>()
        val entryIds = savedTimetable.associate { entry ->
            val archive = entry.archiveId
            val subjectId = entry.subjectId?.let { id ->
                val original = originals.getValue(id)
                if (archive != null && original.archiveId != archive) {
                    historicalCopies.getOrPut(id to archive) {
                        subjects.insertSubject(original.copy(id = 0, archiveId = archiveIds.getValue(archive)))
                    }
                } else subjectIds.getValue(id)
            }
            // A stale link in an active period is kept for explicit correction in Timetable Setup.
            entry.id to timetable.insertTimetableEntry(entry.copy(
                id = 0, subjectId = subjectId, archiveId = archive?.let(archiveIds::getValue)
            ))
        }
        records.forEach { record ->
            val verificationState = record.verificationState as VerificationState?
            attendance.insertRecord(record.copy(
                id = 0,
                timetableEntryId = entryIds.getValue(record.timetableEntryId),
                verificationState = verificationState ?: VerificationState.PENDING
            ))
        }
    }

    private suspend fun restorePortable(backup: BackupData) {
        val subjectIds = mutableMapOf<String, Long>()
        val entryIds = mutableMapOf<Triple<Int, String, String>, MutableList<Long>>()
        for (entry in requireNotNull(backup.portableTimetable)) {
            val scheduleOnly = entry.subjectCode.isBlank() || entry.subjectCode.equals("UNKNOWN", ignoreCase = true)
            val subjectId = if (scheduleOnly) null else subjectIds.getOrPut(entry.subjectCode) {
                subjects.insertSubject(SubjectEntity(subjectCode = entry.subjectCode, subjectName = entry.subjectName,
                    facultyName = "", roomNumber = "", color = 0xFF2196F3.toInt(), isAttendanceSubject = true))
            }
            val entryId = timetable.insertTimetableEntry(TimetableEntryEntity(
                dayOfWeek = entry.dayOfWeek, startTime = entry.startTime, endTime = entry.endTime,
                subjectId = subjectId, customName = if (scheduleOnly) entry.subjectName else null,
                isAttendanceTracked = !scheduleOnly && entry.isAttendanceTracked != false
            ))
            entryIds.getOrPut(Triple(entry.dayOfWeek, entry.startTime, entry.subjectCode)) { mutableListOf() }.add(entryId)
        }
        for (record in requireNotNull(backup.portableAttendanceHistory)) {
            val entry = entryIds[Triple(record.dayOfWeek, record.startTime, record.subjectCode)]?.singleOrNull()
            require(entry != null) { "This backup contains an attendance record without a unique timetable period." }
            attendance.insertRecord(AttendanceRecordEntity(date = record.date, timetableEntryId = entry,
                status = record.status, syncStatus = record.syncStatus, remarks = record.remarks, lastModified = record.lastModified))
        }
    }
}
