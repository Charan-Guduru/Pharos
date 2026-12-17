package com.vnrvjiet.attendancemonitor.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class EduPrimeAttendanceParserTest {
    @Test
    fun acceptsNewCodesAndValidZeroCounts() {
        val records = EduPrimeAttendanceParser.parse(
            table(
                "<tr><th>NEW-101</th><td>3 / 4</td></tr>" +
                    "<tr><th>NEW-102</th><td>0/0</td></tr>" +
                    "<tr><th>Total</th><td>3/4</td></tr>"
            )
        )
        assertEquals(listOf("NEW-101", "NEW-102"), records.map { it.subjectCode })
        assertEquals(listOf(75.0, 0.0), records.map { it.attendancePercentage })
    }

    @Test
    fun rejectsInvalidCountsEvenWhenAnotherRowIsValid() {
        for (counts in listOf("abc/2", "1/abc", "1/2/3", "1", "-1/2", "3/2", "1/99999999999")) {
            assertInvalid(table("<tr><th>VALID</th><td>1/2</td></tr><tr><th>INVALID</th><td>$counts</td></tr>"))
        }
    }

    @Test
    fun rejectsUnrecognizedTablesAndUnexplainedEmptyResponses() {
        assertInvalid("<table><tr><th>Different header</th></tr></table>")
        assertInvalid(table(""))
        assertInvalid(table("<tr><th>Total</th><td>0/0</td></tr>"))
        assertInvalid(table("<tr><td>No data</td></tr>"))
    }

    private fun table(rows: String): String =
        "<table><tr><th>Subject</th><th>Cumulative</th></tr>$rows</table>"

    private fun assertInvalid(html: String) {
        try {
            EduPrimeAttendanceParser.parse(html)
            fail("Expected an invalid portal response")
        } catch (exception: SyncException) {
            assertEquals(SyncFailure.INVALID_RESPONSE, exception.category)
        }
    }
}
