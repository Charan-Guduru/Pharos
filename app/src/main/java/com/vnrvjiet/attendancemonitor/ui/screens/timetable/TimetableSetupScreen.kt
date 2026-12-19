package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.ui.window.Dialog
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.ui.components.WheelTimePickerDialog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimetableSetupScreen(
    onComplete: () -> Unit,
    onBack: (() -> Unit)? = null,
    onManageSubjects: (() -> Unit)? = null,
    viewModel: TimetableSetupViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showAddDialog by remember { mutableStateOf(false) }
    var entryToEdit by remember { mutableStateOf<TimetableEntryEntity?>(null) }
    var periodToDelete by remember { mutableStateOf<Pair<TimetableItemModel, Long>?>(null) }
    var dayToReplace by remember { mutableStateOf<Pair<Int, Long>?>(null) }
    var showScreenshotOptions by remember { mutableStateOf(false) }
    
    val importViewModel: ScreenshotImportViewModel = viewModel()
    val importState by importViewModel.importState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            importViewModel.processImage(uri)
        }
    }

    val jsonPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            try {
                val inputStream = context.contentResolver.openInputStream(uri)
                val jsonText = inputStream?.bufferedReader().use { it?.readText() }
                if (jsonText != null) {
                    viewModel.importTimetableJson(jsonText)
                }
            } catch (e: Exception) {
                // Should show error via ViewModel
            }
        }
    }

    val screenshotReview = importState as? ImportState.Review
    if (screenshotReview != null) {
        ScreenshotReviewScreen(screenshotReview, importViewModel)
        return
    }

    when (val scan = importState) {
        is ImportState.Analyzing -> Dialog(onDismissRequest = importViewModel::resetState) {
            Card {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text(scan.progress)
                    TextButton(onClick = importViewModel::resetState) { Text("Cancel") }
                }
            }
        }
        is ImportState.Error -> AlertDialog(
            onDismissRequest = importViewModel::resetState,
            title = { Text("Import Failed") },
            text = { Text(scan.message) },
            confirmButton = { TextButton(onClick = importViewModel::resetState) { Text("OK") } }
        )
        else -> Unit
    }

    val importError by viewModel.importError.collectAsStateWithLifecycle()
    val jsonReview by viewModel.jsonReview.collectAsStateWithLifecycle()

    periodToDelete?.let { (item, generation) ->
        DeletePeriodConfirmation(
            item = item,
            onCancel = { periodToDelete = null },
            onConfirm = {
                periodToDelete = null
                viewModel.deleteEntry(item.entry.id, generation)
            }
        )
    }
    dayToReplace?.let { (day, generation) ->
        AlertDialog(
            onDismissRequest = { dayToReplace = null },
            title = { Text("Copy Monday's Timetable?") },
            text = { Text("This replaces the selected day's periods with Monday's schedule. Recorded attendance stays in History.") },
            confirmButton = {
                Button(onClick = {
                    dayToReplace = null
                    viewModel.copyFromMonday(day, generation)
                }) { Text("Replace Day") }
            },
            dismissButton = { TextButton(onClick = { dayToReplace = null }) { Text("Cancel") } }
        )
    }

    jsonReview?.let { review ->
        AlertDialog(
            onDismissRequest = viewModel::dismissJsonReview,
            title = { Text("Review Timetable Import") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("These periods start outside the usual college hours. Import their times as written?")
                    if (review.blockedCodes.isNotEmpty()) Text(
                        "These codes are outside the active semester: ${review.blockedCodes.sorted().joinToString()}. Correct the file before importing.",
                        color = MaterialTheme.colorScheme.error
                    )
                    if (review.newCodes.isNotEmpty()) Text(
                        "Create these subjects in the offline timetable: ${review.newCodes.sorted().joinToString()}."
                    )
                    review.unusualPeriods.forEach { period ->
                        val day = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat").getOrNull(period.dayOfWeek - 1)
                        Text(listOfNotNull(day, period.subjectName, "${period.startTime} – ${period.endTime}").joinToString(" · "))
                    }
                }
            },
            confirmButton = { Button(onClick = viewModel::confirmJsonImport, enabled = review.blockedCodes.isEmpty()) { Text("Import") } },
            dismissButton = { TextButton(onClick = viewModel::dismissJsonReview) { Text("Cancel") } }
        )
    }

    LaunchedEffect(uiState.isComplete) {
        if (uiState.isComplete) {
            onComplete()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Timetable Setup") },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                actions = {
                    onManageSubjects?.let { TextButton(onClick = it) { Text("Subjects") } }
                    TextButton(onClick = { viewModel.completeSetup() }) {
                        Text("Finish", fontWeight = FontWeight.Bold)
                    }
                }
            )
        },
        floatingActionButton = {
            if (uiState.loaded) {
                FloatingActionButton(onClick = { showScreenshotOptions = !showScreenshotOptions }) {
                    Icon(if (showScreenshotOptions) Icons.Default.Close else Icons.Default.Add, contentDescription = "Options")
                }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
            ) {
                Text("Working Days", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val days = listOf("M", "T", "W", "T", "F", "S")
                    days.forEachIndexed { index, day ->
                        val dayNum = index + 1
                        FilterChip(
                            selected = uiState.currentDay == dayNum,
                            onClick = { viewModel.setDay(dayNum) },
                            label = { Text(day) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Periods", style = MaterialTheme.typography.titleMedium)
                    if (uiState.currentDay != 1) {
                        TextButton(
                            enabled = !uiState.isSaving,
                            onClick = { dayToReplace = uiState.currentDay to uiState.semesterGeneration }
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Copy Mon")
                        }
                    }
                }

                if (uiState.dailyEntries.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("No periods added for this day.", color = Color.Gray)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(uiState.dailyEntries) { item ->
                            PeriodItem(
                                item = item,
                                onClick = {
                                    entryToEdit = item.entry
                                    showAddDialog = true
                                },
                                onDelete = { periodToDelete = item to uiState.semesterGeneration },
                                deleteEnabled = !uiState.isSaving
                            )
                        }
                    }
                }
                
                Button(
                    onClick = { viewModel.completeSetup() },
                    modifier = Modifier.width(300.dp).height(70.dp).padding(top = 16.dp).padding(bottom = 5.dp),
                    shape = MaterialTheme.shapes.medium
                ) {
                    Text("Continue to Dashboard")
                }
            }

            // OCR Status Overlay
            if (importError != null) {
                AlertDialog(
                    onDismissRequest = { viewModel.clearImportError() },
                    title = { Text("Timetable Not Saved") },
                    text = { Text(importError!!) },
                    confirmButton = {
                        TextButton(onClick = { viewModel.clearImportError() }) { Text("OK") }
                    }
                )
            }

            // FAB Menu Overlay
            if (showScreenshotOptions) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(bottom = 80.dp, end = 16.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    ExtendedFloatingActionButton(
                        onClick = { 
                            showScreenshotOptions = false
                            jsonPickerLauncher.launch("application/json")
                        },
                        icon = { Icon(Icons.Default.FileDownload, null) },
                        text = { Text("Import JSON") },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                    ExtendedFloatingActionButton(
                        onClick = { 
                            showScreenshotOptions = false
                            imagePickerLauncher.launch("image/*")
                        },
                        icon = { Icon(Icons.Default.PhotoCamera, null) },
                        text = { Text("Import Screenshot") },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                    ExtendedFloatingActionButton(
                        onClick = { 
                            showScreenshotOptions = false
                            entryToEdit = null
                            showAddDialog = true 
                        },
                        icon = { Icon(Icons.Default.Add, null) },
                        text = { Text("Add Manually") },
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AddPeriodDialog(
            subjects = uiState.mappedSubjects,
            initialEntry = entryToEdit,
            selectedDay = uiState.currentDay,
            dayEntries = uiState.dailyEntries.map { it.entry },
            initialSubjectCode = uiState.dailyEntries.find { it.entry.id == entryToEdit?.id }?.subjectCode,
            onDismiss = { showAddDialog = false },
            onConfirm = { entryId, start, end, code, customName, isAttendance ->
                if (entryId == null) {
                    viewModel.addEntry(start, end, code, customName, isAttendance)
                } else {
                    viewModel.updateEntry(entryId, start, end, code, customName, isAttendance)
                }
                showAddDialog = false
            }
        )
    }
}

@Composable
fun PeriodItem(item: TimetableItemModel, onClick: () -> Unit, onDelete: () -> Unit, deleteEnabled: Boolean = true) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${item.entry.startTime} - ${item.entry.endTime}", 
                    style = MaterialTheme.typography.labelMedium, 
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = item.subjectName, 
                    style = MaterialTheme.typography.titleMedium, 
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                if (item.needsSubjectCorrection) Text(
                    "Choose an active subject",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelMedium
                )
            }
            IconButton(onClick = onDelete, enabled = deleteEnabled) {
                Icon(
                    Icons.Default.Delete, 
                    contentDescription = "Delete period: ${item.subjectName}",
                    tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                )
            }
        }
    }
}

@Composable
internal fun DeletePeriodConfirmation(item: TimetableItemModel, onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Delete Period?") },
        text = {
            Text("${item.subjectName} (${item.entry.startTime} – ${item.entry.endTime}) will be removed from the active timetable. Recorded attendance stays in History.")
        },
        confirmButton = { Button(onClick = onConfirm) { Text("Delete Period") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPeriodDialog(
    subjects: List<SubjectDisplayModel>,
    initialEntry: TimetableEntryEntity?,
    initialSubjectCode: String?,
    onDismiss: () -> Unit,
    onConfirm: (Long?, String, String, String?, String?, Boolean) -> Unit,
    selectedDay: Int = initialEntry?.dayOfWeek ?: 1,
    dayEntries: List<TimetableEntryEntity> = emptyList()
) {
    var isSubjectPeriod by remember { mutableStateOf(initialEntry?.subjectId != null || initialEntry == null) }
    
    val periodDefaults = remember { TimetableTimes.defaults(initialEntry, selectedDay, dayEntries) }
    var startTime by remember { mutableStateOf(periodDefaults.start) }
    var endTime by remember { mutableStateOf(periodDefaults.end) }
    var selectedSubjectCode by remember {
        mutableStateOf(initialSubjectCode ?: subjects.firstOrNull()?.code.orEmpty().takeIf { initialEntry == null }.orEmpty())
    }
    var customEventName by remember { mutableStateOf(initialEntry?.customName ?: "") }
    var isAttendanceTracked by remember { mutableStateOf(initialEntry?.isAttendanceTracked ?: true) }
    
    var expanded by remember { mutableStateOf(false) }
    var showStartPicker by remember { mutableStateOf(false) }
    var showEndPicker by remember { mutableStateOf(false) }
    var pendingUnusualStart by remember { mutableStateOf<String?>(null) }
    var timeError by remember { mutableStateOf<String?>(null) }
    val day = initialEntry?.dayOfWeek ?: selectedDay

    fun savePeriod(confirmedStart: String? = null) {
        timeError = TimetableTimes.validationError(startTime, endTime, day, dayEntries, initialEntry?.id)
        if (timeError != null) return
        if (TimetableTimes.isUnusualStart(startTime) && confirmedStart != startTime) {
            pendingUnusualStart = startTime
            return
        }
        onConfirm(
            initialEntry?.id, startTime, endTime,
            selectedSubjectCode.takeIf { isSubjectPeriod },
            customEventName.takeUnless { isSubjectPeriod },
            isSubjectPeriod && isAttendanceTracked
        )
    }

    if (showStartPicker) {
        WheelTimePickerDialog(
            initialTime = startTime,
            onDismiss = { showStartPicker = false },
            onConfirm = {
                startTime = it
                timeError = null
                showStartPicker = false
            }
        )
    }

    if (showEndPicker) {
        WheelTimePickerDialog(
            initialTime = endTime.ifBlank { startTime },
            onDismiss = { showEndPicker = false },
            onConfirm = {
                endTime = it
                timeError = null
                showEndPicker = false
            }
        )
    }

    if (showStartPicker || showEndPicker) return

    val proposedStart = pendingUnusualStart
    if (proposedStart != null) {
        AlertDialog(
            onDismissRequest = { pendingUnusualStart = null },
            title = { Text("Unusual Start Time") },
            text = { Text("$proposedStart is outside the usual college hours of 09:00 AM to 06:00 PM.") },
            confirmButton = {
                Button(onClick = {
                    pendingUnusualStart = null
                    savePeriod(confirmedStart = proposedStart)
                }) { Text("Confirm") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingUnusualStart = null
                    showStartPicker = true
                }) { Text("Edit Time") }
            }
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialEntry == null) "Add Period" else "Edit Period") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Segmented control for Type
                Row(
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)),
                    horizontalArrangement = Arrangement.Center
                ) {
                    TextButton(
                        onClick = { isSubjectPeriod = true },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColors(
                            containerColor = if (isSubjectPeriod) MaterialTheme.colorScheme.primary else Color.Transparent,
                            contentColor = if (isSubjectPeriod) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    ) { Text("Subject") }
                    TextButton(
                        onClick = { isSubjectPeriod = false },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColors(
                            containerColor = if (!isSubjectPeriod) MaterialTheme.colorScheme.primary else Color.Transparent,
                            contentColor = if (!isSubjectPeriod) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    ) { Text("Event") }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(modifier = Modifier.weight(1f)) {
                        OutlinedTextField(
                            value = startTime,
                            onValueChange = { },
                            label = { Text("Start") },
                            modifier = Modifier.fillMaxWidth(),
                            readOnly = true,
                            trailingIcon = {
                                Icon(Icons.Default.AccessTime, contentDescription = null)
                            }
                        )
                        // Invisible clickable layer over the field
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(Color.Transparent)
                                .semantics { contentDescription = "Edit start time" }
                                .clickable { showStartPicker = true }
                        )
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        OutlinedTextField(
                            value = endTime,
                            onValueChange = { },
                            label = { Text("End") },
                            modifier = Modifier.fillMaxWidth(),
                            readOnly = true,
                            trailingIcon = {
                                Icon(Icons.Default.AccessTime, contentDescription = null)
                            }
                        )
                        // Invisible clickable layer over the field
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(Color.Transparent)
                                .semantics { contentDescription = "Edit end time" }
                                .clickable { showEndPicker = true }
                        )
                    }
                }

                val guidance = timeError ?: if (endTime.isBlank()) {
                    "A one-hour period would cross midnight. Choose an earlier start or a shorter same-day period."
                } else null
                guidance?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

                if (initialEntry?.subjectId != null && (!isSubjectPeriod || selectedSubjectCode != initialSubjectCode)) {
                    Text("Changing the subject keeps any recorded attendance under its original subject in History.")
                }
                if (isSubjectPeriod) {
                    ExposedDropdownMenuBox(
                        expanded = expanded,
                        onExpandedChange = { expanded = !expanded }
                    ) {
                        OutlinedTextField(
                            value = subjects.find { it.code == selectedSubjectCode }?.displayName ?: selectedSubjectCode,
                            onValueChange = { selectedSubjectCode = it },
                            label = { Text("Subject") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                            modifier = Modifier.fillMaxWidth().menuAnchor()
                        )
                        ExposedDropdownMenu(
                            expanded = expanded,
                            onDismissRequest = { expanded = false }
                        ) {
                            subjects.forEach { subject ->
                                DropdownMenuItem(
                                    text = { Text(subject.displayName) },
                                    onClick = {
                                        selectedSubjectCode = subject.code
                                        expanded = false
                                    }
                                )
                            }
                        }
                    }
                    if (selectedSubjectCode.isEmpty()) {
                        Text(if (subjects.isEmpty()) "Sync EduPrime or choose a schedule-only event." else "Choose an active subject.")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = isAttendanceTracked, onCheckedChange = { isAttendanceTracked = it })
                        Text("Track Attendance")
                    }
                } else {
                    OutlinedTextField(
                        value = customEventName,
                        onValueChange = { customEventName = it },
                        label = { Text("Event Name (e.g. Lunch)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            }
        },
        confirmButton = {
            val canSave = if (isSubjectPeriod) subjects.any { it.code == selectedSubjectCode } else customEventName.isNotBlank()
            Button(
                enabled = canSave,
                onClick = { savePeriod() }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
