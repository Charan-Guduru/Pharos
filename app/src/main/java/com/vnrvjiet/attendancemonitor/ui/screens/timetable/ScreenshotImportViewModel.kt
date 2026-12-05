package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import android.app.Application
import android.content.Context
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.data.repository.RoomTimetableRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

sealed class ImportState {
    object Idle : ImportState()
    object Analyzing : ImportState()
    data class Success(val draftEntries: List<DraftTimetableEntry>) : ImportState()
    data class Error(val message: String) : ImportState()
}

class ScreenshotImportViewModel(application: Application) : AndroidViewModel(application) {
    private val TAG = "ScreenshotImport"

    private val db = AppDatabase.getDatabase(application)
    private val timetableRepo = RoomTimetableRepository(db.timetableDao())

    private val _importState = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState = _importState.asStateFlow()

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    fun resetState() {
        _importState.value = ImportState.Idle
    }

    fun updateDraft(index: Int, draft: DraftTimetableEntry) {
        val currentState = _importState.value
        if (currentState is ImportState.Success) {
            val updated = currentState.draftEntries.toMutableList()
            if (index in updated.indices) {
                updated[index] = draft
                _importState.value = ImportState.Success(updated)
            }
        }
    }

    fun deleteDraft(index: Int) {
        val currentState = _importState.value
        if (currentState is ImportState.Success) {
            val updated = currentState.draftEntries.toMutableList()
            if (index in updated.indices) {
                updated.removeAt(index)
                _importState.value = ImportState.Success(updated)
            }
        }
    }
    
    fun confirmImport() {
        val currentState = _importState.value
        if (currentState is ImportState.Success) {
            viewModelScope.launch {
                val subjects = db.subjectDao().getAllSubjectsList()
                val finalEntities = currentState.draftEntries.mapNotNull { draft ->
                    if (draft.isUncertain) return@mapNotNull null
                    
                    val subjectIdToSave = if (!draft.isScheduleOnly && !draft.subjectCode.isNullOrEmpty()) {
                        subjects.find { it.subjectCode == draft.subjectCode }?.id
                    } else null
                    
                    // We only import if it's a schedule event, or if it successfully matched a real subject
                    if (!draft.isScheduleOnly && subjectIdToSave == null) return@mapNotNull null
                    
                    TimetableEntryEntity(
                        dayOfWeek = draft.dayOfWeek,
                        startTime = draft.startTime,
                        endTime = draft.endTime,
                        subjectId = subjectIdToSave,
                        customName = if (draft.isScheduleOnly) draft.recognizedText else null,
                        isAttendanceTracked = !draft.isScheduleOnly
                    )
                }
                
                // Transactional Import: Replace only the specified days to preserve others if needed, 
                // or clear all if the user wants. The safest approach for now is inserting with REPLACE,
                // which relies on unique constraints or manual cleanup. Given the existing TimetableDao,
                // we'll simply insert. In a full release, we might prompt "Replace existing?"
                timetableRepo.insertTimetableEntries(finalEntities)
                _importState.value = ImportState.Idle
            }
        }
    }

    fun processImage(context: Context, uri: Uri) {
        _importState.value = ImportState.Analyzing
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val image = InputImage.fromFilePath(context, uri)
                val result = recognizer.process(image).await()

                val extractedCells = mutableListOf<OcrCell>()
                for (block in result.textBlocks) {
                    for (line in block.lines) {
                        extractedCells.add(
                            OcrCell(
                                text = line.text,
                                boundingBox = line.boundingBox,
                                confidence = line.confidence
                            )
                        )
                    }
                }
                
                val draftEntries = reconstructTimetable(extractedCells)
                if (draftEntries.isNotEmpty()) {
                    _importState.value = ImportState.Success(draftEntries)
                } else {
                    _importState.value = ImportState.Error("No recognizable timetable structure found.")
                }

            } catch (e: Exception) {
                Log.e(TAG, "OCR Processing failed", e)
                _importState.value = ImportState.Error("Failed to process image: ${e.message}")
            }
        }
    }

    private fun reconstructTimetable(cells: List<OcrCell>): List<DraftTimetableEntry> {
        val drafts = mutableListOf<DraftTimetableEntry>()

        if (cells.isEmpty()) return drafts

        val validCells = cells.filter { it.text.isNotBlank() && it.boundingBox != null }

        // 1. Group into vertical rows based on overlapping center Y coordinates
        val rows = mutableListOf<MutableList<OcrCell>>()
        validCells.sortedBy { it.boundingBox!!.centerY() }.forEach { cell ->
            val cy = cell.boundingBox!!.centerY()
            // We use a relatively generous threshold (e.g., cell height) to cluster lines on the same physical row
            val cellHeight = cell.boundingBox!!.height()
            val existingRow = rows.find { row ->
                val rowCy = row.first().boundingBox!!.centerY()
                Math.abs(cy - rowCy) < cellHeight
            }
            if (existingRow != null) {
                existingRow.add(cell)
            } else {
                rows.add(mutableListOf(cell))
            }
        }

        // Sort each row left-to-right
        rows.forEach { it.sortBy { cell -> cell.boundingBox!!.left } }

        // 2. Identify Time Headers (Columns)
        // We look for the first row that is predominantly time signatures to establish our X-coordinate timeline
        val timeHeaders = mutableListOf<Pair<Int, String>>() // Pair of (CenterX, TimeString)
        val timeRegex = Regex("(?i)\\b(1[0-2]|0?[1-9])\\s*:\\s*[0-5][0-9]\\b")
        
        for (row in rows) {
            val timeCells = row.filter { timeRegex.containsMatchIn(it.text) }
            if (timeCells.size >= 2) { // Strong indicator this is the header row
                timeCells.forEach { cell ->
                    // Extract just the start time for simplicity of mapping
                    val match = timeRegex.find(cell.text)
                    if (match != null) {
                        timeHeaders.add(Pair(cell.boundingBox!!.centerX(), formatTimeAmPm(match.value)))
                    }
                }
                break // We found the header row, stop looking
            }
        }

        // Sort headers left-to-right
        timeHeaders.sortBy { it.first }
        
        // Fallback default times if no header row was found
        val defaultTimes = listOf(
            "09:00 AM", "10:00 AM", "11:00 AM", "12:00 PM", "01:00 PM", "02:00 PM", "03:00 PM", "04:00 PM"
        )

        // 3. Process the actual subject rows
        val weekdayKeywords = listOf("mon", "tue", "wed", "thu", "fri", "sat")

        var currentDay = 1
        for (row in rows) {
            val firstCell = row.firstOrNull() ?: continue
            val firstText = firstCell.text.lowercase().trim()

            // Check if the row starts with a weekday
            val dayIndex = weekdayKeywords.indexOfFirst { firstText.startsWith(it) }
            val isWeekdayRow = dayIndex >= 0

            if (isWeekdayRow) {
                currentDay = dayIndex + 1
            } else if (!weekdayKeywords.any { firstText.contains(it) } && !isWeekdayRow) {
                // If it's not a day row, and we aren't tracking a day yet, skip it (likely a header)
                continue 
            }

            var columnCounter = 0
            
            for (cell in row) {
                val text = cell.text.lowercase().trim()

                // Skip the weekday label itself
                if (isWeekdayRow && cell == firstCell) continue

                // Skip pure time headers if they got clustered here
                val isPureTime = text.matches(Regex(".*\\d{1,2}:\\d{2}.*"))
                if (isPureTime || text.contains("time") || text.contains("period") || text.contains("day")) continue

                // Skip noise like isolated punctuation
                if (text.length <= 1) continue

                val isScheduleOnly = text.contains("lunch") || text.contains("break") || text.contains("library") || text.contains("sports")
                val isLab = text.contains("lab") || text.contains("practical") || (cell.boundingBox!!.width() > (cell.boundingBox!!.height() * 3))

                // Heuristic mapping of time based on column position (Phase 6.1 fix)
                // We use the cell's horizontal center to guess the period block
                val cx = cell.boundingBox!!.centerX()
                var startTime = "09:00 AM"
                
                if (timeHeaders.isNotEmpty()) {
                    // Find the closest time header column
                    val closestHeader = timeHeaders.minByOrNull { Math.abs(it.first - cx) }
                    if (closestHeader != null) {
                        startTime = closestHeader.second
                    }
                } else {
                    // Fallback sequential mapping if no headers found
                    startTime = defaultTimes.getOrElse(columnCounter) { "09:00 AM" }
                }

                // Determine End Time
                val endTime = calculateEndTime(startTime, if (isLab) 3 else 1)

                drafts.add(
                    DraftTimetableEntry(
                        dayOfWeek = currentDay,
                        startTime = startTime,
                        endTime = endTime,
                        recognizedText = cell.text,
                        isScheduleOnly = isScheduleOnly,
                        isUncertain = true,
                        durationUnits = if (isLab) 3 else 1
                    )
                )
                
                // If it's a lab, increment column counter more to skip overlapping periods
                columnCounter += if (isLab) 3 else 1
            }
        }

        return drafts
    }

    private fun formatTimeAmPm(rawTime: String): String {
        try {
            val parts = rawTime.replace(" ", "").split(":")
            val hour = parts[0].toInt()
            val min = parts[1]
            val suffix = if (hour in 8..11) "AM" else "PM"
            val fmtHour = if (hour > 12) hour - 12 else hour
            val finalHourStr = if (fmtHour < 10) "0$fmtHour" else "$fmtHour"
            return "$finalHourStr:$min $suffix"
        } catch (e: Exception) {
            return "09:00 AM" // safe fallback
        }
    }

    private fun calculateEndTime(startStr: String, durationHours: Int): String {
        try {
            val parts = startStr.split(":", " ")
            if (parts.size >= 3) {
                var hour = parts[0].toInt()
                val min = parts[1]
                var amPm = parts[2]
                
                if (amPm == "PM" && hour != 12) hour += 12
                if (amPm == "AM" && hour == 12) hour = 0
                
                hour += durationHours
                
                if (hour >= 12) {
                    amPm = "PM"
                    if (hour > 12) hour -= 12
                } else {
                    amPm = "AM"
                    if (hour == 0) hour = 12
                }
                
                val hrStr = if (hour < 10) "0$hour" else "$hour"
                return "$hrStr:$min $amPm"
            }
        } catch (e: Exception) {
            // ignore
        }
        return "10:00 AM"
    }
}
