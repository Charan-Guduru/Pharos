package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private enum class ScanStage(val label: String) { Summary("Scan Summary"), Subjects("Resolve Subjects"), Review("Review Timetable") }
private enum class ScanFilter(val label: String) { All("All"), Subjects("Unresolved"), Times("Timing"), Overlaps("Overlaps") }

private val weekdays = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
private fun dayName(day: Int) = weekdays.getOrElse(day - 1) { "Unknown day" }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScreenshotReviewScreen(state: ImportState.Review, viewModel: ScreenshotImportViewModel) {
    val draft = state.draft
    val rows = remember(draft) { draft.rows() }
    var stage by rememberSaveable { mutableStateOf(ScanStage.Summary) }
    var filter by rememberSaveable { mutableStateOf(ScanFilter.All) }
    var showAllMappings by rememberSaveable { mutableStateOf(false) }
    var correctColumn by remember { mutableStateOf<Int?>(null) }
    var mapping by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<DraftTimetableEntry?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }

    val back = {
        when {
            state.busy -> Unit
            stage == ScanStage.Review -> stage = ScanStage.Subjects
            stage == ScanStage.Subjects -> stage = ScanStage.Summary
            else -> confirmDiscard = true
        }
    }
    BackHandler(onBack = back)

    val listState = rememberLazyListState()
    LaunchedEffect(stage, filter) { listState.scrollToItem(0) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stage.label) },
                navigationIcon = {
                    IconButton(onClick = back, enabled = !state.busy) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (stage == ScanStage.Review) {
                        TextButton(onClick = viewModel::prepareImport,
                            enabled = !state.busy && rows.isNotEmpty() && rows.none { it.blocked }) {
                            Text("Import", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (stage != ScanStage.Review) {
                Surface(tonalElevation = 2.dp) {
                    Row(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Button(onClick = {
                            stage = if (stage == ScanStage.Summary) ScanStage.Subjects else ScanStage.Review
                        }) { Text(if (stage == ScanStage.Summary) "Resolve subjects" else "Review timetable") }
                    }
                }
            }
        }
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets)) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (stage) {
                    ScanStage.Summary -> {
                        item {
                            val autoCount = draft.table.entries.count { draft.suggestions[it.key]?.automatic != null }
                            Text("${draft.table.days.size} days · ${draft.table.columns.size} time columns · ${draft.table.entries.size} entries",
                                style = MaterialTheme.typography.titleMedium)
                            Text(draft.table.days.joinToString { dayName(it) }.ifBlank { "No weekday labels detected" })
                            Text("$autoCount automatically classified · ${draft.mappingGroups().count { (_, group) -> draft.assignment(group.first()) == null }} unresolved mappings")
                        }
                        items(draft.table.notes) { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        if (draft.table.columns.isNotEmpty()) {
                            item { Text("Time columns", style = MaterialTheme.typography.titleMedium) }
                            items(draft.table.columns.indices.toList()) { index ->
                                val column = draft.table.columns[index]
                                ListItem(
                                    headlineContent = { Text("${index + 1}. ${formatScanTime(column)}",
                                        color = if (column.valid) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error) },
                                    supportingContent = { if (!column.valid) Text(column.source.ifBlank { "No readable header" }) },
                                    trailingContent = {
                                        IconButton(onClick = { correctColumn = index }) {
                                            Icon(Icons.Default.Edit, "Correct column ${index + 1}")
                                        }
                                    }
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                    ScanStage.Subjects -> {
                        item {
                            Text("Choose a subject or event once for every occurrence of the same scanned label.")
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(showAllMappings, { showAllMappings = it })
                                Text("Show automatic mappings")
                            }
                        }
                        val groups = if (showAllMappings) draft.table.entries.filter { it.override == null }.groupBy { it.key }
                            else draft.mappingGroups()
                        if (groups.isEmpty()) item { Text("All scanned labels have a classification.") }
                        items(groups.entries.toList(), key = { it.key }) { (key, group) ->
                            val entry = group.first()
                            val suggestion = draft.suggestions[key]
                            ListItem(
                                headlineContent = { Text(entry.text) },
                                supportingContent = {
                                    val assignment = draft.assignment(entry)
                                    val candidate = suggestion?.candidates?.singleOrNull()?.name
                                    Text(buildString {
                                        append("${group.size} entries · ")
                                        append(assignmentName(assignment, draft) ?: candidate?.let { "Suggested: $it" } ?: "Needs a choice")
                                        if (assignment == null) suggestion?.explanation?.let { append("\n$it") }
                                        else if (key !in draft.confirmed) suggestion?.explanation?.let { append("\n$it") }
                                    })
                                },
                                trailingContent = { TextButton(onClick = { mapping = key }) {
                                    Text(if (draft.assignment(entry) == null) "Choose" else "Change")
                                } }
                            )
                            HorizontalDivider()
                        }
                    }
                    ScanStage.Review -> {
                        val ignored = draft.table.entries.count { draft.assignment(it) == ScanAssignment.Ignore }
                        item {
                            if (rows.any { it.blocked }) {
                                Text("Resolve highlighted issues before importing.",
                                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                            }
                            if (ignored > 0) Text("$ignored entries marked Ignore. Change their classification in Resolve Subjects or below.")
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { stage = ScanStage.Summary }, enabled = !state.busy) { Text("Time columns") }
                                TextButton(onClick = {
                                    editing = DraftTimetableEntry(draft.table.days.firstOrNull() ?: 1, "")
                                }, enabled = !state.busy) { Text("Add period") }
                            }
                            FilterChoice(filter) { filter = it }
                        }
                        val filtered = rows.filter {
                            when (filter) {
                                ScanFilter.All -> true
                                ScanFilter.Subjects -> it.unresolved
                                ScanFilter.Times -> it.timingIssue || it.unusual
                                ScanFilter.Overlaps -> it.overlap
                            }
                        }
                        if (filtered.isEmpty()) item { Text("No periods in this view.") }
                        for ((day, periods) in filtered.groupBy { it.entry.day }) {
                            item { Text(dayName(day), style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(top = 8.dp)) }
                            items(periods, key = { it.entry.id }) { period ->
                                ReviewRow(period, !state.busy, onEdit = { editing = period.entry },
                                    onDelete = { viewModel.removeEntry(period.entry.id) })
                            }
                        }
                        if (ignored > 0 && filter == ScanFilter.All) {
                            item { Text("Ignored", style = MaterialTheme.typography.titleMedium) }
                            items(draft.table.entries.filter { draft.assignment(it) == ScanAssignment.Ignore }, key = { it.id }) { entry ->
                                ListItem(headlineContent = { Text(entry.text) }, supportingContent = { Text(dayName(entry.day)) },
                                    trailingContent = { TextButton(enabled = !state.busy, onClick = { editing = entry }) { Text("Edit") } })
                            }
                        }
                    }
                }
            }
        }
    }

    correctColumn?.let { index ->
        val current = draft.table.columns.getOrNull(index)
        if (current != null) TimeCorrectionDialog("Correct column ${index + 1}", current,
            onDismiss = { correctColumn = null },
            onSave = { time -> viewModel.correctColumn(index, time); correctColumn = null })
    }
    mapping?.let { key ->
        val group = draft.table.entries.filter { it.key == key && it.override == null }
        val entry = group.firstOrNull()
        if (entry != null) AssignmentDialog(entry.text, group.size, draft.subjects, draft.suggestions[key],
            draft.assignment(entry), onDismiss = { mapping = null }) {
            viewModel.assignGroup(key, it)
            mapping = null
        }
    }
    editing?.let { entry ->
        EntryCorrectionDialog(entry, draft, onDismiss = { editing = null }) {
            viewModel.saveEntry(it)
            editing = null
        }
    }
    if (confirmDiscard) {
        AlertDialog(onDismissRequest = { confirmDiscard = false }, title = { Text("Discard screenshot draft?") },
            text = { Text("The reviewed periods have not been saved.") },
            confirmButton = { TextButton(onClick = viewModel::resetState) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep reviewing") } })
    }
    state.plan?.let { plan ->
        AlertDialog(
            onDismissRequest = viewModel::dismissPlan,
            title = { Text("Save ${plan.entries.size} timetable periods?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(plan.entries.map { dayName(it.dayOfWeek) }.distinct().joinToString())
                    if (plan.conflicts > 0) Text("${plan.conflicts} imported periods overlap the current timetable.")
                    if (plan.existing.isNotEmpty()) Text(
                        "Replace affected days removes ${plan.existing.size} existing periods on these days. Recorded attendance stays in History."
                    )
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (plan.conflicts == 0) Button(enabled = !state.busy, onClick = { viewModel.confirmImport(false) }) {
                        Text(if (plan.existing.isEmpty()) "Import" else "Add without replacing")
                    }
                    if (plan.existing.isNotEmpty()) TextButton(enabled = !state.busy, onClick = { viewModel.confirmImport(true) }) {
                        Text("Replace affected days")
                    }
                }
            },
            dismissButton = { TextButton(enabled = !state.busy, onClick = viewModel::dismissPlan) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ReviewRow(period: ReviewPeriod, enabled: Boolean, onEdit: () -> Unit, onDelete: () -> Unit) {
    ListItem(
        headlineContent = { Text(period.name ?: period.entry.text.ifBlank { "Unclassified period" }) },
        supportingContent = {
            Column {
                Text(formatScanTime(period.time))
                if (period.entry.sourceText.isNotBlank() && period.entry.sourceText != period.name) {
                    Text("Scanned: ${period.entry.sourceText}")
                }
                if (period.blocked) Text(
                    listOfNotNull(
                        "Choose a subject or event".takeIf { period.unresolved },
                        "Check time or cell span".takeIf { period.timingIssue },
                        "Overlaps another period".takeIf { period.overlap }
                    ).joinToString(" · "), color = MaterialTheme.colorScheme.error
                )
                if (period.unusual) Text("Outside usual college hours", color = MaterialTheme.colorScheme.tertiary)
            }
        },
        trailingContent = {
            Row {
                IconButton(enabled = enabled, onClick = onEdit) { Icon(Icons.Default.Edit, "Edit period") }
                IconButton(enabled = enabled, onClick = onDelete) { Icon(Icons.Default.Delete, "Remove from draft") }
            }
        }
    )
    HorizontalDivider()
}

@Composable
private fun FilterChoice(filter: ScanFilter, onChange: (ScanFilter) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("Show: ${filter.label}") }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            for (value in ScanFilter.entries) DropdownMenuItem(text = { Text(value.label) }, onClick = {
                onChange(value)
                expanded = false
            })
        }
    }
}

@Composable
private fun AssignmentDialog(
    label: String, count: Int, subjects: List<ScanSubject>, suggestion: ScanSuggestion?,
    current: ScanAssignment?, onDismiss: () -> Unit, onSelect: (ScanAssignment) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var event by rememberSaveable { mutableStateOf((current as? ScanAssignment.Event)?.name ?: label) }
    val candidates = suggestion?.candidates.orEmpty()
    val matches = (candidates + subjects).distinctBy { it.id }.filter {
        it.name.contains(query.trim(), ignoreCase = true) || it.code.contains(query.trim(), ignoreCase = true)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label.ifBlank { "Classify period" }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (count > 1) Text("Applies to $count scanned entries.")
                suggestion?.let { Text(it.explanation) }
                OutlinedTextField(query, { query = it }, label = { Text("Search active subjects") }, singleLine = true)
                LazyColumn(Modifier.heightIn(max = 156.dp)) {
                    items(matches, key = { it.id }) { subject ->
                        TextButton(onClick = { onSelect(ScanAssignment.Subject(subject.id)) }) {
                            Text(buildString {
                                append(subject.name)
                                append(" · ${subject.code}")
                                if (!subject.tracked) append(" · non-attendance")
                                if (subject in candidates) append(" · suggested")
                            })
                        }
                    }
                }
                OutlinedTextField(event, { event = it }, label = { Text("Schedule-only event name") }, singleLine = true)
                TextButton(enabled = event.isNotBlank(), onClick = { onSelect(ScanAssignment.Event(event.trim())) }) {
                    Text(if (suggestion?.eventSuggested == true) "Use suggested schedule-only event" else "Use schedule-only event")
                }
                TextButton(onClick = { onSelect(ScanAssignment.Ignore) }) { Text("Ignore entry") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun TimeCorrectionDialog(title: String, initial: ScannedColumn, onDismiss: () -> Unit, onSave: (ScannedColumn) -> Unit) {
    var start by rememberSaveable { mutableStateOf(initial.start?.let(TimetableTimes::display).orEmpty()) }
    var end by rememberSaveable { mutableStateOf(initial.end?.let(TimetableTimes::display).orEmpty()) }
    val time = enteredTime(start, end)
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (initial.source.isNotBlank()) Text("Scanned: ${initial.source}")
                Text("Updates every entry linked to this column.")
                TimeFields(start, end, { start = it }, { end = it }, time.valid)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(time) }, enabled = time.valid) { Text("Save column") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun EntryCorrectionDialog(
    entry: DraftTimetableEntry, draft: ScreenshotDraft, onDismiss: () -> Unit, onSave: (DraftTimetableEntry) -> Unit
) {
    val initial = draft.table.time(entry)
    val originalStart = initial.start?.let(TimetableTimes::display).orEmpty()
    val originalEnd = initial.end?.let(TimetableTimes::display).orEmpty()
    var start by rememberSaveable { mutableStateOf(originalStart) }
    var end by rememberSaveable { mutableStateOf(originalEnd) }
    var day by rememberSaveable { mutableIntStateOf(entry.day) }
    var dayMenu by remember { mutableStateOf(false) }
    var subjectPicker by remember { mutableStateOf(false) }
    var override by remember { mutableStateOf(entry.override) }
    val assignment = override ?: draft.assignment(entry)
    val time = enteredTime(start, end)
    if (subjectPicker) {
        AssignmentDialog(entry.text, 1, draft.subjects, draft.suggestions[entry.key],
            assignment, onDismiss = { subjectPicker = false }) {
            override = it
            subjectPicker = false
        }
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(if (entry.firstColumn == null && entry.text.isBlank()) "Add period" else "Edit period") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (entry.sourceText.isNotBlank()) Text("Scanned: ${entry.sourceText}")
                    Box {
                        OutlinedButton(onClick = { dayMenu = true }) { Text(dayName(day)) }
                        DropdownMenu(dayMenu, onDismissRequest = { dayMenu = false }) {
                            weekdays.forEachIndexed { index, name ->
                                DropdownMenuItem(text = { Text(name) }, onClick = { day = index + 1; dayMenu = false })
                            }
                        }
                    }
                    OutlinedButton(onClick = { subjectPicker = true }) {
                        Text(assignmentName(assignment, draft) ?: "Choose classification")
                    }
                    TimeFields(start, end, { start = it }, { end = it }, time.valid)
                    if (entry.confirmSpan) Text("Check both times against the scanned cell before saving.")
                }
            },
            confirmButton = {
                TextButton(enabled = (assignment != null && time.valid) || assignment == ScanAssignment.Ignore, onClick = {
                    val changed = start != originalStart || end != originalEnd || entry.firstColumn == null
                    onSave(entry.copy(day = day, override = override, confirmSpan = false,
                        explicitTime = if (time.valid && changed) time else entry.explicitTime))
                }) { Text("Save period") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
        )
    }
}

@Composable
private fun TimeFields(start: String, end: String, onStart: (String) -> Unit, onEnd: (String) -> Unit, valid: Boolean) {
    OutlinedTextField(start, onStart, label = { Text("Start time") }, singleLine = true)
    OutlinedTextField(end, onEnd, label = { Text("End time") }, singleLine = true)
    Text(if (valid || start.isBlank() || end.isBlank()) "Use 10:00 AM or 14:40."
        else "Enter valid times with the end after the start.",
        color = if (!valid && start.isNotBlank() && end.isNotBlank()) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun enteredTime(start: String, end: String) =
    ScannedColumn(ScreenshotTimeHeaders.parseSingle(start), ScreenshotTimeHeaders.parseSingle(end), "")

private fun assignmentName(assignment: ScanAssignment?, draft: ScreenshotDraft): String? = when (assignment) {
    is ScanAssignment.Subject -> draft.subject(assignment.id)?.name
    is ScanAssignment.Event -> assignment.name
    ScanAssignment.Ignore -> "Ignored"
    null -> null
}

private fun formatScanTime(time: ScannedColumn) =
    (time.start?.let(TimetableTimes::display) ?: "Missing start") + " – " +
        (time.end?.let(TimetableTimes::display) ?: "Missing end")
