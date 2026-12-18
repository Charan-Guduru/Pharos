package com.vnrvjiet.attendancemonitor.data.repository

import com.vnrvjiet.attendancemonitor.data.model.EduPrimeAttendanceRecord
import org.jsoup.Jsoup

internal object EduPrimeAttendanceParser {
    private val countsPattern = Regex("""([0-9]+)\s*/\s*([0-9]+)""")
    private val totalLabels = setOf("total", "grand total")

    fun parse(html: String): List<EduPrimeAttendanceRecord> {
        val table = Jsoup.parse(html).select("table").firstOrNull { candidate ->
            candidate.selectFirst("tr")?.text()?.contains("Cumulative", ignoreCase = true) == true
        } ?: invalidResponse()

        val subjectNameColumn = table.selectFirst("tr")?.children()?.indexOfFirst {
            it.text().trim().equals("Subject Name", ignoreCase = true)
        } ?: -1
        val records = table.select("tr").drop(1).filter { it.text().isNotBlank() }.mapNotNull { row ->
            val label = row.children().firstOrNull()?.text()?.trim().orEmpty()
            if (label.trimEnd(':').lowercase() in totalLabels) return@mapNotNull null

            val subjectCode = row.selectFirst("th")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                ?: invalidResponse()
            val counts = row.select("td").lastOrNull()?.text()?.trim().orEmpty()
            val match = countsPattern.matchEntire(counts) ?: invalidResponse()
            val attended = match.groupValues[1].toIntOrNull() ?: invalidResponse()
            val conducted = match.groupValues[2].toIntOrNull() ?: invalidResponse()
            if (attended > conducted) invalidResponse()

            EduPrimeAttendanceRecord(
                subjectCode = subjectCode,
                subjectName = row.children().getOrNull(subjectNameColumn)?.text()?.takeIf { it.isNotBlank() }
                    ?: subjectCode,
                conductedClasses = conducted,
                attendedClasses = attended,
                attendancePercentage = if (conducted == 0) 0.0 else attended.toDouble() / conducted * 100
            )
        }

        if (records.isEmpty() || records.map { it.subjectCode }.toSet().size != records.size) {
            invalidResponse()
        }
        return records
    }

    private fun invalidResponse(): Nothing = throw SyncException(SyncFailure.INVALID_RESPONSE)
}
