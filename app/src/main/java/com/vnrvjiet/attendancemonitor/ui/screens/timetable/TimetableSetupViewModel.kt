package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.data.repository.RoomSubjectRepository
import com.vnrvjiet.attendancemonitor.data.repository.RoomTimetableRepository
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.vnrvjiet.attendancemonitor.data.model.BackupData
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
    val isComplete: Boolean = false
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

class TimetableSetupViewModel(application: Application) : AndroidViewModel(application) {
    private val db = AppDatabase.getDatabase(application)
    private val timetableRepo = RoomTimetableRepository(db.timetableDao())
    private val subjectRepo = RoomSubjectRepository(db.subjectDao())
    private val mappingRepo = SubjectMappingRepository(db.subjectMappingDao())

    private val gson = Gson()

    private val _currentDay = MutableStateFlow(1)
    private val _isSaving = MutableStateFlow(false)
    private val _isComplete = MutableStateFlow(false)
    private val _importError = MutableStateFlow<String?>(null)
    
    val importError = _importError.asStateFlow()

    val uiState: StateFlow<TimetableSetupUiState> = combine(
        mappingRepo.allMappings,
        _currentDay,
        timetableRepo.getAllTimetableEntries(),
        subjectRepo.getAllSubjects(),
        _isSaving,
        _isComplete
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
            isComplete = complete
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
        viewModelScope.launch {
            if (subjectCode.isNullOrBlank() && customName.isNullOrBlank()) return@launch
            
            val allEntries = timetableRepo.getAllTimetableEntries().first()
            val dayEntries = allEntries.filter { it.dayOfWeek == _currentDay.value }
            
            if (dayEntries.any { it.startTime == startTime && it.endTime == endTime }) {
                return@launch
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
                dayOfWeek = _currentDay.value,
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
        viewModelScope.launch {
            if (subjectCode.isNullOrBlank() && customName.isNullOrBlank()) return@launch
            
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

            val allEntries = timetableRepo.getAllTimetableEntries().first()
            val existing = allEntries.find { it.id == entryId }
            if (existing != null) {
                val updated = existing.copy(
                    startTime = startTime,
                    endTime = endTime,
                    subjectId = subjectIdToSave,
                    customName = if (subjectIdToSave == null) customName else null,
                    isAttendanceTracked = isAttendance
                )
                timetableRepo.updateTimetableEntry(updated)
            }
        }
    }

    fun deleteEntry(entry: TimetableEntryEntity) {
        viewModelScope.launch {
            timetableRepo.deleteTimetableEntry(entry)
        }
    }

    fun copyFromMonday() {
        viewModelScope.launch {
            val mondayEntries = timetableRepo.getTimetableForDay(1).first()
            val currentEntries = timetableRepo.getTimetableForDay(_currentDay.value).first()
            
            // Clear current day
            currentEntries.forEach { timetableRepo.deleteTimetableEntry(it) }
            
            // Copy Monday
            mondayEntries.forEach { entry ->
                timetableRepo.insertTimetableEntry(entry.copy(id = 0, dayOfWeek = _currentDay.value))
            }
        }
    }

    fun clearImportError() {
        _importError.value = null
    }

    fun importTimetableJson(jsonString: String) {
        viewModelScope.launch {
            try {
                // Determine format
                val jsonObject = JsonParser.parseString(jsonString).asJsonObject
                
                if (jsonObject.has("portableTimetable") && jsonObject.has("settings")) {
                    // Format A: Normal Backup
                    val backup = gson.fromJson(jsonString, BackupData::class.java)
                    importPortableTimetable(
                        timetable = backup.portableTimetable ?: emptyList(), 
                        mappings = backup.subjectMappings
                    )
                } else if (jsonObject.has("portableTimetable") && jsonObject.has("format")) {
                    // Format B: Timetable Reference JSON
                    val refData = gson.fromJson(jsonString, TimetableReferenceData::class.java)
                    importPortableTimetable(
                        timetable = refData.portableTimetable, 
                        mappings = refData.subjectMappings ?: emptyList()
                    )
                } else {
                    _importError.value = "Invalid JSON format."
                }
            } catch (e: Exception) {
                _importError.value = "Failed to parse JSON: ${e.message}"
            }
        }
    }

    private suspend fun importPortableTimetable(
        timetable: List<com.vnrvjiet.attendancemonitor.data.model.PortableTimetableEntry>, 
        mappings: List<com.vnrvjiet.attendancemonitor.data.local.entity.SubjectMappingEntity>
    ) {
        if (timetable.isEmpty()) {
            _importError.value = "Timetable JSON contains no entries."
            return
        }

        // Import mappings
        if (mappings.isNotEmpty()) {
            mappingRepo.saveMappings(mappings)
        }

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
            var isTracked = true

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

    fun completeSetup() {
        _isComplete.value = true
    }
}
