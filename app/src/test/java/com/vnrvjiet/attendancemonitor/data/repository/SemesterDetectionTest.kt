package com.vnrvjiet.attendancemonitor.data.repository

import org.junit.Assert.assertEquals
import org.junit.Test

class SemesterDetectionTest {
    private val previous = setOf("A", "B")

    @Test
    fun unchangedCodesOrOneAdditionAreNormal() {
        assertEquals(SemesterDecision.UPDATE, classifySemester(null, null, previous, previous))
        assertEquals(SemesterDecision.UPDATE, classifySemester(null, null, previous, previous + "C"))
    }

    @Test
    fun subsetEmptyAndKnownSameSemesterElectiveChangeKeepTheCache() {
        assertEquals(SemesterDecision.KEEP_CACHE, classifySemester(null, null, previous, setOf("A")))
        assertEquals(SemesterDecision.KEEP_CACHE, classifySemester("1", "2", previous, emptySet()))
        assertEquals(SemesterDecision.KEEP_CACHE, classifySemester("1", "1", previous, setOf("A", "C")))
    }

    @Test
    fun changedIdAndAmbiguousReplacementRequireReview() {
        assertEquals(SemesterDecision.REVIEW, classifySemester("1", "2", previous, previous))
        assertEquals(SemesterDecision.REVIEW, classifySemester(null, null, previous, setOf("A", "C")))
        assertEquals(SemesterDecision.REVIEW, classifySemester(null, null, previous, setOf("C", "D")))
    }

    @Test
    fun explicitSubjectNameIsReadWithoutChangingIdentity() {
        val records = EduPrimeAttendanceParser.parse("""
            <table><tr><th>Code</th><th>Subject Name</th><th>Cumulative</th></tr>
            <tr><th>A</th><td>Corrected Name</td><td>1/2</td></tr></table>
        """.trimIndent())
        assertEquals("A", records.single().subjectCode)
        assertEquals("Corrected Name", records.single().subjectName)
    }
}
