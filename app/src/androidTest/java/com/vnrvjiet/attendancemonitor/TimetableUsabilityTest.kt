package com.vnrvjiet.attendancemonitor

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.ui.components.WheelTimePickerDialog
import com.vnrvjiet.attendancemonitor.ui.screens.timetable.AddPeriodDialog
import com.vnrvjiet.attendancemonitor.ui.screens.timetable.DeletePeriodConfirmation
import com.vnrvjiet.attendancemonitor.ui.screens.timetable.PeriodItem
import com.vnrvjiet.attendancemonitor.ui.screens.timetable.TimetableItemModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimetableUsabilityTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun deleteIconRequiresConfirmationAndCancelLeavesThePeriodVisible() {
        val item = TimetableItemModel(
            TimetableEntryEntity(id = 21, dayOfWeek = 1, startTime = "12:17 PM", endTime = "01:17 PM",
                subjectId = null, customName = "Lunch", isAttendanceTracked = false), "Lunch", null
        )
        val removing = mutableStateOf(false)
        val rowVisible = mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (rowVisible.value) PeriodItem(item, {}, { removing.value = true })
                if (removing.value) DeletePeriodConfirmation(item, { removing.value = false }) {
                    removing.value = false
                    rowVisible.value = false
                }
            }
        }

        compose.onNodeWithContentDescription("Delete period: Lunch").performClick()
        compose.onNodeWithText("Delete Period?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Lunch").assertIsDisplayed()
        compose.onNodeWithContentDescription("Delete period: Lunch").performClick()
        compose.onNodeWithText("Delete Period").performClick()
        compose.onNodeWithText("Lunch").assertDoesNotExist()
    }

    @Test
    fun selectCustomMinuteAndReturnToCommonMinutesWithoutLosingIt() {
        var result: String? = null
        compose.setContent {
            MaterialTheme {
                WheelTimePickerDialog("12:17 PM", {}, { result = it })
            }
        }

        compose.onNodeWithText("17").assertIsDisplayed()
        compose.onNodeWithText("Edit Minutes").performClick()
        compose.onNodeWithText("18").performClick()
        compose.onNodeWithText("Common Minutes").performClick()
        compose.onNodeWithText("18").assertIsDisplayed()
        compose.onNodeWithText("OK").performClick()
        assertEquals("12:18 PM", result)
    }

    @Test
    fun editingUnusualEventDoesNotSaveUntilExplicitConfirmation() {
        var saved: Triple<Long?, String, String>? = null
        val existing = TimetableEntryEntity(
            id = 19, dayOfWeek = 1, startTime = "08:59 AM", endTime = "10:17 AM",
            subjectId = null, customName = "Event", isAttendanceTracked = false
        )
        compose.setContent {
            MaterialTheme {
                AddPeriodDialog(emptyList(), existing, null, {}, { id, start, end, _, _, _ ->
                    saved = Triple(id, start, end)
                })
            }
        }

        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Unusual Start Time").assertIsDisplayed()
        assertNull(saved)
        compose.onNodeWithText("Edit Time").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertNull(saved)
        compose.onNodeWithText("08:59 AM").assertIsDisplayed()
        compose.onNodeWithText("10:17 AM").assertIsDisplayed()
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Confirm").performClick()
        assertEquals(Triple(19L, "08:59 AM", "10:17 AM"), saved)
    }
}
