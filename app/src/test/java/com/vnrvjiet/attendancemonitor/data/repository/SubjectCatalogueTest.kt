package com.vnrvjiet.attendancemonitor.data.repository

import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectEntity
import com.vnrvjiet.attendancemonitor.data.model.PortableTimetableEntry
import com.vnrvjiet.attendancemonitor.ui.screens.timetable.JsonTimetableReview
import org.junit.Assert.*
import org.junit.Test

class SubjectCatalogueTest {
    @Test
    fun selectorUsesStableExactCodeAndKeepsNonAttendanceSubjects() {
        val older = subject(10, "CODE", true)
        val duplicate = subject(13, "CODE", true)
        val conflict = subject(4, "CODE", false)
        val sameNameDifferentCode = subject(5, "OTHER", true)
        val nonAttendance = subject(6, "LOCAL", false)
        val choices = listOf(duplicate, conflict, older, sameNameDifferentCode, nonAttendance).distinctSubjectCodes()
        assertEquals(setOf(10L, 5L, 6L), choices.map { it.id }.toSet())
    }

    @Test
    fun jsonRequiresReviewByExactCodeAndKeepsCustomEventsUnlinked() {
        fun period(code: String) = PortableTimetableEntry(1, "10:00 AM", "11:00 AM", code, "Same name")
        val review = JsonTimetableReview(listOf(period("CURRENT"), period("PAST"), period(""), period("UNKNOWN")),
            emptyList(), 4)
        val online = review.withCatalogue(setOf("CURRENT"), hasPortal = true)
        assertEquals(setOf("PAST"), online.blockedCodes)
        assertTrue(online.newCodes.isEmpty())
        val offline = review.withCatalogue(setOf("CURRENT"), hasPortal = false)
        assertEquals(setOf("PAST"), offline.newCodes)
        assertTrue(offline.blockedCodes.isEmpty())
    }

    private fun subject(id: Long, code: String, tracked: Boolean) =
        SubjectEntity(id, code, "Same name", "", "", 0, tracked)
}
