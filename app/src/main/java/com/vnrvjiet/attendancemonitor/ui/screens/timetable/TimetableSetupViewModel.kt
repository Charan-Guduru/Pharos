package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectMappingEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.data.repository.RoomSubjectRepository
import com.vnrvjiet.attendancemonitor.data.repository.RoomTimetableRepository
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.vnrvjiet.attendancemonitor.data.model.BackupData
import com.vnrvjiet.attendancemonitor.data.model.PortableTimetableEntry
import com.vnrvjiet.attendancemonitor.data.model.TimetableReferenceData
import com.vnrvjiet.attendancemonitor.data.repository.SubjectMappingRepository
import com.vnrvjiet.attendancemonitor.util.TimeUtils
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class TimetableSetupUiState(
    val mappedSubjects: List<SubjectDisplayModel> = emptyList(),
    val currentDay: Int = 1, // 1-7
    val dailyEntries: List<TimetableItemModel> = emptyList(),
    val isSaving: Boolean = false,
    val isComplete: Boolean = false,
    val semesterGeneration: Long = 0,
    val loaded: Boolean = false
)

data class TimetableItemModel(
    val entry: TimetableEntryEntity,
    val subjectName: String,
    val subjectCode: String?
)

data class SubjectDisplayModel(
    val code: String,
    val displayName: String
)

internal data class JsonTimetableReview(
    val entries: List<PortableTimetableEntry>,
    val mappings: List<SubjectMappingEntity>,
    val semesterGeneration: Long
) {
    val unusualPeriods = entries.filter { TimetableTimes.isUnusualStart(it.startTime) }
}

class TimetableSetupViewModel(application: Application) : AndroidViewModel(application) {
    private val db = AppDatabase.getDatabase(application)
    private val timetableRepo = RoomTimetableRepository(db)
    private val subjectRepo = RoomSubjectRepository(db.subjectDao())
    private val mappingRepo = SubjectMappingRepository(db.subjectMappingDao())

    private val gson = Gson()

    private val _currentDay = MutableStateFlow(1)
    private val _isSaving = MutableStateFlow(false)
    private val _isComplete = MutableStateFlow(false)
    private val _importError = MutableStateFlow<String?>(null)
    
    val importError = _importError.asStateFlow()
    private val _jsonReview = MutableStateFlow<JsonTimetableReview?>(null)
    internal val jsonReview = _jsonReview.asStateFlow()

    val uiState: StateFlow<TimetableSetupUiState> = combine(
        mappingRepo.allMappings,
        _currentDay,
        timetableRepo.getAllTimetableEntries(),
        subjectRepo.getAllSubjects(),
        _isSaving,
        _isComplete,
        db.semesterDao().observeState()
    ) { params: Array<Any?> ->
        val mappings = params[0] as List<com.vnrvjiet.attendancemonitor.data.local.entity.SubjectMappingEntity>
        val day = params[1] as Int
        val allEntries = params[2] as List<TimetableEntryEntity>
        val subjects = params[3] as List<SubjectEntity>
        val saving = params[4] as Boolean
        val complete = params[5] as Boolean

        val mapped = mappings.map { SubjectDisplayModel(it.subjectCode, it.subjectName) }
        val mappingMap = mappings.associate { it.subjectCode to it.subjectName }

        val dayEntries = allEntries.filter { it.dayOfWeek == day }
            .sortedBy { TimeUtils.parseTimeToMinutes(it.startTime) }
            .map { entry ->
                var code: String? = null
                val name = if (entry.subjectId != null) {
                    val subject = subjects.find { it.id == entry.subjectId }
                    if (subject != null) {
                        code = subject.subjectCode
                        mappingMap[subject.subjectCode] ?: subject.subjectName
                    } else "Unknown Subject"
                } else {
                    entry.customName ?: "Unknown Event"
                }
                
                TimetableItemModel(entry, name, code)
            }
        
        TimetableSetupUiState(
            mappedSubjects = mapped,
            currentDay = day,
            dailyEntries = dayEntries,
            isSaving = saving,
            isComplete = complete,
            semesterGeneration = (params[6] as? com.vnrvjiet.attendancemonitor.data.local.entity.SemesterStateEntity)?.generation ?: 0L,
            loaded = true
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = TimetableSetupUiState()
    )

    fun setDay(day: Int) {
        _currentDay.value = day
    }

    fun addEntry(startTime: String, endTime: String, subjectCode: String?, customName: String?, isAttendance: Boolean) {
        val day = _currentDay.value
        editActiveSemester {
            if (subjectCode.isNullOrBlank() && customName.isNullOrBlank()) return@editActiveSemester
            if (!subjectCode.isNullOrBlank() && !isCurrentSubject(subjectCode)) {
                _importError.value = "Choose a subject from the active semester."
                return@editActiveSemester
            }
            
            val entries = db.timetableDao().getAllTimetableEntriesList()
            TimetableTimes.validationError(startTime, endTime, day, entries)?.let {
                _importError.value = it
                return@editActiveSemester
            }

            var subjectIdToSave: Long? = null
            
            if (!subjectCode.isNullOrBlank()) {
                val subjects = subjectRepo.getAllSubjects().first()
                var subject = subjects.find { it.subjectCode == subjectCode }
                
                if (subject == null) {
                    val newSubject = SubjectEntity(
                        subjectCode = subjectCode,
                        subjectName = subjectCode,
                        facultyName = "",
                        roomNumber = "",
                        color = 0xFF2196F3.toInt(),
                        isAttendanceSubject = true
                    )
                    subjectRepo.insertSubject(newSubject)
                    subject = subjectRepo.getAllSubjects().first().find { it.subjectCode == subjectCode }
                }
                subjectIdToSave = subject?.id
            }

            val entry = TimetableEntryEntity(
                dayOfWeek = day,
                startTime = startTime,
                endTime = endTime,
                subjectId = subjectIdToSave,
                customName = if (subjectIdToSave == null) customName else null,
                isAttendanceTracked = isAttendance
            )
            timetableRepo.insertTimetableEntry(entry)
        }
    }

    fun updateEntry(entryId: Long, startTime: String, endTime: String, subjectCode: String?, customName: String?, isAttendance: Boolean) {
        editActiveSemester {
            if (subjectCode.isNullOrBlank() && customName.isNullOrBlank()) return@editActiveSemester
            if (!subjectCode.isNullOrBlank() && !isCurrentSubject(subjectCode)) {
                _importError.value = "Choose a subject from the active semester."
                return@editActiveSemester
            }
            
            val entries = db.timetableDao().getAllTimetableEntriesList()
            val existing = entries.find { it.id == entryId } ?: return@editActiveSemester
            TimetableTimes.validationError(startTime, endTime, existing.dayOfWeek, entries, entryId)?.let {
                _importError.value = it
                return@editActiveSemester
            }

            var subjectIdToSave: Long? = null
            
            if (!subjectCode.isNullOrBlank()) {
                val subjects = subjectRepo.getAllSubjects().first()
                var subject = subjects.find { it.subjectCode == subjectCode }
                
                if (subject == null) {
                    val newSubject = SubjectEntity(
                        subjectCode = subjectCode,
                        subjectName = subjectCode,
                        facultyName = "",
                        roomNumber = "",
                        color = 0xFF2196F3.toInt(),
                        isAttendanceSubject = true
                    )
                    subjectRepo.insertSubject(newSubject)
                    subject = subjectRepo.getAllSubjects().first().find { it.subjectCode == subjectCode }
                }
                subjectIdToSave = subject?.id
            }

            timetableRepo.updateTimetableEntry(existing.copy(
                startTime = startTime,
                endTime = endTime,
                subjectId = subjectIdToSave,
                customName = if (subjectIdToSave == null) customName else null,
                isAttendanceTracked = isAttendance
            ))
        }
    }

    fun deleteEntry(entryId: Long, expectedGeneration: Long) {
        changeSchedule("Unable to delete the period. Try again.") {
            timetableRepo.removePeriod(entryId, expectedGeneration)
        }
    }

    fun copyFromMonday(day: Int, expectedGeneration: Long) {
        changeSchedule("Unable to copy Monday's timetable. Try again.") {
            timetableRepo.copyMonday(day, expectedGeneration)
        }
    }

    private fun changeSchedule(failureMessage: String, action: suspend () -> Boolean) {
        if (_isSaving.value) return
        _isSaving.value = true
        viewModelScope.launch {
            try {
                if (!action()) {
                    _importError.value = "The timetable changed. Review the current schedule and try again."
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                _importError.value = failureMessage
            } finally {
                _isSaving.value = false
            }
        }
    }

    fun clearImportError() {
        _importError.value = null
    }

    fun importTimetableJson(jsonString: String) {
        val generation = uiState.value.semesterGeneration
        editActiveSemester(generation) {
            val review = try {
                val jsonObject = JsonParser.parseString(jsonString).asJsonObject
                when {
                    jsonObject.has("portableTimetable") && jsonObject.has("settings") -> {
                        val backup = gson.fromJson(jsonObject, BackupData::class.java)
                        JsonTimetableReview(backup.portableTimetable.orEmpty(), backup.subjectMappings, generation)
                    }
                    jsonObject.has("portableTimetable") && jsonObject.has("format") -> {
                        val reference = gson.fromJson(jsonObject, TimetableReferenceData::class.java)
                        JsonTimetableReview(reference.portableTimetable, reference.subjectMappings.orEmpty(), generation)
                    }
                    else -> {
                        _importError.value = "Invalid JSON format."
                        return@editActiveSemester
                    }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                _importError.value = "Failed to parse timetable JSON."
                return@editActiveSemester
            }
            if (review.unusualPeriods.isNotEmpty()) {
                _jsonReview.value = review
            } else {
                importPortableTimetable(review.entries, review.mappings)
            }
        }
    }

    fun dismissJsonReview() {
        _jsonReview.value = null
    }

    fun confirmJsonImport() {
        val review = _jsonReview.value ?: return
        dismissJsonReview()
        editActiveSemester(review.semesterGeneration) {
            importPortableTimetable(review.entries, review.mappings)
        }
    }

    private suspend fun importPortableTimetable(
        timetable: List<PortableTimetableEntry>,
        mappings: List<SubjectMappingEntity>
    ) {
        if (timetable.isEmpty()) {
            _importError.value = "Timetable JSON contains no entries."
            return
        }

        for (entry in timetable) {
            if (TimetableTimes.validationError(entry.startTime, entry.endTime, entry.dayOfWeek, emptyList()) != null) {
                _importError.value = "The timetable contains an invalid time range."
                return
            }
            if (entry.subjectCode.isNotBlank() && !entry.subjectCode.equals("UNKNOWN", ignoreCase = true) &&
                !isCurrentSubject(entry.subjectCode)) {
                _importError.value = "This timetable contains subjects outside the active semester."
                return
            }
        }
        val activeMappings = mappings.filter { isCurrentSubject(it.subjectCode) }
        if (activeMappings.isNotEmpty()) mappingRepo.saveMappings(activeMappings)

        val existingSubjects = subjectRepo.getAllSubjects().first().toMutableList()
        val existingEntries = timetableRepo.getAllTimetableEntries().first()
        val newEntities = mutableListOf<TimetableEntryEntity>()

        for (pt in timetable) {
            // Duplicate Check
            if (existingEntries.any { it.dayOfWeek == pt.dayOfWeek && it.startTime == pt.startTime && it.endTime == pt.endTime }) {
                continue // Skip overlapping entries additively
            }

            var subjectId: Long? = null
            var customName: String? = null
            var isTracked = pt.isAttendanceTracked ?: true

            if (pt.subjectCode.equals("UNKNOWN", ignoreCase = true) || pt.subjectCode.isEmpty()) {
                // Schedule-only entry mapping fallback from JSON
                customName = pt.subjectName.ifEmpty { "Event" }
                isTracked = false
            } else {
                // Find or implicitly create Subject
                var subject = existingSubjects.find { it.subjectCode == pt.subjectCode }
                if (subject == null) {
                    val newSubject = SubjectEntity(
                        subjectCode = pt.subjectCode,
                        subjectName = pt.subjectName,
                        facultyName = "",
                        roomNumber = "",
                        color = 0xFF2196F3.toInt(),
                        isAttendanceSubject = true
                    )
                    subjectId = subjectRepo.insertSubject(newSubject)
                    existingSubjects.add(newSubject.copy(id = subjectId))
                } else {
                    subjectId = subject.id
                }
            }

            newEntities.add(
                TimetableEntryEntity(
                    dayOfWeek = pt.dayOfWeek,
                    startTime = pt.startTime,
                    endTime = pt.endTime,
                    subjectId = subjectId,
                    customName = customName,
                    isAttendanceTracked = isTracked
                )
            )
        }
        
        if (newEntities.isNotEmpty()) {
            timetableRepo.insertTimetableEntries(newEntities)
        }
    }

    private fun editActiveSemester(expectedGeneration: Long = uiState.value.semesterGeneration, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                db.withTransaction {
                    if ((db.semesterDao().getState()?.generation ?: 0L) != expectedGeneration) {
                        _importError.value = "The active semester changed. Reopen timetable setup."
                    } else {
                        block()
                    }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                _importError.value = "Unable to save the timetable changes."
            }
        }
    }

    private suspend fun isCurrentSubject(code: String): Boolean {
        if ((db.semesterDao().getState()?.generation ?: 0L) == 0L) return true
        val portalCodes = db.eduPrimeAttendanceDao().getAllAttendanceList().map { it.subjectCode }.toSet()
        return if (portalCodes.isNotEmpty()) code in portalCodes
        else db.subjectDao().getAllSubjectsList().any { it.subjectCode == code && it.isAttendanceSubject }
    }

    fun completeSetup() {
        _isComplete.value = true
    }
}
