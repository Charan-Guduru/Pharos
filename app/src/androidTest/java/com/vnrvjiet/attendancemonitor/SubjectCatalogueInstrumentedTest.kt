package com.vnrvjiet.attendancemonitor

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.*
import com.vnrvjiet.attendancemonitor.data.model.*
import com.vnrvjiet.attendancemonitor.data.repository.*
import com.vnrvjiet.attendancemonitor.ui.screens.timetable.ScanAssignment
import com.vnrvjiet.attendancemonitor.ui.screens.timetable.ScanSubject
import com.vnrvjiet.attendancemonitor.ui.screens.timetable.ScreenshotSubjectMatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SubjectCatalogueInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun renameReactsAcrossTheCatalogueAndExistingPeriodsAndKeepsTheId() = runBlocking {
        val db = openMemory()
        try {
            val oldId = db.subjectDao().insertSubject(subject("CODE", "Portal name"))
            val entry = db.timetableDao().insertTimetableEntry(period(oldId))
            db.attendanceDao().insertRecord(record(entry))
            db.eduPrimeAttendanceDao().syncAttendance(listOf(portal("CODE"), portal("MISSING")))
            val mappings = SubjectMappingRepository(db)
            val reactive = async {
                withTimeout(5_000) { RoomSubjectRepository(db.subjectDao()).getAllSubjects().first { rows ->
                    rows.any { it.subjectName == "Advanced Data Analysis" }
                } }
            }
            assertTrue(mappings.saveNames(mapOf("CODE" to "Advanced Data Analysis", "MISSING" to "New Name"), 0))
            val catalogue = reactive.await()
            assertEquals(oldId, catalogue.single { it.subjectCode == "CODE" }.id)
            val savedPeriod = db.timetableDao().getAllTimetableEntriesList().single()
            assertEquals(oldId, savedPeriod.subjectId)
            assertEquals("10:00 AM", savedPeriod.startTime)
            assertEquals(entry, db.attendanceDao().getAllRecordsList().single().timetableEntryId)
            assertEquals("New Name", catalogue.single { it.subjectCode == "MISSING" }.subjectName)
            val match = ScreenshotSubjectMatcher(catalogue.map {
                ScanSubject(it.id, it.subjectCode, it.subjectName, "Portal name", it.isAttendanceSubject)
            }).suggest("ADA")
            assertEquals(ScanAssignment.Subject(oldId), match.automatic)
            db.withTransaction {
                db.eduPrimeAttendanceDao().syncAttendance(listOf(portal("CODE", "Updated portal name"), portal("MISSING")))
                mappings.reconcile()
            }
            assertEquals("Advanced Data Analysis", db.subjectDao().getCatalogue().single { it.id == oldId }.subjectName)
            assertEquals(2, db.subjectDao().getAllSubjectsList().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun legacyDuplicatesReconcileOnlyExactCodesWithTheSameAttendanceRole() = withMemory { db ->
        val first = db.subjectDao().insertSubject(subject("CURRENT", "First"))
        val duplicate = db.subjectDao().insertSubject(subject("CURRENT", "Duplicate"))
        val differentRole = db.subjectDao().insertSubject(subject("CURRENT", "Activity", tracked = false))
        val old = db.subjectDao().insertSubject(subject("OBSOLETE", "Old"))
        val local = db.subjectDao().insertSubject(subject("LOCAL", "Library", tracked = false))
        val duplicatePeriod = db.timetableDao().insertTimetableEntry(period(duplicate))
        val activity = db.timetableDao().insertTimetableEntry(period(differentRole).copy(isAttendanceTracked = false))
        val stalePeriod = db.timetableDao().insertTimetableEntry(period(old))
        db.attendanceDao().insertRecord(record(duplicatePeriod))
        db.subjectMappingDao().insertAll(listOf(SubjectMappingEntity("OBSOLETE", "Stale mapping", 1, 1)))
        db.eduPrimeAttendanceDao().syncAttendance(listOf(portal("CURRENT")))
        repeat(2) { db.withTransaction { SubjectMappingRepository(db).reconcile() } }
        val catalogue = db.subjectDao().getCatalogue()
        assertEquals(setOf(first, local), catalogue.distinctSubjectCodes().map { it.id }.toSet())
        assertFalse(catalogue.any { it.id == old })
        val active = db.timetableDao().getAllTimetableEntriesList().associateBy { it.id }
        assertEquals(first, active.getValue(duplicatePeriod).subjectId)
        assertEquals(differentRole, active.getValue(activity).subjectId)
        assertEquals(old, active.getValue(stalePeriod).subjectId)
        assertEquals(duplicatePeriod, db.attendanceDao().getAllRecordsList().single().timetableEntryId)
        assertFalse(AttendanceRules.eligible(active.getValue(stalePeriod), catalogue.find { it.id == old }))
        assertFalse(SubjectMappingRepository(db).saveNames(mapOf("OBSOLETE" to "Incorrect"), 0))
    }

    @Test
    fun pendingSemesterDoesNotLeakReusedCodeAndArchivedNamesStayFrozen() = withMemory { db ->
        val old = db.subjectDao().insertSubject(subject("REUSED", "Historical name"))
        db.timetableDao().insertTimetableEntry(period(old))
        val previous = listOf(portal("REUSED"))
        db.eduPrimeAttendanceDao().syncAttendance(previous)
        db.semesterDao().saveState(SemesterStateEntity(portalId = "old"))
        val repo = SemesterRepository(db)
        val incoming = PortalSemesterAttendance("new", listOf(
            EduPrimeAttendanceRecord("REUSED", "New name", 2, 1, 50.0),
            EduPrimeAttendanceRecord("NEW_ONLY", "New subject", 1, 1, 100.0)
        ))
        assertEquals(SemesterDecision.REVIEW, repo.assess(incoming, previous))
        val candidate = repo.review.first { it != null }!!
        repo.postpone(candidate.key)
        assertEquals(listOf(old), db.subjectDao().getCatalogue().map { it.id })
        assertTrue(repo.confirm(candidate.key))
        assertTrue(db.timetableDao().getAllTimetableEntriesList().isEmpty())
        assertFalse(SubjectMappingRepository(db).saveNames(mapOf("REUSED" to "Stale edit"), 0))
        assertTrue(SubjectMappingRepository(db).saveNames(mapOf("REUSED" to "Renamed new subject"), 1))
        assertNotEquals(old, db.subjectDao().getCatalogue().single { it.subjectCode == "REUSED" }.id)
        assertEquals("Historical name", db.subjectDao().getSubject(old)?.subjectName)
    }

    @Test
    fun staleLinkCanBeRestoredAndCorrectedWithoutReassigningAttendanceHistory() = withMemory { source ->
        val archive = source.semesterDao().insertArchive(SemesterArchiveEntity(archivedAt = 1,
            portalId = "old", cumulativeJson = "[]", mappingsJson = "[]", snapshotsJson = "[]"))
        val obsolete = source.subjectDao().insertSubject(subject("SAME", "Archived subject").copy(archiveId = archive))
        source.subjectDao().insertSubject(subject("SAME", "Current subject"))
        source.eduPrimeAttendanceDao().syncAttendance(listOf(portal("SAME")))
        val staleId = source.timetableDao().insertTimetableEntry(period(obsolete))
        source.attendanceDao().insertRecord(record(staleId))
        val settings = SettingsRepository(context.getSharedPreferences("subject_catalogue_backup_test", 0))
        val json = BackupRepository(source, settings).createBackupJson()
        val db = openMemory()
        try {
            BackupRepository(db, settings).restoreFromJson(json).getOrThrow()
            val stale = db.timetableDao().getAllTimetableEntriesList().single()
            val current = db.subjectDao().getCatalogue().single()
            assertNotEquals(current.id, stale.subjectId)
            db.withTransaction { RoomTimetableRepository(db).editPeriod(stale, stale.copy(subjectId = current.id)) }
            val fixed = db.timetableDao().getAllTimetableEntriesList().single()
            assertEquals(current.id, fixed.subjectId)
            assertNotEquals(stale.id, fixed.id)
            val history = db.attendanceDao().getAllRecordsList().single()
            val historicalPeriod = db.timetableDao().getBackupTimetable().single { it.id == history.timetableEntryId }
            assertEquals(stale.id, historicalPeriod.id)
            assertNotNull(historicalPeriod.archiveId)
            assertEquals("Archived subject", db.subjectDao().getSubject(historicalPeriod.subjectId!!)?.subjectName)
            assertEquals("Evidence", history.verificationMessage)
        } finally {
            db.close()
        }
    }

    @Test
    fun renamedSubjectPersistsWhenDatabaseReopens() = runBlocking {
        val name = "subject_catalogue_${System.nanoTime()}.db"
        val first = Room.databaseBuilder(context, AppDatabase::class.java, name).build()
        val id = try {
            first.eduPrimeAttendanceDao().syncAttendance(listOf(portal("PERSIST")))
            assertTrue(SubjectMappingRepository(first).saveNames(mapOf("PERSIST" to "Saved Name"), 0))
            first.subjectDao().getCatalogue().single().id
        } finally { first.close() }
        val reopened = Room.databaseBuilder(context, AppDatabase::class.java, name).build()
        try {
            val subject = reopened.subjectDao().getAllSubjects().first().single()
            assertEquals(id, subject.id)
            assertEquals("Saved Name", subject.subjectName)
        } finally {
            reopened.close()
            context.deleteDatabase(name)
        }
        Unit
    }

    private fun openMemory() = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()

    private fun withMemory(block: suspend (AppDatabase) -> Unit) = runBlocking {
        val db = openMemory()
        try { block(db) } finally { db.close() }
    }

    private fun subject(code: String, name: String, tracked: Boolean = true) =
        SubjectEntity(subjectCode = code, subjectName = name, facultyName = "", roomNumber = "", color = 0,
            isAttendanceSubject = tracked)

    private fun portal(code: String, name: String = "Portal name") =
        EduPrimeAttendanceEntity(code, name, 2, 1, 50.0, 1)

    private fun period(subject: Long) =
        TimetableEntryEntity(dayOfWeek = 1, startTime = "10:00 AM", endTime = "11:00 AM", subjectId = subject)

    private fun record(entry: Long) = AttendanceRecordEntity(date = 1, timetableEntryId = entry,
        status = AttendanceStatus.PRESENT, syncStatus = SyncStatus.PENDING, verificationState = VerificationState.VERIFIED,
        verificationMessage = "Evidence", remarks = "History", lastModified = 2)
}
