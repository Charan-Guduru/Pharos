package com.vnrvjiet.attendancemonitor.ui.screens.setup

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.repository.SubjectMappingRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class SemesterSetupUiState(
    val codes: List<String> = emptyList(),
    val names: Map<String, String> = emptyMap(),
    val edits: Map<String, String> = emptyMap(),
    val generation: Long = 0,
    val isSaving: Boolean = false,
    val isComplete: Boolean = false,
    val error: String? = null
)

class SemesterSetupViewModel(application: Application) : AndroidViewModel(application) {
    private val db = AppDatabase.getDatabase(application)
    private val mappingRepo = SubjectMappingRepository(db)
    private val edits = MutableStateFlow(0L to emptyMap<String, String>())
    private val result = MutableStateFlow(SemesterSetupUiState())

    private val catalogue = combine(
        db.eduPrimeAttendanceDao().getAllAttendance(), db.subjectDao().getAllSubjects(), db.semesterDao().observeState()
    ) { remote, subjects, semester ->
        val names = remote.associate { it.subjectCode to it.subjectName.orEmpty() } +
            subjects.asReversed().associate { it.subjectCode to it.subjectName }
        names to (semester?.generation ?: 0L)
    }

    val uiState = combine(catalogue, edits, result) { (names, generation), (editedGeneration, draft), status ->
        status.copy(codes = names.keys.sorted(), names = names, generation = generation,
            edits = if (editedGeneration == generation) draft.filterKeys { it in names } else emptyMap())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SemesterSetupUiState())

    fun updateMapping(code: String, name: String) {
        if (name.length > 60 || result.value.isSaving) return
        val generation = uiState.value.generation
        edits.update { (before, saved) -> generation to ((if (before == generation) saved else emptyMap()) + (code to name)) }
        result.update { it.copy(error = null) }
    }

    fun saveMappings() {
        val state = uiState.value
        val names = state.names + state.edits
        if (state.codes.isEmpty() || names.values.any { it.isBlank() } || result.value.isSaving) return
        result.value = SemesterSetupUiState(isSaving = true)
        viewModelScope.launch {
            try {
                val saved = mappingRepo.saveNames(names, state.generation)
                result.value = if (saved) SemesterSetupUiState(isComplete = true)
                    else SemesterSetupUiState(error = "The active subjects changed. Review the names and try again.")
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                result.value = SemesterSetupUiState(error = "Could not save the subject names. Try again.")
            }
        }
    }
}
