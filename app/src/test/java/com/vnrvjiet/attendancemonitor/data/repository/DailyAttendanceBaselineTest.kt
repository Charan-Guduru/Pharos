package com.vnrvjiet.attendancemonitor.data.repository

import com.google.gson.Gson
import com.vnrvjiet.attendancemonitor.data.local.entity.EduPrimeAttendanceEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

class DailyAttendanceBaselineTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val beforeMidnight = Instant.parse("2026-12-17T18:29:00Z").toEpochMilli()
    private val afterMidnight = Instant.parse("2026-12-17T18:31:00Z").toEpochMilli()
    private val previousDay = AttendanceDay.at(beforeMidnight, zone)
    private val nextDay = AttendanceDay.at(afterMidnight, zone)
    private val original = listOf(portalRow(2, beforeMidnight - 1000))
    private val cached = listOf(portalRow(3, beforeMidnight))
    private val oldBaseline = DailyAttendanceBaseline.capture(previousDay, original)

    @Test
    fun sameDayReopenAndRepeatedChecksRetainUnacknowledgedChanges() {
        val reopened = DailyAttendanceBaseline.forDay(oldBaseline, previousDay, cached)
        assertSame(oldBaseline, reopened)
        assertEquals(cached, reopened.changesFor(previousDay, cached))
        assertSame(reopened, DailyAttendanceBaseline.forDay(reopened, previousDay, cached))
    }

    @Test
    fun midnightHidesUnacknowledgedChangesBeforeAnOfflineRollover() {
        assertNotEquals(previousDay, nextDay)
        assertTrue(oldBaseline.changesFor(nextDay, cached).isEmpty())
        val rollover = DailyAttendanceBaseline.forDay(oldBaseline, nextDay, cached)
        assertEquals(beforeMidnight, rollover.cacheTimestamp)
        assertEquals(DailyAttendanceTotals(3, 5), rollover.totals.getValue("SYNTHETIC"))
        assertTrue(rollover.changesFor(nextDay, cached).isEmpty())
        assertEquals(listOf(portalRow(3, beforeMidnight)), cached)
    }

    @Test
    fun longGapAndFailedFetchKeepBaselineUntilValidCacheUpdate() {
        val later = afterMidnight + TimeUnit.DAYS.toMillis(4)
        val day = AttendanceDay.at(later, zone)
        val persisted = Gson().toJson(oldBaseline)
        val restored = Gson().fromJson(persisted, DailyAttendanceBaseline::class.java)
        val baseline = DailyAttendanceBaseline.forDay(restored, day, cached)
        assertTrue(baseline.changesFor(day, cached).isEmpty())
        assertSame(baseline, DailyAttendanceBaseline.forDay(baseline, day, cached))
        val validRefresh = listOf(portalRow(4, later))
        assertEquals(validRefresh, baseline.changesFor(day, validRefresh))
    }

    @Test
    fun timezoneSwitchInvalidatesEvenWhenCalendarDateMatches() {
        val sameDateDifferentZone = AttendanceDay.at(beforeMidnight, ZoneId.of("Asia/Colombo"))
        assertEquals(previousDay.date, sameDateDifferentZone.date)
        assertNotEquals(previousDay, sameDateDifferentZone)
        assertTrue(oldBaseline.changesFor(sameDateDifferentZone, cached).isEmpty())
        assertEquals(sameDateDifferentZone, DailyAttendanceBaseline.forDay(oldBaseline, sameDateDifferentZone, cached).day)
        assertEquals(60_000L, previousDay.millisUntilNextDay(beforeMidnight))
    }

    @Test
    fun midnightDeadlineUsesDstAwareCalendarDay() {
        val springMidnight = Instant.parse("2026-03-08T05:00:00Z").toEpochMilli()
        val newYork = AttendanceDay.at(springMidnight, ZoneId.of("America/New_York"))
        assertEquals(TimeUnit.HOURS.toMillis(23), newYork.millisUntilNextDay(springMidnight))
    }

    @Test
    fun aClockRewindDoesNotKeepAutomaticSyncFreshUntilTheFutureTimestamp() = runBlocking {
        val coordinator = SyncCoordinator(nowMillis = { beforeMidnight })
        val result = coordinator.run(
            source = SyncSource.STARTUP,
            autoEnabled = { true },
            lastSuccessAt = { afterMidnight },
            recordSuccess = {},
            refreshCache = { false }
        )
        assertEquals(SyncOutcome.Success(false), result)
    }

    @Test
    fun acknowledgmentCannotHideAReplacementDayOrNewerCache() {
        assertNull(DailyAttendanceBaseline.acknowledge(previousDay, beforeMidnight, nextDay, cached))
        val newer = listOf(portalRow(4, afterMidnight))
        assertNull(DailyAttendanceBaseline.acknowledge(nextDay, beforeMidnight, nextDay, newer))
        val acknowledged = DailyAttendanceBaseline.acknowledge(nextDay, afterMidnight, nextDay, newer)!!
        assertTrue(acknowledged.changesFor(nextDay, newer).isEmpty())
    }

    @Test
    fun rolloverWaitsForAnInFlightSyncAndUsesItsCommittedCache() = runBlocking {
        val coordinator = SyncCoordinator(nowMillis = { afterMidnight })
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var liveCache = cached
        val refresh = async {
            coordinator.run(
                source = SyncSource.MANUAL,
                autoEnabled = { true },
                lastSuccessAt = { 0L },
                recordSuccess = {},
                refreshCache = {
                    started.complete(Unit)
                    finish.await()
                    liveCache = listOf(portalRow(4, afterMidnight))
                    false
                }
            )
        }
        started.await()
        val rollover = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.withExclusiveAccess { DailyAttendanceBaseline.forDay(oldBaseline, nextDay, liveCache) }
        }
        assertFalse(rollover.isCompleted)
        finish.complete(Unit)
        assertEquals(SyncOutcome.Success(false), refresh.await())
        assertEquals(afterMidnight, rollover.await().cacheTimestamp)
    }

    @Test
    fun rolloverAlreadyRunningDoesNotDiscardTheStartupSync() = runBlocking {
        val coordinator = SyncCoordinator()
        val rolloverStarted = CompletableDeferred<Unit>()
        val finishRollover = CompletableDeferred<Unit>()
        val rollover = async {
            coordinator.withExclusiveAccess {
                rolloverStarted.complete(Unit)
                finishRollover.await()
            }
        }
        rolloverStarted.await()
        val sync = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.run(
                source = SyncSource.STARTUP,
                autoEnabled = { true },
                lastSuccessAt = { 0L },
                recordSuccess = {},
                refreshCache = { false }
            )
        }
        assertFalse(sync.isCompleted)
        finishRollover.complete(Unit)
        rollover.await()
        assertEquals(SyncOutcome.Success(false), sync.await())
    }

    private fun portalRow(attended: Int, syncedAt: Long) = EduPrimeAttendanceEntity(
        subjectCode = "SYNTHETIC",
        subjectName = null,
        conductedClasses = 5,
        attendedClasses = attended,
        attendancePercentage = attended * 20.0,
        lastSyncedAt = syncedAt
    )
}
