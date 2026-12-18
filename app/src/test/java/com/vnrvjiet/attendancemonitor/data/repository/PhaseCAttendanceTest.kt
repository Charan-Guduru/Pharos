package com.vnrvjiet.attendancemonitor.data.repository

import com.vnrvjiet.attendancemonitor.data.local.entity.*
import com.vnrvjiet.attendancemonitor.data.model.*
import com.vnrvjiet.attendancemonitor.ui.screens.statistics.LeaveSelection
import com.vnrvjiet.attendancemonitor.ui.screens.statistics.calculateLeaveForecast
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class PhaseCAttendanceTest {
    private val monday = LocalDate.of(2026, 12, 21)
    private val zone = ZoneId.systemDefault()
    private val date = monday.atStartOfDay(zone).toInstant().toEpochMilli()
    private val hour = 3_600_000L
    private val lab = period(1, "09:00 AM", "12:00 PM")
    private val lecture = period(2, "01:00 PM", "02:00 PM")
    private val subject = SubjectEntity(1, "LAB", "Lab", "", "", 0, true)
    private val totals = EduPrimeAttendanceEntity("LAB", "Lab", 10, 8, 80.0, date - hour)

    @Test
    fun oneSelectedLabCountsThreeUnitsAndUnselectedLectureIsPresent() {
        val result = forecast(LeaveSelection(setOf(lab.id)))
        assertEquals(80.0, result.current!!, 0.00001)
        assertEquals(9.0 / 14 * 100, result.projected!!, 0.00001)
        assertEquals(3L, result.missedUnits)
        assertTrue(result.subjects.single().belowThreshold)
        assertEquals(listOf(true, false), result.days.single().periods.map { it.selected })
    }

    @Test
    fun wholeDayAndMultiplePeriodsAreEquivalentAndClearAllMissesNothing() {
        val whole = forecast(LeaveSelection())
        val both = forecast(LeaveSelection(setOf(lab.id, lecture.id)))
        val cleared = forecast(LeaveSelection(emptySet()))
        assertEquals(whole, both)
        assertEquals(4L, whole.missedUnits)
        assertEquals(0L, cleared.missedUnits)
        assertEquals(12.0 / 14 * 100, cleared.projected!!, 0.00001)
        assertTrue(cleared.subjects.isEmpty())
    }

    @Test
    fun archiveEventNonAttendanceAndLocallyRecordedPeriodsAreExcluded() {
        val event = period(3, "12:00 PM", "01:00 PM").copy(subjectId = null, isAttendanceTracked = false)
        val archived = lecture.copy(id = 4, archiveId = 8)
        val nonAttendance = lecture.copy(id = 5, subjectId = 2)
        val subjectOff = subject.copy(id = 2, subjectCode = "OFF", isAttendanceSubject = false)
        val record = record(lab.id, AttendanceStatus.PRESENT, remarks = "Original note")
        val result = calculateLeaveForecast(listOf(totals), listOf(lab, lecture, event, archived, nonAttendance),
            listOf(subject, subjectOff), listOf(record), mapOf(date to LeaveSelection()), emptyMap(), date, zone)
        assertEquals(1L, result.missedUnits)
        val periods = result.days.single().periods.associateBy { it.id }
        assertNull(periods[4])
        assertFalse(periods.getValue(3).selectable)
        assertFalse(periods.getValue(5).selectable)
        assertEquals("Original note", record.remarks)
        assertEquals(8, totals.attendedClasses)
    }

    @Test
    fun zeroConductedHasNoCurrentPercentageAndDatesCanSelectIndependently() {
        val tuesday = monday.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val next = lecture.copy(id = 3, dayOfWeek = 2)
        val result = calculateLeaveForecast(listOf(totals.copy(conductedClasses = 0, attendedClasses = 0)),
            listOf(lab, lecture, next), listOf(subject), emptyList(),
            mapOf(date to LeaveSelection(emptySet()), tuesday to LeaveSelection(setOf(next.id))),
            emptyMap(), date, zone)
        assertNull(result.current)
        assertNull(result.subjects.single().current)
        assertEquals(80.0, result.projected!!, 0.00001)
        assertEquals(1L, result.missedUnits)
        assertFalse(result.subjects.single().belowThreshold)
    }

    @Test
    fun elapsedAndAlreadySyncedPeriodsAreNotAddedToTheProjection() {
        val result = calculateLeaveForecast(listOf(totals.copy(lastSyncedAt = date + 13 * hour)),
            listOf(lab, lecture), listOf(subject), emptyList(), mapOf(date to LeaveSelection()),
            emptyMap(), date + 12 * hour, zone)
        assertEquals(1L, result.missedUnits)
        assertEquals(8.0 / 11 * 100, result.projected!!, 0.00001)
    }

    @Test
    fun verificationCountsAFullLabAndPreservesSpecialStatusAndRemarks() {
        val claim = record(lab.id, AttendanceStatus.HACKATHON, remarks = "Recorded separately")
        val verified = compare(listOf(claim), listOf(lab), 13, 11).single()
        assertEquals(VerificationState.VERIFIED, verified.verificationState)
        assertEquals(AttendanceStatus.HACKATHON, verified.status)
        assertEquals("Recorded separately", verified.remarks)
        assertNotEquals(verified.remarks, verified.verificationMessage)
        assertEquals("Verified", VerificationEvidence.label(verified, false))
    }

    @Test
    fun mismatchAmbiguousPendingAndHolidayAreDistinct() {
        val absent = record(lab.id, AttendanceStatus.ABSENT)
        val mismatch = compare(listOf(absent), listOf(lab), 13, 11).single()
        assertEquals("Mismatch", VerificationEvidence.label(mismatch, true))
        val mixed = compare(listOf(absent, record(lecture.id, AttendanceStatus.PRESENT)),
            listOf(lab, lecture), 14, 9)
        assertTrue(mixed.all { VerificationEvidence.label(it, true) == "Unverifiable" })
        val notPosted = compare(listOf(absent), listOf(lab), 10, 8).single()
        assertEquals("Pending", VerificationEvidence.label(notPosted, true))
        val holiday = absent.copy(status = AttendanceStatus.HOLIDAY)
        assertEquals("Not required", VerificationEvidence.label(holiday, true))
        assertTrue(compare(listOf(holiday), listOf(lab), 10, 8).isEmpty())
    }

    @Test
    fun missingEarlierRecordPreventsAttributingTheAggregateToALaterClaim() {
        val lateClaim = record(lecture.id, AttendanceStatus.PRESENT)
        val result = compare(listOf(lateClaim), listOf(lab, lecture), 11, 9).single()
        assertEquals("Unverifiable", VerificationEvidence.label(result, true))
    }

    private fun forecast(selection: LeaveSelection) = calculateLeaveForecast(
        listOf(totals), listOf(lab, lecture), listOf(subject), emptyList(), mapOf(date to selection),
        emptyMap(), date, zone
    )

    private fun compare(records: List<AttendanceRecordEntity>, entries: List<TimetableEntryEntity>, conducted: Int, attended: Int) =
        AttendanceComparisonRepository().compare(records, entries, listOf(subject),
            listOf(EduPrimeAttendanceRecord("LAB", "Lab", conducted, attended, 0.0)),
            listOf(AttendanceSnapshotEntity("LAB", 10, 8, date + 8 * hour)), date + 16 * hour).second

    private fun period(id: Long, start: String, end: String) = TimetableEntryEntity(id, 1, start, end, 1)

    private fun record(id: Long, status: AttendanceStatus, remarks: String? = null) =
        AttendanceRecordEntity(id, date, id, status, SyncStatus.PENDING, remarks = remarks, lastModified = date)
}
