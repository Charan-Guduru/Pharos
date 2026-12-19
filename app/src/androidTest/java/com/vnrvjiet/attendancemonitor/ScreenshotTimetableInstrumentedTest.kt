package com.vnrvjiet.attendancemonitor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceRecordEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.data.model.AttendanceStatus
import com.vnrvjiet.attendancemonitor.data.model.SyncStatus
import com.vnrvjiet.attendancemonitor.data.model.VerificationState
import com.vnrvjiet.attendancemonitor.data.repository.RoomTimetableRepository
import com.vnrvjiet.attendancemonitor.ui.screens.timetable.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScreenshotTimetableInstrumentedTest {
    private data class Period(val day: Int, val from: Int, val until: Int, val name: String)
    private val times = listOf(600, 660, 720, 780, 820, 880, 940, 1000)
    private val expected = listOf(
        Period(1, 0, 1, "WT"), Period(1, 1, 2, "MLA"), Period(1, 2, 3, "DE"),
        Period(1, 4, 6, "OE-II"), Period(1, 6, 7, "PE-II"),
        Period(2, 0, 1, "MLA"), Period(2, 1, 2, "DE"), Period(2, 2, 3, "WT"),
        Period(2, 4, 5, "Internship"), Period(2, 5, 6, "Sports/ECA/CCA/Library"), Period(2, 6, 7, "MTP"),
        Period(3, 0, 3, "DE&ML LAB / WT LAB"), Period(3, 4, 5, "PE-II"), Period(3, 5, 7, "Ancient Wisdom (AW)"),
        Period(4, 0, 3, "ACS LAB"), Period(4, 4, 5, "WT"), Period(4, 5, 6, "DE"), Period(4, 6, 7, "MLA"),
        Period(5, 0, 1, "MLA"), Period(5, 1, 2, "WT"), Period(5, 2, 3, "PE-II"), Period(5, 4, 7, "DE&ML LAB / WT LAB"),
        Period(6, 0, 1, "OE-II"), Period(6, 1, 2, "PE-II"), Period(6, 2, 3, "DE"), Period(6, 4, 7, "Internship")
    ) + (1..6).map { Period(it, 3, 4, "Lunch") }

    @Test
    fun originalCollegeTimetableRunsFromImageFileToAll32DraftEntries() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val encoded = instrumentation.context.assets.open("timetable_reference.png.b64").bufferedReader().use { it.readText() }
        val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
        val file = kotlin.io.path.createTempFile(context.cacheDir.toPath(), "timetable-", ".png").toFile()
        try {
            file.writeBytes(bytes)
            val table = ScreenshotOcr.extract(context, android.net.Uri.fromFile(file)) {}
            verify(table)
            assertEquals((1..6).toSet(), table.entries.map { it.day }.toSet())

            val catalogue = listOf(
                ScanSubject(1, "C01", "Web Technology", "Web Technology", true),
                ScanSubject(2, "C02", "Machine Learning Applications", "Machine Learning Applications", true),
                ScanSubject(3, "C03", "Data Engineering", "Data Engineering", true),
                ScanSubject(4, "C04", "Ancient Wisdom", "Ancient Wisdom", true),
                ScanSubject(5, "C05", "DE&ML Lab", "DE&ML Lab", true),
                ScanSubject(6, "C06", "WT Lab", "WT Lab", true)
            )
            val matcher = ScreenshotSubjectMatcher(catalogue)
            val automatic = mapOf("WT" to 1L, "MLA" to 2L, "DE" to 3L, "Ancient Wisdom (AW)" to 4L)
                .mapKeys { scannedSubjectKey(it.key) }
            for (entry in table.entries) {
                val suggestion = matcher.suggest(entry.text)
                val subjectId = automatic[scannedSubjectKey(entry.text)]
                when {
                    subjectId != null -> assertEquals(entry.text, ScanAssignment.Subject(subjectId), suggestion.automatic)
                    suggestion.automatic == ScanAssignment.Event("Lunch") -> {
                        assertEquals(780, table.time(entry).start)
                        assertEquals(820, table.time(entry).end)
                    }
                    else -> assertNull(entry.text, suggestion.automatic)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun renderedReferenceRunsThroughMlKitAndReconstructsAll32Entries() = runBlocking {
        verify(ScreenshotOcr.extract(render(1f)))
    }

    @Test
    fun croppedSmallerDarkReferenceRunsThroughSamePipeline() = runBlocking {
        val original = render(.79f, dark = true)
        val cropped = Bitmap.createBitmap(original, 16, 18, original.width - 30, original.height - 32)
        verify(ScreenshotOcr.extract(cropped))
    }

    @Test
    fun rotatedScreenshotKeepsItsTimetable() = runBlocking {
        val original = render(1f)
        val rotation = android.graphics.Matrix().apply { postRotate(90f) }
        val rotated = Bitmap.createBitmap(original, 0, 0, original.width, original.height, rotation, true)
        verify(ScreenshotOcr.extract(rotated))
    }

    @Test
    fun unreadableHeadersNeverCreateDefaultPeriods() = runBlocking {
        val original = render(.79f)
        val floor = (.79f * 202f).toInt()
        val cropped = Bitmap.createBitmap(original, 0, floor, original.width, original.height - floor)
        val result = ScreenshotOcr.extract(cropped)
        assertTrue(result.columns.none { it.valid })
        assertTrue(result.entries.none { result.time(it).valid })
    }

    private fun verify(scan: ScanTable) {
        val want = expected.map { "${it.day} ${times[it.from]}-${times[it.until]} ${scannedSubjectKey(it.name)}" }.toSet()
        val got = scan.entries.map {
            val time = scan.time(it)
            "${it.day} ${time.start}-${time.end} ${scannedSubjectKey(it.text)}"
        }.toSet()
        val correct = got.intersect(want).size
        val details = "Correct $correct/32; columns=${scan.columns}; missing=${want - got}; unexpected=${got - want}"
        assertEquals(details, times.zipWithNext(), scan.columns.map { it.start to it.end })
        assertEquals(details, want, got)
        assertEquals(32, scan.entries.size)
        assertTrue(scan.entries.none { it.confirmSpan })
        // No active EduPrime catalogue is injected into this fixture.
        val matcher = ScreenshotSubjectMatcher(emptyList())
        assertEquals(6, scan.entries.count { matcher.suggest(it.text).automatic == ScanAssignment.Event("Lunch") })
        assertEquals(26, scan.entries.count { matcher.suggest(it.text).automatic == null })
        assertFalse(scan.entries.any { scan.time(it).start == 540 })
    }

    private fun render(scale: Float, dark: Boolean = false): Bitmap {
        val image = Bitmap.createBitmap((1840 * scale).toInt(), (1000 * scale).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.scale(scale, scale)
        canvas.drawColor(if (dark) Color.rgb(27, 32, 44) else Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dark) Color.rgb(235, 240, 248) else Color.rgb(24, 24, 24)
            textSize = 27f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            strokeWidth = 3f
            textAlign = Paint.Align.CENTER
        }
        val edges = floatArrayOf(245f, 441f, 674f, 909f, 1084f, 1319f, 1563f, 1785f)
        val top = 202f
        val rowHeight = 105f
        val header = 86f
        val bottom = top + rowHeight * 6
        canvas.drawLine(55f, header, edges.last(), header, paint)
        canvas.drawLine(55f, top, edges.last(), top, paint)
        canvas.drawLine(55f, bottom, edges.last(), bottom, paint)
        canvas.drawLine(55f, header, 55f, bottom, paint)
        for (x in edges) canvas.drawLine(x, header, x, top, paint)
        for (day in 1..6) {
            val y = top + rowHeight * (day - 1)
            val dayPeriods = expected.filter { it.day == day }
            val boundaries = dayPeriods.flatMap { listOf(it.from, it.until) }.distinct()
            for (boundary in boundaries) {
                canvas.drawLine(edges[boundary], y, edges[boundary], y + rowHeight, paint)
            }
            if (day < 6) {
                canvas.drawLine(55f, y + rowHeight, edges[3], y + rowHeight, paint)
                canvas.drawLine(edges[4], y + rowHeight, edges.last(), y + rowHeight, paint)
            }
            paint.textAlign = Paint.Align.LEFT
            canvas.drawText(listOf("MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY")[day - 1],
                65f, y + rowHeight / 2 + 8f, paint)
            paint.textAlign = Paint.Align.CENTER
            for (period in dayPeriods.filter { it.name != "Lunch" }) {
                val x = (edges[period.from] + edges[period.until]) / 2
                val lines = when (period.name) {
                    "Sports/ECA/CCA/Library" -> listOf("Sports/ECA/", "CCA/Library")
                    "Ancient Wisdom (AW)" -> listOf("Ancient Wisdom", "(AW)")
                    else -> listOf(period.name)
                }
                lines.forEachIndexed { index, line ->
                    canvas.drawText(line, x, y + rowHeight / 2 + 8f + (index - (lines.size - 1) / 2f) * 32f, paint)
                }
            }
        }
        for (column in 0..6) {
            val x = (edges[column] + edges[column + 1]) / 2
            canvas.drawText(TimetableTimes.display(times[column]).replace(':', '.'), x, 135f, paint)
            canvas.drawText(TimetableTimes.display(times[column + 1]).replace(':', '.'), x, 170f, paint)
        }
        for ((i, line) in "LUNCH".withIndex()) {
            canvas.drawText(line.toString(), (edges[3] + edges[4]) / 2, top + 150f + 76f * i, paint)
        }
        return image
    }

    @Test
    fun rejectsDuplicatesAndReplacementsPreserveHistoryAndUnrelatedDays() = withDatabase { db ->
        val repo = RoomTimetableRepository(db)
        val subject = db.subjectDao().insertSubject(SubjectEntity(0, "ACTIVE", "Active", "", "", 0, true))
        val old = db.timetableDao().insertTimetableEntry(entry(1, subject))
        db.timetableDao().insertTimetableEntry(entry(3, subject))
        db.attendanceDao().insertRecord(AttendanceRecordEntity(date = 1, timetableEntryId = old,
            status = AttendanceStatus.PRESENT, syncStatus = SyncStatus.PENDING,
            verificationState = VerificationState.VERIFIED, verificationMessage = "Evidence", remarks = "Local note", lastModified = 2))
        val incoming = entry(1, null)
        assertNull(repo.planScreenshotImport(listOf(incoming, incoming), 0))
        assertNull(repo.planScreenshotImport(listOf(entry(1, -1)), 0))
        assertNull(repo.planScreenshotImport(listOf(incoming), 99))
        val plan = repo.planScreenshotImport(listOf(incoming), 0)!!
        assertEquals(1, plan.conflicts)
        assertFalse(repo.importScreenshot(plan, replaceDays = false))
        assertTrue(repo.importScreenshot(plan, replaceDays = true))
        assertFalse(repo.importScreenshot(plan, replaceDays = true))
        val active = db.timetableDao().getAllTimetableEntriesList()
        assertEquals(setOf(1, 3), active.map { it.dayOfWeek }.toSet())
        assertNull(active.single { it.dayOfWeek == 1 }.subjectId)
        val archived = db.timetableDao().getBackupTimetable().single { it.id == old }
        assertNotNull(archived.archiveId)
        assertEquals("Active", db.subjectDao().getBackupSubjects().single { it.id == archived.subjectId }.subjectName)
        val history = db.attendanceDao().getAllRecordsList().single()
        assertEquals("Evidence", history.verificationMessage)
        assertEquals("Local note", history.remarks)
    }

    @Test
    fun databaseFailureRollsBackRemovalAndAllNewPeriods() = withDatabase { db ->
        val repo = RoomTimetableRepository(db)
        val old = db.timetableDao().insertTimetableEntry(entry(1, null).copy(customName = "Previous event"))
        val periods = listOf(entry(1, null), entry(2, null))
        val plan = repo.planScreenshotImport(periods, 0)!!
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_screenshot BEFORE INSERT ON timetable WHEN NEW.dayOfWeek = 2 BEGIN SELECT RAISE(ABORT, 'fixture'); END"
        )
        assertTrue(runCatching { repo.importScreenshot(plan, replaceDays = true) }.isFailure)
        assertEquals(old, db.timetableDao().getAllTimetableEntriesList().single().id)
        assertTrue(db.semesterDao().getArchives().isEmpty())
    }

    private fun entry(day: Int, subject: Long?) = TimetableEntryEntity(dayOfWeek = day, startTime = "10:00 AM",
        endTime = "11:00 AM", subjectId = subject, customName = if (subject == null) "New event" else null,
        isAttendanceTracked = subject != null)

    private fun withDatabase(block: suspend (AppDatabase) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            block(db)
        } finally {
            db.close()
        }
    }
}
