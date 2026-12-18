package com.vnrvjiet.attendancemonitor.data.repository

import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.ui.screens.timetable.TimetableTimes
import org.junit.Assert.*
import org.junit.Test

class TimetableTimesTest {
    @Test
    fun compactMinutesKeepCustomSelectionAndExpandedMinutesCoverEveryValue() {
        assertEquals(listOf(0, 40), TimetableTimes.minuteOptions(false, 0))
        assertEquals(listOf(0, 40), TimetableTimes.minuteOptions(false, 40))
        assertEquals(listOf(0, 17, 40), TimetableTimes.minuteOptions(false, 17))
        assertEquals((0..59).toList(), TimetableTimes.minuteOptions(true, 17))
        assertEquals(listOf(0, 40, 59), TimetableTimes.minuteOptions(false, 59))
    }

    @Test
    fun timeParsingDistinguishesMidnightNoonAndAfternoon() {
        assertEquals(0, TimetableTimes.parse("12:00 AM"))
        assertEquals(720, TimetableTimes.parse("12:00 PM"))
        assertEquals(820, TimetableTimes.parse("1:40 pm"))
        assertEquals("12:00 PM", TimetableTimes.display(720))
        assertEquals("12:00 AM", TimetableTimes.display(0))
        assertEquals(12, TimetableTimes.hourOnWheel(720))
        for (time in listOf("00:00 AM", "13:00 PM", "09:60 AM", "09:00", "09:00 AM extra")) {
            assertNull(TimetableTimes.parse(time))
        }
    }

    @Test
    fun usualHoursAreInclusive() {
        assertTrue(TimetableTimes.isUnusualStart("08:59 AM"))
        assertFalse(TimetableTimes.isUnusualStart("09:00 AM"))
        assertFalse(TimetableTimes.isUnusualStart("06:00 PM"))
        assertTrue(TimetableTimes.isUnusualStart("06:01 PM"))
        assertTrue(TimetableTimes.isUnusualStart("12:00 AM"))
        assertFalse(TimetableTimes.isUnusualStart("12:00 PM"))
    }

    @Test
    fun emptyDayStartsAtNineAndEarlierGapIsNotFilled() {
        assertDefaults("09:00 AM", "10:00 AM", emptyList())
        assertDefaults("11:00 AM", "12:00 PM", listOf(period("10:00 AM", "11:00 AM")))
    }

    @Test
    fun defaultsUseLatestActiveEndRegardlessOfRowOrderOrTracking() {
        val lunch = period("12:00 PM", "01:40 PM").copy(subjectId = null, customName = "Lunch", isAttendanceTracked = false)
        assertDefaults("01:40 PM", "02:40 PM", listOf(lunch, period("09:00 AM", "10:00 AM")))
        assertDefaults("03:40 PM", "04:40 PM", listOf(
            period("02:40 PM", "03:40 PM"),
            period("09:00 AM", "10:00 AM"),
            period("07:00 PM", "08:00 PM").copy(archiveId = 3),
            period("07:00 PM", "08:00 PM").copy(dayOfWeek = 2)
        ))
        assertDefaults("01:17 PM", "02:17 PM", listOf(period("12:00 PM", "01:17 PM")))
    }

    @Test
    fun editKeepsExactTimesAndInvalidRangesDoNotDriveDefaults() {
        val existing = period("9:17 AM", "10:29 AM")
        val defaults = TimetableTimes.defaults(existing, 1, listOf(period("05:00 PM", "06:00 PM")))
        assertEquals(TimetableTimes.PeriodDefaults("9:17 AM", "10:29 AM"), defaults)
        assertDefaults("09:00 AM", "10:00 AM", listOf(period("malformed", "11:00 PM"), period("10:00 PM", "09:00 PM")))
        assertDefaults("11:00 PM", "", listOf(period("10:00 PM", "11:00 PM")))
        assertDefaults("11:59 PM", "", listOf(period("10:00 PM", "11:59 PM")))
    }

    @Test
    fun nextDefaultRecalculatesAfterTheLatestPeriodIsDeletedOrArchived() {
        val earlier = period("10:00 AM", "11:00 AM")
        val later = period("01:17 PM", "02:17 PM")
        assertDefaults("02:17 PM", "03:17 PM", listOf(earlier, later))
        assertDefaults("11:00 AM", "12:00 PM", listOf(earlier))
        assertDefaults("11:00 AM", "12:00 PM", listOf(earlier, later.copy(archiveId = 3)))
    }

    @Test
    fun validationRejectsMalformedAndOverlappingPeriodsButAllowsAdjacentAndInPlaceEdits() {
        val saved = period("10:00 AM", "11:00 AM").copy(id = 7)
        val entries = listOf(saved, saved.copy(id = 8, archiveId = 4, endTime = "12:00 PM"))
        assertNotNull(TimetableTimes.validationError("10:30 AM", "11:30 AM", 1, entries))
        assertNotNull(TimetableTimes.validationError("11:00 PM", "12:00 AM", 1, entries))
        assertNotNull(TimetableTimes.validationError("11:00 AM", "", 1, entries))
        assertNull(TimetableTimes.validationError("11:00 AM", "11:45 AM", 1, entries))
        assertNull(TimetableTimes.validationError("10:00 AM", "11:00 AM", 1, entries, editingId = 7))
        assertNull(TimetableTimes.validationError("06:01 PM", "07:00 PM", 1, entries))
    }

    private fun assertDefaults(start: String, end: String, entries: List<TimetableEntryEntity>) {
        assertEquals(TimetableTimes.PeriodDefaults(start, end), TimetableTimes.defaults(null, 1, entries))
    }

    private fun period(start: String, end: String) =
        TimetableEntryEntity(dayOfWeek = 1, startTime = start, endTime = end, subjectId = 1)
}
