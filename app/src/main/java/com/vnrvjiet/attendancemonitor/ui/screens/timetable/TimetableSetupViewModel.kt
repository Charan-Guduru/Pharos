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
import com.vnrvjiet.attendancemonitor.data.repository.distinctSubjectCodes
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
    val subjectCode: String?,
    val needsSubjectCorrection: Boolean = false
)

data class SubjectDisplayModel(
    val code: String,
    val displayName: String
)

internal data class JsonTimetableReview(
    val entries: List<PortableTimetableEntry>,
    val mappings: List<SubjectMappingEntity>,
    val semesterGeneration: Long,
    val newCodes: Set<String> = emptySet(),
    val blockedCodes: Set<String> = emptySet()
) {
    val unusualPeriods = entries.filter { TimetableTimes.isUnusualStart(it.startTime) }

    fun withCatalogue(codes: Set<String>, hasPortal: Boolean): JsonTimetableReview {
        val unknown = entries.mapNotNull { it.associatedCode() }.toSet() - codes
        return copy(newCodes = if (hasPortal) emptySet() else unknown,
            blockedCodes = if (hasPortal) unknown else emptySet())
    }
}

private fun PortableTimetableEntry.associatedCode() =
    subjectCode.takeUnless { it.isBlank() || it.equals("UNKNOWN", ignoreCase = true) }

class TimetableSetupViewModel(application: Application) : AndroidViewModel(application) {
    private val db = AppDatabase.getDatabase(application)
    private val timetableRepo = RoomTimetableRepository(db)
    private val subjectRepo = RoomSubjectRepository(db.subjectDao())
    private val mappingRepo = SubjectMappingRepository(db)

    private val gson = Gson()

    private val _currentDay = MutableStateFlow(1)
    private val _isSaving = MutableStateFlow(false)
    private val _isComplete = MutableStateFlow(false)
    private val _importError = MutableStateFlow<String?>(null)
    
    val importError = _importError.asStateFlow()
    private val _jsonReview = MutableStateFlow<JsonTimetableReview?>(null)
    internal val jsonReview = _jsonReview.asStateFlow()

    val uiState: StateFlow<TimetableSetupUiState> = combine(
        db.subjectDao().observeHistorySubjects(),
        _currentDay,
        timetableRepo.getAllTimetableEntries(),
        subjectRepo.getAllSubjects(),
        _isSaving,
        _isComplete,
        db.semesterDao().observeState()
    ) { params: Array<Any?> ->
        val historicalSubjects = (params[0] as List<SubjectEntity>).associateBy { it.id }
        val day = params[1] as Int
        val allEntries = params[2] as List<TimetableEntryEntity>
        val subjects = params[3] as List<SubjectEntity>
        val saving = params[4] as Boolean
        val complete = params[5] as Boolean

        val mapped = subjects.distinctSubjectCodes().sortedBy { it.subjectName }.map {
            SubjectDisplayModel(it.subjectCode, it.subjectName)
        }
        val byId = subjects.associateBy { it.id }
        val dayEntries = allEntries.filter { it.dayOfWeek == day }
            .sortedBy { TimeUtils.parseTimeToMinutes(it.startTime) }
            .map { entry ->
                val subject = byId[entry.subjectId]
                val needsCorrection = entry.subjectId != null && subject == null
                val name = subject?.subjectName ?: historicalSubjects[entry.subjectId]?.subjectName
                    ?: entry.customName ?: "Unknown subject"
                TimetableItemModel(entry, name, subject?.subjectCode, needsCorrection)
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
        saveEntry(null, _currentDay.value, startTime, endTime, subjectCode, customName, isAttendance)
    }

    fun updateEntry(entryId: Long, startTime: String, endTime: String, subjectCode: String?, customName: String?, isAttendance: Boolean) {
        saveEntry(entryId, _currentDay.value, startTime, endTime, subjectCode, customName, isAttendance)
    }

    private fun saveEntry(id: Long?, selectedDay: Int, start: String, end: String,
        code: String?, event: String?, tracked: Boolean) = editActiveSemester {
        val entries = db.timetableDao().getAllTimetableEntriesList()
        val existing = id?.let { entryId -> entries.find { it.id == entryId } }
        if (id != null && existing == null) return@editActiveSemester
        val catalogue = db.subjectDao().getCatalogue()
        val linked = catalogue.find { it.id == existing?.subjectId && it.subjectCode == code }
        val subject = linked ?: catalogue.distinctSubjectCodes().find { it.subjectCode == code }
        if ((code != null && subject == null) || (subject == null && event.isNullOrBlank())) {
            _importError.value = "Choose a subject from the active semester or enter a schedule-only event."
            return@editActiveSemester
        }
        val day = existing?.dayOfWeek ?: selectedDay
        TimetableTimes.validationError(start, end, day, entries, id)?.let {
            _importError.value = it
            return@editActiveSemester
        }
        val entry = TimetableEntryEntity(
            id = id ?: 0, dayOfWeek = day, startTime = start, endTime = end, subjectId = subject?.id,
            customName = event?.takeIf { subject == null }, isAttendanceTracked = tracked && subject?.isAttendanceSubject == true
        )
        if (existing == null) timetableRepo.insertTimetableEntry(entry)
        else timetableRepo.editPeriod(existing, entry)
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
            val checked = reviewSubjects(review)
            if (checked.unusualPeriods.isNotEmpty() || checked.newCodes.isNotEmpty() || checked.blockedCodes.isNotEmpty()) {
                _jsonReview.value = checked
            } else importPortableTimetable(checked)
        }
    }

    fun dismissJsonReview() {
        _jsonReview.value = null
    }

    fun confirmJsonImport() {
        val review = _jsonReview.value ?: return
        dismissJsonReview()
        editActiveSemester(review.semesterGeneration) {
            val current = reviewSubjects(review)
            if (current.blockedCodes.isNotEmpty() || !review.newCodes.containsAll(current.newCodes)) {
                _jsonReview.value = current
                return@editActiveSemester
            }
            importPortableTimetable(current)
        }
    }

    private suspend fun reviewSubjects(review: JsonTimetableReview): JsonTimetableReview {
        mappingRepo.reconcile()
        val known = db.subjectDao().getCatalogue().map { it.subjectCode }.toSet()
        return review.withCatalogue(known, db.eduPrimeAttendanceDao().getAllAttendanceList().isNotEmpty())
    }

    private suspend fun importPortableTimetable(review: JsonTimetableReview) {
        val timetable = review.entries
        if (timetable.isEmpty()) {
            _importError.value = "Timetable JSON contains no entries."
            return
        }
        if (timetable.any {
                it.dayOfWeek !in 1..6 ||
                    TimetableTimes.validationError(it.startTime, it.endTime, it.dayOfWeek, emptyList()) != null
            }) {
            _importError.value = "The timetable contains an invalid day or time range."
            return
        }
        val catalogue = db.subjectDao().getCatalogue().distinctSubjectCodes().associateBy { it.subjectCode }.toMutableMap()
        val entries = db.timetableDao().getAllTimetableEntriesList()
        val newEntries = mutableListOf<TimetableEntryEntity>()
        val suppliedNames = review.mappings.associate { it.subjectCode to it.subjectName }
        for (period in timetable) {
            if ((entries + newEntries).any { it.dayOfWeek == period.dayOfWeek &&
                    TimetableTimes.parse(it.startTime) == TimetableTimes.parse(period.startTime) &&
                    TimetableTimes.parse(it.endTime) == TimetableTimes.parse(period.endTime) }) continue
            val code = period.associatedCode()
            val subject = code?.let {
                catalogue.getOrPut(it) {
                    check(it in review.newCodes)
                    val name = suppliedNames[it]?.takeIf(String::isNotBlank) ?: period.subjectName.ifBlank { it }
                    val new = SubjectMappingRepository.newSubject(it, name)
                    new.copy(id = db.subjectDao().insertSubject(new))
                }
            }
            newEntries.add(TimetableEntryEntity(dayOfWeek = period.dayOfWeek, startTime = period.startTime, endTime = period.endTime,
                subjectId = subject?.id, customName = period.subjectName.ifBlank { "Event" }.takeIf { subject == null },
                isAttendanceTracked = subject?.isAttendanceSubject == true && period.isAttendanceTracked != false))
        }
        timetableRepo.insertTimetableEntries(newEntries)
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

    fun completeSetup() {
        _isComplete.value = true
    }
}
