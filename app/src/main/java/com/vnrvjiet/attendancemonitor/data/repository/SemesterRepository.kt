package com.vnrvjiet.attendancemonitor.data.repository

import androidx.room.withTransaction
import com.google.gson.Gson
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.*
import kotlinx.coroutines.flow.combine
import java.security.MessageDigest

data class SemesterReview(
    val key: String,
    val previousCodes: Set<String>,
    val incomingSubjects: Map<String, String>,
    val postponed: Boolean
) {
    val added: Set<String> get() = incomingSubjects.keys - previousCodes
    val removed: Set<String> get() = previousCodes - incomingSubjects.keys
}

class SemesterRepository(private val db: AppDatabase) {
    private val gson = Gson()
    private val dao = db.semesterDao()
    private val attendance = db.eduPrimeAttendanceDao()

    val review = combine(dao.observeState(), attendance.getAllAttendance()) { state, current ->
        val key = state?.candidateKey ?: return@combine null
        val pending = readCandidate(state) ?: return@combine null
        SemesterReview(key, current.map { it.subjectCode }.toSet(),
            pending.records.associate { it.subjectCode to it.subjectName }, state.postponed)
    }

    internal suspend fun assess(incoming: PortalSemesterAttendance, previous: List<EduPrimeAttendanceEntity>): SemesterDecision {
        val state = dao.getState() ?: SemesterStateEntity()
        val previousCodes = previous.map { it.subjectCode }.toSet()
        val incomingCodes = incoming.records.map { it.subjectCode }.toSet()
        val decision = classifySemester(state.portalId, incoming.semesterId, previousCodes, incomingCodes)
        if (state.candidateKey != null && decision == SemesterDecision.UPDATE && incomingCodes != previousCodes) {
            return SemesterDecision.KEEP_CACHE
        }
        if (decision == SemesterDecision.REVIEW) {
            val key = candidateKey(incoming)
            dao.saveState(state.copy(candidateKey = key, candidateJson = gson.toJson(incoming),
                postponed = state.candidateKey == key && state.postponed))
        }
        return decision
    }

    internal suspend fun recordActivePortalId(portalId: String?) {
        val state = dao.getState() ?: SemesterStateEntity()
        if (state.candidateKey != null) return
        val next = state.copy(portalId = portalId ?: state.portalId)
        if (next != state) dao.saveState(next)
    }

    internal suspend fun postpone(key: String) {
        val state = dao.getState() ?: return
        if (state.candidateKey == key) dao.saveState(state.copy(postponed = true))
    }

    internal suspend fun confirm(key: String, now: Long = System.currentTimeMillis()): Boolean = db.withTransaction {
        val state = dao.getState() ?: return@withTransaction false
        if (state.candidateKey != key) return@withTransaction false
        val incoming = readCandidate(state) ?: return@withTransaction false
        check(incoming.records.isNotEmpty() && key == candidateKey(incoming))
        archiveActive(now)
        val rows = incoming.records.map { remote ->
            EduPrimeAttendanceEntity(remote.subjectCode, remote.subjectName, remote.conductedClasses,
                remote.attendedClasses, remote.attendancePercentage, now)
        }
        db.subjectDao().insertSubjects(rows.map { remote ->
            SubjectEntity(subjectCode = remote.subjectCode, subjectName = remote.subjectName ?: remote.subjectCode,
                facultyName = "", roomNumber = "", color = 0xFF2196F3.toInt(), isAttendanceSubject = true)
        })
        db.subjectMappingDao().insertAll(rows.map { remote ->
            SubjectMappingEntity(remote.subjectCode, remote.subjectName ?: remote.subjectCode, now, now)
        })
        attendance.syncAttendance(rows)
        db.attendanceSnapshotDao().updateSnapshot(rows.map {
            AttendanceSnapshotEntity(it.subjectCode, it.conductedClasses, it.attendedClasses, now)
        })
        dao.saveState(SemesterStateEntity(generation = state.generation + 1, portalId = incoming.semesterId))
        db.notificationDao().resolveSemesterNotifications()
        true
    }

    internal suspend fun archiveActive(now: Long) {
        val current = attendance.getAllAttendanceList()
        val mappings = db.subjectMappingDao().getAllMappingsList()
        val snapshots = db.attendanceSnapshotDao().getAllSnapshotsList()
        if (current.isNotEmpty() || mappings.isNotEmpty() || snapshots.isNotEmpty() ||
            db.subjectDao().getAllSubjectsList().isNotEmpty() || db.timetableDao().getAllTimetableEntriesList().isNotEmpty()) {
            val archiveId = dao.insertArchive(SemesterArchiveEntity(
                archivedAt = now, portalId = dao.getState()?.portalId, cumulativeJson = gson.toJson(current),
                mappingsJson = gson.toJson(mappings), snapshotsJson = gson.toJson(snapshots)
            ))
            val historicalLinks = db.timetableDao().getAllTimetableEntriesList().mapNotNull { it.subjectId }.distinct()
            for (id in historicalLinks) {
                val subject = db.subjectDao().getSubject(id) ?: continue
                if (subject.archiveId != null) {
                    val copy = db.subjectDao().insertSubject(subject.copy(id = 0, archiveId = archiveId))
                    db.timetableDao().reassignActiveSubject(id, copy)
                }
            }
            db.timetableDao().archiveActive(archiveId)
            db.subjectDao().archiveActive(archiveId)
        }
        db.subjectMappingDao().deleteAll()
    }

    private fun readCandidate(state: SemesterStateEntity): PortalSemesterAttendance? =
        state.candidateJson?.let { gson.fromJson(it, PortalSemesterAttendance::class.java) }

    private fun candidateKey(incoming: PortalSemesterAttendance): String {
        val identity = gson.toJson(listOf(incoming.semesterId) + incoming.records.map { it.subjectCode }.sorted())
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
