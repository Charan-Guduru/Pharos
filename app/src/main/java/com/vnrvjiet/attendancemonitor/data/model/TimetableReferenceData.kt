package com.vnrvjiet.attendancemonitor.data.model

import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectMappingEntity

/**
 * Represents the external Timetable Reference JSON format (Format B).
 */
data class TimetableReferenceData(
    val format: String,
    val version: Int,
    val dayOfWeekConvention: String,
    val portableTimetable: List<PortableTimetableEntry>,
    val subjectMappings: List<SubjectMappingEntity>? = null,
    val notes: String? = null
)
