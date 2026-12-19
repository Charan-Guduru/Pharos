package com.vnrvjiet.attendancemonitor

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.*
import com.vnrvjiet.attendancemonitor.data.model.AttendanceStatus
import com.vnrvjiet.attendancemonitor.data.model.EduPrimeAttendanceRecord
import com.vnrvjiet.attendancemonitor.data.model.SyncStatus
import com.vnrvjiet.attendancemonitor.data.repository.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SemesterLifecycleTest {
    private val context = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun postponeAndConfirmPreserveHistoryAndIsolateActiveData() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val repository = seed(db)
            val pending = repository.review.first()!!
            repository.postpone(pending.key)
            assertTrue(repository.review.first()!!.postponed)
            assertEquals("OLD", db.eduPrimeAttendanceDao().getAllAttendanceList().single().subjectCode)
            assertEquals(2, db.timetableDao().getAllTimetableEntriesList().size)
            assertTrue(repository.confirm(pending.key))
            assertEquals("NEW", db.eduPrimeAttendanceDao().getAllAttendanceList().single().subjectCode)
            assertEquals("NEW", db.subjectDao().getAllSubjectsList().single().subjectCode)
            assertTrue(db.timetableDao().getAllTimetableEntriesList().isEmpty())
            val history = db.attendanceDao().getAllRecordsList().single()
            assertEquals("Portal evidence", history.verificationMessage)
            assertEquals("Old name", db.subjectDao().getBackupSubjects().first { it.archiveId != null }.subjectName)
            assertEquals("Lunch", db.timetableDao().getBackupTimetable().single { it.subjectId == null }.customName)
            assertNull(repository.review.first())
        } finally {
            db.close()
        }
    }

    @Test
    fun failedTransitionRollsBackArchiveAndLeavesPendingReview() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val repository = seed(db)
            val key = repository.review.first()!!.key
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_new BEFORE INSERT ON subjects WHEN NEW.subjectCode = 'NEW' BEGIN SELECT RAISE(ABORT, 'fixture'); END"
            )
            assertTrue(runCatching { repository.confirm(key) }.isFailure)
            assertEquals(key, repository.review.first()!!.key)
            assertTrue(db.semesterDao().getArchives().isEmpty())
            assertEquals(2, db.timetableDao().getAllTimetableEntriesList().size)
            assertEquals(1, db.attendanceDao().getAllRecordsList().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun backupRestoresArchivedRelationshipsAndScheduleOnlyEntries() = runBlocking {
        val source = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val target = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val settings = SettingsRepository(context.getSharedPreferences("semester_backup_fixture", 0))
        try {
            val repository = seed(source)
            assertTrue(repository.confirm(repository.review.first()!!.key))
            val backup = BackupRepository(source, settings).createBackupJson()
            BackupRepository(target, settings).restoreFromJson(backup).getOrThrow()
            val history = target.attendanceDao().getAllRecordsList().single()
            val archived = target.timetableDao().getBackupTimetable().single { it.id == history.timetableEntryId }
            assertNotNull(archived.archiveId)
            assertEquals(archived.archiveId, target.subjectDao().getBackupSubjects().single { it.id == archived.subjectId }.archiveId)
            assertEquals("Lunch", target.timetableDao().getBackupTimetable().single { it.subjectId == null }.customName)
            assertEquals("NEW", target.eduPrimeAttendanceDao().getAllAttendanceList().single().subjectCode)
            assertEquals("Portal evidence", history.verificationMessage)
        } finally {
            target.close()
            source.close()
        }
    }

    @Test
    fun legacyPortableRestoreArchivesDestinationAndPreservesImportedHistory() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            seed(db)
            val settings = SettingsRepository(context.getSharedPreferences("semester_legacy_fixture", 0))
            val json = """
                {"version":2,"createdAt":1,"subjectMappings":[],"settings":{"theme":"System","username":"","dob":""},
                "portableTimetable":[{"dayOfWeek":1,"startTime":"10:00 AM","endTime":"11:00 AM","subjectCode":"LEGACY","subjectName":"Legacy"},
                {"dayOfWeek":1,"startTime":"12:00 PM","endTime":"01:00 PM","subjectCode":"UNKNOWN","subjectName":"Lunch"}],
                "portableAttendanceHistory":[{"date":1,"dayOfWeek":1,"startTime":"10:00 AM","subjectCode":"LEGACY","status":"PRESENT","syncStatus":"PENDING","lastModified":2}]}
            """.trimIndent()
            BackupRepository(db, settings).restoreFromJson(json).getOrThrow()
            assertEquals(2, db.attendanceDao().getAllRecordsList().size)
            assertEquals("LEGACY", db.subjectDao().getAllSubjectsList().single().subjectCode)
            assertFalse(db.timetableDao().getAllTimetableEntriesList().single { it.customName == "Lunch" }.isAttendanceTracked)
            assertEquals(2, db.timetableDao().getBackupTimetable().count { it.archiveId != null })
        } finally {
            db.close()
        }
    }

    @Test
    fun versionOneRestoresAttendanceAndDoesNotImportLoginDetails() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val settings = SettingsRepository(context.getSharedPreferences("pharos_v1_${System.nanoTime()}", 0))
        try {
            val json = """
                {"version":1,"createdAt":1,"subjectMappings":[],
                "settings":{"theme":"System","username":"fixture-user","dob":"fixture-dob"},
                "subjects":[{"id":7,"subjectCode":"OLD","subjectName":"Old","facultyName":"","roomNumber":"",
                "color":0,"isAttendanceSubject":true}],
                "timetable":[{"id":5,"dayOfWeek":1,"startTime":"10:00 AM","endTime":"11:00 AM","subjectId":7}],
                "attendanceHistory":[{"id":3,"date":1,"timetableEntryId":5,"status":"PRESENT",
                "syncStatus":"PENDING","remarks":"Legacy remark","lastModified":2}]}
            """.trimIndent()
            val backup = BackupRepository(db, settings)
            backup.restoreFromJson(json).getOrThrow()
            assertTrue(db.timetableDao().getAllTimetableEntriesList().single().isAttendanceTracked)
            assertEquals("Legacy remark", db.attendanceDao().getAllRecordsList().single().remarks)
            assertEquals("", settings.getUsername())
            assertEquals("", settings.getDob())

            settings.saveCredentials("fixture-user", "fixture-password", "fixture-dob")
            val exported = backup.createBackupJson()
            assertFalse(exported.contains("fixture-user"))
            assertFalse(exported.contains("fixture-password"))
            assertFalse(exported.contains("fixture-dob"))
        } finally {
            db.close()
        }
    }

    @Test
    fun malformedAndAmbiguousBackupsLeaveSemesterAndRecordsIntact() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val settings = SettingsRepository(context.getSharedPreferences("pharos_invalid_${System.nanoTime()}", 0))
        try {
            seed(db)
            val backup = BackupRepository(db, settings)
            val original = com.google.gson.JsonParser.parseString(backup.createBackupJson()).asJsonObject
            val malformed = original.deepCopy().apply { addProperty("version", 3.1) }
            val ambiguous = original.deepCopy().apply {
                val history = getAsJsonArray("attendanceHistory")
                history.add(history[0].deepCopy())
            }
            val ambiguousPortable = """
                {"version":2,"createdAt":1,"subjectMappings":[],"settings":{"theme":"System"},
                "portableTimetable":[
                    {"dayOfWeek":1,"startTime":"10:00 AM","endTime":"11:00 AM","subjectCode":"A","subjectName":"A"},
                    {"dayOfWeek":1,"startTime":"10:00 AM","endTime":"12:00 PM","subjectCode":"A","subjectName":"A"}],
                "portableAttendanceHistory":[{"date":1,"dayOfWeek":1,"startTime":"10:00 AM","subjectCode":"A",
                    "status":"PRESENT","syncStatus":"PENDING","lastModified":2}]}
            """.trimIndent()
            assertTrue(backup.restoreFromJson(malformed.toString()).isFailure)
            assertTrue(backup.restoreFromJson(ambiguous.toString()).isFailure)
            assertTrue(backup.restoreFromJson(ambiguousPortable).isFailure)
            assertEquals("OLD", db.eduPrimeAttendanceDao().getAllAttendanceList().single().subjectCode)
            assertEquals("Portal evidence", db.attendanceDao().getAllRecordsList().single().verificationMessage)
            assertEquals(2, db.timetableDao().getAllTimetableEntriesList().size)
            assertTrue(db.semesterDao().getArchives().isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun confirmationWaitsForSynchronizationBoundary() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val releaseSync = CompletableDeferred<Unit>()
        try {
            val repository = seed(db)
            val key = repository.review.first()!!.key
            val sync = async(start = CoroutineStart.UNDISPATCHED) {
                SyncRepository.coordinator.withExclusiveAccess { releaseSync.await() }
            }
            val confirm = async(start = CoroutineStart.UNDISPATCHED) {
                SyncRepository.coordinator.withExclusiveAccess { repository.confirm(key) }
            }
            assertFalse(confirm.isCompleted)
            assertEquals("OLD", db.eduPrimeAttendanceDao().getAllAttendanceList().single().subjectCode)
            releaseSync.complete(Unit)
            sync.await()
            assertTrue(confirm.await())
        } finally {
            releaseSync.complete(Unit)
            db.close()
        }
    }

    private suspend fun seed(db: AppDatabase): SemesterRepository {
        val subject = db.subjectDao().insertSubject(SubjectEntity(subjectCode = "OLD", subjectName = "OLD",
            facultyName = "", roomNumber = "", color = 0, isAttendanceSubject = true))
        val period = db.timetableDao().insertTimetableEntry(TimetableEntryEntity(
            dayOfWeek = 1, startTime = "10:00 AM", endTime = "11:00 AM", subjectId = subject))
        db.timetableDao().insertTimetableEntry(TimetableEntryEntity(dayOfWeek = 1, startTime = "12:00 PM",
            endTime = "01:00 PM", subjectId = null, customName = "Lunch", isAttendanceTracked = false))
        db.attendanceDao().insertRecord(AttendanceRecordEntity(date = 1, timetableEntryId = period,
            status = AttendanceStatus.PRESENT, syncStatus = SyncStatus.PENDING, verificationMessage = "Portal evidence",
            remarks = null, lastModified = 2))
        db.subjectMappingDao().insertAll(listOf(SubjectMappingEntity("OLD", "Old name", 1, 1)))
        val old = EduPrimeAttendanceEntity("OLD", "Old name", 2, 1, 50.0, 2)
        db.eduPrimeAttendanceDao().syncAttendance(listOf(old))
        val repository = SemesterRepository(db)
        assertEquals(SemesterDecision.REVIEW, repository.assess(
            PortalSemesterAttendance(null, listOf(EduPrimeAttendanceRecord("NEW", "New name", 1, 1, 100.0))),
            listOf(old)
        ))
        return repository
    }
}
