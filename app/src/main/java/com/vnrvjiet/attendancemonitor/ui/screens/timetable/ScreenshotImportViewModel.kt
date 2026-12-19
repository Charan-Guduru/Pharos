package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.repository.RoomTimetableRepository
import com.vnrvjiet.attendancemonitor.data.repository.ScreenshotSchedulePlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import com.vnrvjiet.attendancemonitor.data.repository.distinctSubjectCodes
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface ImportState {
    data object Idle : ImportState
    data class Analyzing(val progress: String) : ImportState
    data class Review(
        val draft: ScreenshotDraft,
        val busy: Boolean = false,
        val plan: ScreenshotSchedulePlan? = null,
        val error: String? = null
    ) : ImportState
    data class Error(val message: String) : ImportState
}

class ScreenshotImportViewModel(application: Application) : AndroidViewModel(application) {
    private val db = AppDatabase.getDatabase(application)
    private val timetable = RoomTimetableRepository(db)
    private val aliases = application.getSharedPreferences("timetable_scan_aliases", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow<ImportState>(ImportState.Idle)
    internal val importState = _state.asStateFlow()
    private var scan: Job? = null
    @Volatile private var scanSequence = 0L

    init {
        viewModelScope.launch {
            combine(db.subjectDao().getAllSubjects(), db.semesterDao().observeState()) { _, _ -> loadCatalogue() }
                .collect { (generation, subjects) ->
                    _state.update { state ->
                        if (state !is ImportState.Review || state.busy) state
                        else if (state.draft.generation != generation) {
                            ImportState.Error("The active semester changed. Scan the timetable again.")
                        } else if (state.draft.subjects != subjects) {
                            val draft = state.draft.copy(subjects = subjects,
                                suggestions = suggest(state.draft.table, generation, subjects))
                            state.copy(draft = draft, plan = null)
                        } else state
                    }
                }
        }
    }

    private suspend fun loadCatalogue(): Pair<Long, List<ScanSubject>> = db.withTransaction {
        val generation = db.semesterDao().getState()?.generation ?: 0L
        val remote = db.eduPrimeAttendanceDao().getAllAttendanceList().associateBy { it.subjectCode }
        generation to db.subjectDao().getCatalogue().distinctSubjectCodes().map {
            ScanSubject(it.id, it.subjectCode, it.subjectName, remote[it.subjectCode]?.subjectName ?: it.subjectName,
                it.isAttendanceSubject)
        }.sortedBy { it.name }
    }

    private fun suggest(table: ScanTable, generation: Long, subjects: List<ScanSubject>): Map<String, ScanSuggestion> {
        val matcher = ScreenshotSubjectMatcher(subjects, readAliases(generation))
        return table.entries.distinctBy { it.key }.associate { it.key to matcher.suggest(it.text) }
    }

    fun resetState() {
        if ((_state.value as? ImportState.Review)?.busy == true) return
        scanSequence++
        scan?.cancel()
        _state.value = ImportState.Idle
    }

    fun processImage(uri: Uri) {
        val sequence = ++scanSequence
        scan?.cancel()
        _state.value = ImportState.Analyzing("Preparing image")
        scan = viewModelScope.launch {
            try {
                val generation = db.semesterDao().getState()?.generation ?: 0L
                val table = ScreenshotOcr.extract(getApplication(), uri) { progress ->
                    _state.update { state ->
                        if (sequence == scanSequence && state is ImportState.Analyzing) ImportState.Analyzing(progress)
                        else state
                    }
                }
                val (latest, catalogue) = loadCatalogue()
                if (latest != generation) {
                    _state.value = ImportState.Error("The active semester changed. Scan the timetable again.")
                    return@launch
                }
                val suggestions = withContext(Dispatchers.Default) { suggest(table, generation, catalogue) }
                _state.value = ImportState.Review(ScreenshotDraft(generation, table, catalogue, suggestions))
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                _state.value = ImportState.Error("Unable to read this image. Try a clearer screenshot with the header and weekday labels visible.")
            }
        }
    }

    internal fun correctColumn(index: Int, time: ScannedColumn) = edit { draft ->
        draft.copy(table = draft.table.copy(columns = draft.table.columns.mapIndexed { i, value ->
            if (index == i) time.copy(source = value.source) else value
        }))
    }

    internal fun assignGroup(key: String, assignment: ScanAssignment) = edit { draft ->
        draft.copy(confirmed = draft.confirmed + (key to assignment))
    }

    internal fun saveEntry(entry: DraftTimetableEntry) = edit { draft ->
        val found = draft.table.entries.any { it.id == entry.id }
        val entries = if (found) draft.table.entries.map { if (it.id == entry.id) entry else it }
            else draft.table.entries + entry
        draft.copy(table = draft.table.copy(entries = entries))
    }

    internal fun removeEntry(id: String) = edit { draft ->
        draft.copy(table = draft.table.copy(entries = draft.table.entries.filterNot { it.id == id }))
    }

    private fun edit(change: (ScreenshotDraft) -> ScreenshotDraft) {
        val current = _state.value as? ImportState.Review ?: return
        if (!current.busy && current.plan == null) _state.value = current.copy(draft = change(current.draft), error = null)
    }

    fun prepareImport() {
        val current = _state.value as? ImportState.Review ?: return
        if (current.busy || current.plan != null) return
        val entries = current.draft.entities() ?: return
        launchReviewAction(current) {
            val plan = timetable.planScreenshotImport(entries, current.draft.generation)
            current.copy(plan = plan, error = if (plan == null) "The active semester or subject catalogue changed. Start a new screenshot import." else null)
        }
    }

    fun dismissPlan() {
        val current = _state.value as? ImportState.Review ?: return
        if (!current.busy) _state.value = current.copy(plan = null)
    }

    fun confirmImport(replaceDays: Boolean) {
        val current = _state.value as? ImportState.Review ?: return
        val plan = current.plan ?: return
        if (current.busy || (!replaceDays && plan.conflicts > 0)) return
        launchReviewAction(current) {
            if (timetable.importScreenshot(plan, replaceDays)) {
                saveAliases(current.draft)
                ImportState.Idle
            } else {
                current.copy(plan = null, error = "The timetable or subject catalogue changed. Review the draft and try again.")
            }
        }
    }

    private fun launchReviewAction(current: ImportState.Review, action: suspend () -> ImportState) {
        _state.value = current.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                _state.value = action()
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                _state.value = current.copy(plan = null, error = "Could not save the timetable. Your draft is still available.")
            }
        }
    }

    private fun readAliases(generation: Long): Map<String, SavedScanAlias> {
        val prefix = "$generation:"
        return aliases.all.mapNotNull { (key, value) ->
            if (!key.startsWith(prefix) || value !is String) return@mapNotNull null
            val id = value.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
            key.removePrefix(prefix) to SavedScanAlias(id, value.substringAfter(':'))
        }.toMap()
    }

    private fun saveAliases(draft: ScreenshotDraft) {
        val editor = aliases.edit()
        val used = draft.table.entries.filter { it.override == null }.map { it.key }.toSet()
        for ((key, assignment) in draft.confirmed) {
            if (key !in used || assignment !is ScanAssignment.Subject) continue
            val subject = draft.subject(assignment.id) ?: continue
            editor.putString("${draft.generation}:$key", "${subject.id}:${subject.code}")
        }
        editor.apply()
    }
}
