package com.vnrvjiet.attendancemonitor.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.vnrvjiet.attendancemonitor.ui.screens.timetable.TimetableTimes
import kotlinx.coroutines.launch

@Composable
fun WheelTimePickerDialog(
    initialTime: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val initialMinutes = remember(initialTime) { TimetableTimes.parse(initialTime) ?: 540 }
    var selectedHour by remember(initialTime) { mutableIntStateOf(TimetableTimes.hourOnWheel(initialMinutes)) }
    var selectedMinute by remember(initialTime) { mutableIntStateOf(initialMinutes % 60) }
    var selectedAmPm by remember(initialTime) { mutableStateOf(if (initialMinutes >= 720) "PM" else "AM") }
    var expandedMinutes by remember(initialTime) { mutableStateOf(false) }
    var retainedMinute by remember(initialTime) { mutableIntStateOf(initialMinutes % 60) }
    val minuteOptions = remember(expandedMinutes, retainedMinute) {
        TimetableTimes.minuteOptions(expandedMinutes, retainedMinute)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.width(300.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Select Time",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Start).padding(bottom = 20.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth().height(160.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    // Hour Wheel
                    WheelPicker(
                        label = "Hour",
                        items = (1..12).toList(),
                        initialItem = selectedHour,
                        onItemSelected = { selectedHour = it },
                        modifier = Modifier.weight(1f)
                    )

                    Text(":", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp))

                    key(expandedMinutes) {
                        WheelPicker(
                            label = "Minutes",
                            items = minuteOptions,
                            initialItem = selectedMinute,
                            format = { it.toString().padStart(2, '0') },
                            onItemSelected = { selectedMinute = it },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.width(16.dp))

                    // AM/PM Wheel
                    WheelPicker(
                        label = "AM or PM",
                        items = listOf("AM", "PM"),
                        initialItem = selectedAmPm,
                        onItemSelected = { selectedAmPm = it },
                        modifier = Modifier.weight(1f)
                    )
                }

                TextButton(
                    onClick = {
                        retainedMinute = selectedMinute
                        expandedMinutes = !expandedMinutes
                    }
                ) {
                    Text(if (expandedMinutes) "Common Minutes" else "Edit Minutes")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                    TextButton(onClick = {
                        val minutes = (selectedHour % 12) * 60 + selectedMinute + if (selectedAmPm == "PM") 720 else 0
                        onConfirm(TimetableTimes.display(minutes))
                    }) {
                        Text("OK")
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> WheelPicker(
    label: String,
    items: List<T>,
    initialItem: T,
    onItemSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    format: (T) -> String = { it.toString() }
) {
    val initialIndex = items.indexOf(initialItem).coerceAtLeast(0)
    val scope = rememberCoroutineScope()
    val state = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val snapFlingBehavior = rememberSnapFlingBehavior(lazyListState = state)
    
    val centerIndex by remember {
        derivedStateOf {
            val layout = state.layoutInfo
            val center = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
            layout.visibleItemsInfo.minByOrNull {
                kotlin.math.abs(it.offset + it.size / 2 - center)
            }?.index ?: initialIndex
        }
    }

    LaunchedEffect(state.isScrollInProgress, centerIndex) {
        if (!state.isScrollInProgress) onItemSelected(items[centerIndex])
    }

    Box(modifier = modifier.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        // Highlight background for the middle item
        Surface(
            modifier = Modifier.fillMaxWidth().height(40.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f),
            shape = RoundedCornerShape(8.dp)
        ) {}

        LazyColumn(
            state = state,
            flingBehavior = snapFlingBehavior,
            contentPadding = PaddingValues(vertical = 60.dp), // Height / 2 - ItemHeight / 2 = 160/2 - 40/2 = 60
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            items(items.size) { index ->
                val item = items[index]
                
                // Using a derived state to determine selection/scaling to avoid excessive recomposition
                val isSelected = centerIndex == index
                
                Box(
                    modifier = Modifier
                        .height(40.dp)
                        .fillMaxWidth()
                        .semantics { selected = isSelected }
                        .clickable {
                            onItemSelected(item)
                            scope.launch { state.scrollToItem(index) }
                        }
                        .graphicsLayer {
                            // Subdue items that are not in the center
                            alpha = if (isSelected) 1f else 0.4f
                            scaleX = if (isSelected) 1.2f else 0.9f
                            scaleY = if (isSelected) 1.2f else 0.9f
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = format(item),
                        style = MaterialTheme.typography.titleLarge,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
    }
}
