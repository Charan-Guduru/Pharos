package com.vnrvjiet.attendancemonitor.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.vnrvjiet.attendancemonitor.data.repository.AttendanceDay
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal fun observeAttendanceDays(context: Context) = callbackFlow {
    var timer: Job? = null
    fun schedule() {
        timer?.cancel()
        timer = launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                val day = AttendanceDay.at(now)
                trySend(day)
                delay(day.millisUntilNextDay(System.currentTimeMillis()))
            }
        }
    }

    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = schedule()
    }
    val filter = IntentFilter().apply {
        addAction(Intent.ACTION_TIME_CHANGED)
        addAction(Intent.ACTION_TIMEZONE_CHANGED)
        addAction(Intent.ACTION_DATE_CHANGED)
    }
    ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    schedule()
    awaitClose {
        timer?.cancel()
        context.unregisterReceiver(receiver)
    }
}.distinctUntilChanged()
