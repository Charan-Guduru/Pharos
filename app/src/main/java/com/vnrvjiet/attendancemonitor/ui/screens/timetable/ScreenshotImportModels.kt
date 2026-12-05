package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import android.graphics.Rect
import java.util.UUID

/**
 * Temporary model representing a cell extracted via OCR.
 */
data class OcrCell(
    val text: String,
    val boundingBox: Rect?,
    val confidence: Float? = null
)

/**
 * Draft model of a single timetable entry before it is saved to the database.
 * This holds the recognized layout and allows for uncertainty.
 */
data class DraftTimetableEntry(
    val id: String = UUID.randomUUID().toString(),
    val dayOfWeek: Int, // 1 to 6
    val startTime: String,
    val endTime: String,
    val recognizedText: String,
    val subjectCode: String? = null,
    val isScheduleOnly: Boolean = false,
    val isUncertain: Boolean = false,
    val durationUnits: Int = 1 // Support for merged cells/labs
)
