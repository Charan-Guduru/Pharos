package com.vnrvjiet.attendancemonitor.data.repository

import com.vnrvjiet.attendancemonitor.data.model.EduPrimeAttendanceRecord

internal data class PortalSemesterAttendance(val semesterId: String?, val records: List<EduPrimeAttendanceRecord>)

internal enum class SemesterDecision { UPDATE, KEEP_CACHE, REVIEW }

internal fun classifySemester(
    previousId: String?, incomingId: String?, previous: Set<String>, incoming: Set<String>
): SemesterDecision {
    if (incoming.isEmpty()) return SemesterDecision.KEEP_CACHE
    if (previousId != null && incomingId != null && previousId != incomingId) return SemesterDecision.REVIEW
    if ((previous - incoming).isEmpty()) return SemesterDecision.UPDATE
    return if ((incoming - previous).isNotEmpty() && (previousId == null || incomingId == null)) {
        SemesterDecision.REVIEW
    } else {
        SemesterDecision.KEEP_CACHE
    }
}
