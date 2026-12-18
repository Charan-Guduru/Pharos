package com.vnrvjiet.attendancemonitor.util

import java.text.SimpleDateFormat
import java.util.*

object TimeUtils {
    private val periodPattern = Regex("""(\p{Nd}{1,2}):(\p{Nd}{2})\s+(AM|PM)""", RegexOption.IGNORE_CASE)

    internal fun parsePeriodTime(time: String): Int? {
        val match = periodPattern.matchEntire(time.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull()?.takeIf { it in 1..12 } ?: return null
        val minute = match.groupValues[2].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
        return (hour % 12) * 60 + minute + if (match.groupValues[3].equals("PM", true)) 720 else 0
    }
    private val timeFormatter12 = SimpleDateFormat("hh:mm a", Locale.getDefault())

    fun parseTimeToMinutes(timeStr: String): Int {
        return try {
            val date = timeFormatter12.parse(timeStr)
            val calendar = Calendar.getInstance().apply { 
                if (date != null) time = date 
            }
            calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
        } catch (e: Exception) {
            0
        }
    }

    fun getCurrentTimeInMinutes(): Int {
        val calendar = Calendar.getInstance()
        return calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
    }

    fun formatTo12Hour(timestamp: Long): String {
        if (timestamp == 0L) return "Never"
        val sdf = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
        return sdf.format(Date(timestamp))
    }
}
