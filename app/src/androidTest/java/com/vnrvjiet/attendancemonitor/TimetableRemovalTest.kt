package com.vnrvjiet.attendancemonitor

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.*
import com.vnrvjiet.attendancemonitor.data.model.AttendanceStatus
import com.vnrvjiet.attendancemonitor.data.model.SyncStatus
import com.vnrvjiet.attendancemonitor.data.model.VerificationState
import com.vnrvjiet.attendancemonitor.data.repository.RoomTimetableRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimetableRemovalTest {
    @Test
    fun removingAnImportedEntryAndLunchUpdatesTheActiveScheduleFlow() = withDatabase { db ->
        val repo = RoomTimetableRepository(db)
        val subjectId = seedSubject(db)
        repo.insertTimetableEntries(listOf(period(subjectId), lunch()))
        val initial = repo.getAllTimetableEntries().first()
        val imported = initial.single { it.subjectId != null }

        val observed = mutableListOf<List<TimetableEntryEntity>>()
        val ready = CompletableDeferred<Unit>()
        withTimeout(5_000) {
            val collector = launch {
                repo.getAllTimetableEntries().take(2).collect {
                    observed.add(it)
                    ready.complete(Unit)
                }
            }
            ready.await()
            assertTrue(repo.removePeriod(imported.id, 0))
            collector.join()
        }
        assertEquals(initial.toSet(), observed.first().toSet())
        assertEquals("Lunch", observed.last().single().customName)
        assertTrue(repo.removePeriod(observed.last().single().id, 0))
        assertTrue(db.timetableDao().getBackupTimetable().isEmpty())
        assertEquals(subjectId, db.subjectDao().getAllSubjectsList().single().id)
        assertTrue(db.semesterDao().getArchives().isEmpty())
    }

    @Test
    fun removalKeepsRecordedAttendanceNamedSubjectAndUnrelatedRows() = withDatabase { db ->
        val repo = RoomTimetableRepository(db)
        val subjectId = seedSubject(db)
        val entryId = repo.insertTimetableEntry(period(subjectId))
        val otherId = repo.insertTimetableEntry(period(subjectId).copy(dayOfWeek = 3))
        val record = seedHistory(db, entryId)
        val cached = EduPrimeAttendanceEntity("TEST", "Portal name", 10, 8, 80.0, 5)
        db.eduPrimeAttendanceDao().syncAttendance(listOf(cached))

        assertTrue(repo.removePeriod(entryId, 0))
        val archived = db.timetableDao().getBackupTimetable().single { it.id == entryId }
        val historicalSubject = db.subjectDao().getBackupSubjects().single { it.id == archived.subjectId }
        assertNotNull(archived.archiveId)
        assertEquals(archived.archiveId, historicalSubject.archiveId)
        assertEquals("Mapped Name", historicalSubject.subjectName)
        assertEquals("TEST", historicalSubject.subjectCode)
        assertEquals("01:17 PM", archived.startTime)
        assertEquals(record, db.attendanceDao().getAllRecordsList().single())
        assertEquals(otherId, repo.getAllTimetableEntries().first().single().id)
        assertEquals(subjectId, db.subjectDao().getAllSubjectsList().single().id)
        assertEquals(cached, db.eduPrimeAttendanceDao().getAllAttendanceList().single())
        assertFalse(repo.removePeriod(entryId, 0))
        assertEquals(record, db.attendanceDao().getAllRecordsList().single())
    }

    @Test
    fun copyMondayPreservesHistoryAndRejectsStaleSemesterRequests() = withDatabase { db ->
        val repo = RoomTimetableRepository(db)
        val subjectId = seedSubject(db)
        val mondayId = repo.insertTimetableEntry(lunch().copy(dayOfWeek = 1))
        val tuesdayId = repo.insertTimetableEntry(period(subjectId))
        val history = seedHistory(db, tuesdayId)
        db.semesterDao().saveState(SemesterStateEntity(generation = 3))

        assertFalse(repo.removePeriod(tuesdayId, expectedGeneration = 2))
        assertFalse(repo.copyMonday(day = 2, expectedGeneration = 2))
        assertTrue(repo.copyMonday(day = 2, expectedGeneration = 3))
        assertEquals(mondayId, repo.getTimetableForDay(1).first().single().id)
        assertEquals("Lunch", repo.getTimetableForDay(2).first().single().customName)
        assertEquals(history, db.attendanceDao().getAllRecordsList().single())
        assertNotNull(db.timetableDao().getBackupTimetable().single { it.id == tuesdayId }.archiveId)
    }

    @Test
    fun failureRollsBackArchiveAndLeavesThePeriodActive() = withDatabase { db ->
        val repo = RoomTimetableRepository(db)
        val subjectId = seedSubject(db)
        val entryId = repo.insertTimetableEntry(period(subjectId))
        val history = seedHistory(db, entryId)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_archive BEFORE UPDATE OF archiveId ON timetable BEGIN SELECT RAISE(ABORT, 'test failure'); END"
        )

        assertTrue(runCatching { repo.removePeriod(entryId, 0) }.isFailure)
        assertEquals(entryId, repo.getAllTimetableEntries().first().single().id)
        assertTrue(db.semesterDao().getArchives().isEmpty())
        assertEquals(1, db.subjectDao().getBackupSubjects().size)
        assertEquals(history, db.attendanceDao().getAllRecordsList().single())
    }

    private fun withDatabase(test: suspend (AppDatabase) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().context
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            test(db)
        } finally {
            db.close()
        }
    }

    private suspend fun seedSubject(db: AppDatabase): Long {
        db.subjectMappingDao().insertAll(listOf(SubjectMappingEntity("TEST", "Mapped Name", 1, 1)))
        return db.subjectDao().insertSubject(SubjectEntity(subjectCode = "TEST", subjectName = "Name",
            facultyName = "", roomNumber = "", color = 0, isAttendanceSubject = true))
    }

    private suspend fun seedHistory(db: AppDatabase, entryId: Long): AttendanceRecordEntity {
        val record = AttendanceRecordEntity(date = 1, timetableEntryId = entryId, status = AttendanceStatus.PRESENT,
            syncStatus = SyncStatus.PENDING, verificationState = VerificationState.VERIFIED,
            verificationMessage = "Verified evidence", remarks = "Kept remark", lastModified = 2)
        return record.copy(id = db.attendanceDao().insertRecord(record))
    }

    private fun period(subjectId: Long) =
        TimetableEntryEntity(dayOfWeek = 2, startTime = "01:17 PM", endTime = "02:17 PM", subjectId = subjectId)

    private fun lunch() = TimetableEntryEntity(dayOfWeek = 2, startTime = "12:00 PM", endTime = "01:00 PM",
        subjectId = null, customName = "Lunch", isAttendanceTracked = false)
}
