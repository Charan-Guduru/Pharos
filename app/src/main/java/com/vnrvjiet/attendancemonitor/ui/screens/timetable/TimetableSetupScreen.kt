package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
    viewModel: TimetableSetupViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showAddDialog by remember { mutableStateOf(false) }
    var entryToEdit by remember { mutableStateOf<TimetableEntryEntity?>(null) }
    var showScreenshotOptions by remember { mutableStateOf(false) }
    
    val importViewModel: ScreenshotImportViewModel = viewModel()
    val importState by importViewModel.importState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            importViewModel.processImage(context, uri)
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

    val importError by viewModel.importError.collectAsStateWithLifecycle()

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
                    TextButton(onClick = { viewModel.completeSetup() }) {
                        Text("Finish", fontWeight = FontWeight.Bold)
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { 
                showScreenshotOptions = !showScreenshotOptions 
            }) {
                Icon(if (showScreenshotOptions) Icons.Default.Close else Icons.Default.Add, contentDescription = "Options")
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
                        TextButton(onClick = { viewModel.copyFromMonday() }) {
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
                                onDelete = { viewModel.deleteEntry(item.entry) }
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
                    title = { Text("Import Failed") },
                    text = { Text(importError!!) },
                    confirmButton = {
                        TextButton(onClick = { viewModel.clearImportError() }) { Text("OK") }
                    }
                )
            }

            if (importState is ImportState.Analyzing) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.5f))
                        .clickable(enabled = false) {}, // Intercept clicks
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            CircularProgressIndicator()
                            Spacer(modifier = Modifier.height(16.dp))
                            Text("Analyzing Timetable...")
                        }
                    }
                }
            } else if (importState is ImportState.Error) {
                AlertDialog(
                    onDismissRequest = { importViewModel.resetState() },
                    title = { Text("Import Failed") },
                    text = { Text((importState as ImportState.Error).message) },
                    confirmButton = {
                        TextButton(onClick = { importViewModel.resetState() }) {
                            Text("OK")
                        }
                    }
                )
            } else if (importState is ImportState.Success) {
                ScreenshotReviewScreen(
                    drafts = (importState as ImportState.Success).draftEntries,
                    subjects = uiState.mappedSubjects,
                    onUpdateDraft = { index, draft -> importViewModel.updateDraft(index, draft) },
                    onDeleteDraft = { index -> importViewModel.deleteDraft(index) },
                    onImportConfirmed = { importViewModel.confirmImport() },
                    onCancel = { importViewModel.resetState() }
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
fun PeriodItem(item: TimetableItemModel, onClick: () -> Unit, onDelete: () -> Unit) {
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
            }
            IconButton(onClick = onDelete) {
                Icon(
                    Icons.Default.Delete, 
                    contentDescription = "Delete", 
                    tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPeriodDialog(
    subjects: List<SubjectDisplayModel>,
    initialEntry: TimetableEntryEntity?,
    initialSubjectCode: String?,
    onDismiss: () -> Unit,
    onConfirm: (Long?, String, String, String?, String?, Boolean) -> Unit
) {
    var isSubjectPeriod by remember { mutableStateOf(initialEntry?.subjectId != null || initialEntry == null) }
    
    var startTime by remember { mutableStateOf(initialEntry?.startTime ?: "09:00 AM") }
    var endTime by remember { mutableStateOf(initialEntry?.endTime ?: "10:00 AM") }
    var selectedSubjectCode by remember { mutableStateOf(initialSubjectCode ?: subjects.firstOrNull()?.code ?: "") }
    var customEventName by remember { mutableStateOf(initialEntry?.customName ?: "") }
    var isAttendanceTracked by remember { mutableStateOf(initialEntry?.isAttendanceTracked ?: true) }
    
    var expanded by remember { mutableStateOf(false) }
    var showStartPicker by remember { mutableStateOf(false) }
    var showEndPicker by remember { mutableStateOf(false) }

    if (showStartPicker) {
        WheelTimePickerDialog(
            initialTime = startTime,
            onDismiss = { showStartPicker = false },
            onConfirm = {
                startTime = it
                showStartPicker = false
            }
        )
    }

    if (showEndPicker) {
        WheelTimePickerDialog(
            initialTime = endTime,
            onDismiss = { showEndPicker = false },
            onConfirm = {
                endTime = it
                showEndPicker = false
            }
        )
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
                                .clickable { showEndPicker = true }
                        )
                    }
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
                        OutlinedTextField(value = selectedSubjectCode, onValueChange = { selectedSubjectCode = it }, label = { Text("Subject Code") }, modifier = Modifier.fillMaxWidth())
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
            val canSave = if (isSubjectPeriod) selectedSubjectCode.isNotBlank() else customEventName.isNotBlank()
            Button(
                enabled = canSave,
                onClick = { 
                    val codeToSave = if (isSubjectPeriod) selectedSubjectCode else null
                    val nameToSave = if (!isSubjectPeriod) customEventName else null
                    val trackToSave = if (isSubjectPeriod) isAttendanceTracked else false
                    onConfirm(initialEntry?.id, startTime, endTime, codeToSave, nameToSave, trackToSave) 
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
