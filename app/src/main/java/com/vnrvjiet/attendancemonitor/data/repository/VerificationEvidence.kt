package com.vnrvjiet.attendancemonitor.data.repository

import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceRecordEntity
import com.vnrvjiet.attendancemonitor.data.model.VerificationState
import com.vnrvjiet.attendancemonitor.data.model.requiresVerification

internal object VerificationEvidence {
    const val INVALID_PERIOD = "This timetable period has no valid attendance duration."
    const val MISSING_BASELINE = "There is no matching portal attendance or comparison baseline."
    const val HISTORICAL = "Portal totals cannot identify this period before the comparison baseline."
    const val AMBIGUOUS = "Portal totals cannot isolate this period's attendance."
    private val unavailable = setOf(INVALID_PERIOD, MISSING_BASELINE, HISTORICAL, AMBIGUOUS)

    fun label(record: AttendanceRecordEntity, eligible: Boolean): String = when {
        !record.status.requiresVerification -> "Not required"
        record.verificationState == VerificationState.VERIFIED -> "Verified"
        record.verificationState == VerificationState.MISMATCH -> "Mismatch"
        !eligible || record.verificationMessage in unavailable -> "Unverifiable"
        else -> "Pending"
    }
}
