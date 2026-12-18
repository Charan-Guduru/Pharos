package com.vnrvjiet.attendancemonitor

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.*
import com.vnrvjiet.attendancemonitor.data.model.*
import com.vnrvjiet.attendancemonitor.data.repository.*
import com.vnrvjiet.attendancemonitor.ui.screens.dashboard.WholeDayConfirmation
import com.vnrvjiet.attendancemonitor.ui.screens.history.HistoryItem
import com.vnrvjiet.attendancemonitor.ui.screens.history.HistoryItemCard
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhaseCAttendanceInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val date = 1L
    private val subject = SubjectEntity(0, "COURSE", "Sample course", "", "", 0, true)

    @Test
    fun wholeDayActionsRespectConflictsAndDatesAndRefreshRecords() = runBlocking {
        withDatabase { db ->
            val subjectId = db.subjectDao().insertSubject(subject)
            val plain = insertPeriod(db, subjectId)
            val replaceable = insertPeriod(db, subjectId)
            val verified = insertPeriod(db, subjectId)
            val sport = insertPeriod(db, subjectId)
            val annotated = insertPeriod(db, subjectId)
            insertPeriod(db, null)
            insertPeriod(db, subjectId, archiveId = 7)
            val nonAttendance = db.subjectDao().insertSubject(subject.copy(subjectCode = "EVENT", isAttendanceSubject = false))
            insertPeriod(db, nonAttendance)
            val dao = db.attendanceDao()
            dao.insertRecord(record(replaceable))
            dao.insertRecord(record(verified).copy(verificationState = VerificationState.VERIFIED))
            dao.insertRecord(record(sport).copy(status = AttendanceStatus.SPORTS_EVENT, remarks = "Team match"))
            dao.insertRecord(record(annotated).copy(remarks = "Keep note"))
            dao.insertRecord(record(plain).copy(date = 2))
            val cumulative = EduPrimeAttendanceEntity("COURSE", "Sample course", 10, 8, 80.0, 1)
            db.eduPrimeAttendanceDao().syncAttendance(listOf(cumulative))
            val repo = DashboardAttendanceRepository(db)
            val absent = repo.plan(date, 1, AttendanceStatus.ABSENT)
            assertEquals(5, absent.periods.size)
            assertEquals(2, absent.affectedCount)
            assertEquals(1, absent.replacements)
            assertEquals(3, absent.protectedCount)
            assertEquals(4, dao.getRecordsForDateList(date).size)
            val refresh = async { withTimeout(5_000) { dao.getRecordsForDate(date).first { it.size == 5 } } }
            assertTrue(repo.apply(absent))
            assertEquals(2, refresh.await().count { it.status == AttendanceStatus.ABSENT })
            assertFalse(repo.apply(absent))
            val holiday = repo.plan(date, 1, AttendanceStatus.HOLIDAY)
            assertTrue(repo.apply(holiday))
            val finalRecords = dao.getRecordsForDateList(date)
            assertEquals(5, finalRecords.size)
            assertEquals(2, finalRecords.count { it.status == AttendanceStatus.HOLIDAY })
            assertEquals(VerificationState.VERIFIED, finalRecords.single { it.timetableEntryId == verified }.verificationState)
            assertEquals("Team match", finalRecords.single { it.timetableEntryId == sport }.remarks)
            assertEquals("Keep note", finalRecords.single { it.timetableEntryId == annotated }.remarks)
            assertEquals(AttendanceStatus.PRESENT, dao.getRecordsForDateList(2).single().status)
            assertEquals(cumulative, db.eduPrimeAttendanceDao().getAllAttendanceList().single())
        }
    }

    @Test
    fun failedWriteRollsBackTheWholeDay() = runBlocking {
        withDatabase { db ->
            val subjectId = db.subjectDao().insertSubject(subject)
            insertPeriod(db, subjectId)
            val second = insertPeriod(db, subjectId)
            val repo = DashboardAttendanceRepository(db)
            val plan = repo.plan(date, 1, AttendanceStatus.ABSENT)
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_second BEFORE INSERT ON attendance_records " +
                    "WHEN NEW.timetableEntryId = $second BEGIN SELECT RAISE(ABORT, 'fixture'); END"
            )
            assertTrue(runCatching { repo.apply(plan) }.isFailure)
            assertTrue(db.attendanceDao().getRecordsForDateList(date).isEmpty())
        }
    }

    @Test
    fun specialRemarksAndVerificationSurviveArchiveAndBackup() = runBlocking {
        withDatabase { db ->
            withDatabase { restored ->
                val subjectId = db.subjectDao().insertSubject(subject)
                val entryId = insertPeriod(db, subjectId)
                val repo = DashboardAttendanceRepository(db)
                assertTrue(repo.record(entryId, date, 1, AttendanceStatus.HACKATHON, "Project demo"))
                val dao = db.attendanceDao()
                val saved = dao.getRecordsForDateList(date).single()
                dao.updateVerification(saved.id, VerificationState.MISMATCH, "Portal evidence")
                val updated = dao.getRecordsForDateList(date).single()
                assertEquals(saved.copy(verificationState = VerificationState.MISMATCH, verificationMessage = "Portal evidence"), updated)
                assertTrue(RoomTimetableRepository(db).removePeriod(entryId, expectedGeneration = 0))
                val settings = SettingsRepository(context.getSharedPreferences("phase_c_backup_test", 0))
                BackupRepository(restored, settings).restoreFromJson(BackupRepository(db, settings).createBackupJson()).getOrThrow()
                val result = restored.attendanceDao().getAllRecordsList().single()
                assertEquals(AttendanceStatus.HACKATHON, result.status)
                assertEquals("Project demo", result.remarks)
                assertEquals("Portal evidence", result.verificationMessage)
                assertEquals(VerificationState.MISMATCH, result.verificationState)
                assertNotNull(restored.timetableDao().getBackupTimetable().single().archiveId)
            }
        }
    }

    @Test
    fun cancelDoesNotApplyWholeDayAction() {
        val plan = WholeDayPlan(date, 1, AttendanceStatus.ABSENT,
            listOf(WholeDayPeriod(TimetableEntryEntity(1, 1, "09:00 AM", "10:00 AM", 1), emptyList())))
        var cancelled = false
        var confirmed = false
        compose.setContent {
            MaterialTheme {
                WholeDayConfirmation(plan, { confirmed = true }, { cancelled = true })
            }
        }
        compose.onNodeWithText("1 of 1 eligible periods will change.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(cancelled)
        assertFalse(confirmed)
    }

    @Test
    fun historyShowsReasonRemarksAndEvidenceIndependently() {
        val entry = TimetableEntryEntity(1, 1, "09:00 AM", "10:00 AM", 1)
        val record = record(1).copy(status = AttendanceStatus.VOLUNTEER, remarks = "Helped at registration",
            verificationState = VerificationState.MISMATCH, verificationMessage = "Portal evidence")
        compose.setContent {
            MaterialTheme {
                HistoryItemCard(HistoryItem(record, entry, subject.copy(id = 1), "Mon"))
            }
        }
        compose.onNodeWithText("Sample course").performClick()
        compose.onNodeWithText("Recorded reason").assertIsDisplayed()
        compose.onNodeWithText("Helped at registration").assertIsDisplayed()
        compose.onNodeWithText("Verification explanation").assertIsDisplayed()
        compose.onNodeWithText("Portal evidence").assertIsDisplayed()
    }

    private suspend fun withDatabase(block: suspend (AppDatabase) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            block(db)
        } finally {
            db.close()
        }
    }

    private suspend fun insertPeriod(db: AppDatabase, subjectId: Long?, archiveId: Long? = null) =
        db.timetableDao().insertTimetableEntry(TimetableEntryEntity(dayOfWeek = 1, startTime = "09:00 AM",
            endTime = "10:00 AM", subjectId = subjectId, isAttendanceTracked = subjectId != null, archiveId = archiveId))

    private fun record(entryId: Long) = AttendanceRecordEntity(date = date, timetableEntryId = entryId,
        status = AttendanceStatus.PRESENT, syncStatus = SyncStatus.PENDING, remarks = null, lastModified = 3)
}
