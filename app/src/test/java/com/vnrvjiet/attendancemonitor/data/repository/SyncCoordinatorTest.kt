package com.vnrvjiet.attendancemonitor.data.repository

import com.vnrvjiet.attendancemonitor.ui.screens.sync.SyncUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SyncCoordinatorTest {
    private val now = 3_600_000L
    private val events = mutableListOf<String>()
    private val coordinator = SyncCoordinator(nowMillis = { now }, log = { events.add(it) })
    private var lastSuccess = 0L
    private var autoEnabled = true

    private suspend fun sync(
        source: SyncSource,
        verify: suspend () -> Unit = {},
        refresh: suspend () -> Boolean = { false }
    ): SyncOutcome = coordinator.run(source, { autoEnabled }, { lastSuccess }, { lastSuccess = it }, refresh, verify)

    @Test
    fun staleStartupUpdatesTimeAndFreshAutomaticTriggersSkip() = runBlocking {
        lastSuccess = now - 900_001
        var refreshes = 0
        assertEquals(SyncOutcome.Success(false), sync(SyncSource.STARTUP) {
            refreshes++
            false
        })
        assertEquals(now, lastSuccess)
        assertEquals(SyncOutcome.Skipped(SyncSkipReason.FRESH), sync(SyncSource.CONNECTIVITY))
        assertEquals(1, refreshes)
    }

    @Test
    fun fullFifteenMinutesIsStillFresh() = runBlocking {
        lastSuccess = now - 900_000
        assertEquals(SyncOutcome.Skipped(SyncSkipReason.FRESH), sync(SyncSource.PERIODIC))
    }

    @Test
    fun overlappingTriggersDoNotQueueAndSuccessIsRecordedBeforeVerificationFinishes() = runBlocking {
        val refreshStarted = CompletableDeferred<Unit>()
        val allowCommit = CompletableDeferred<Unit>()
        val verificationStarted = CompletableDeferred<Unit>()
        val allowVerification = CompletableDeferred<Unit>()

        val startup = async {
            sync(SyncSource.STARTUP, verify = {
                verificationStarted.complete(Unit)
                allowVerification.await()
            }) {
                refreshStarted.complete(Unit)
                allowCommit.await()
                false
            }
        }
        try {
            refreshStarted.await()
            for (source in listOf(SyncSource.CONNECTIVITY, SyncSource.PERIODIC, SyncSource.MANUAL)) {
                assertEquals(SyncOutcome.Skipped(SyncSkipReason.IN_PROGRESS), sync(source))
            }
            allowCommit.complete(Unit)
            verificationStarted.await()
            assertEquals(now, lastSuccess)
            assertEquals(SyncOutcome.Skipped(SyncSkipReason.IN_PROGRESS), sync(SyncSource.CONNECTIVITY))
        } finally {
            allowCommit.complete(Unit)
            allowVerification.complete(Unit)
        }
        assertEquals(SyncOutcome.Success(false), startup.await())
        assertEquals(SyncOutcome.Skipped(SyncSkipReason.FRESH), sync(SyncSource.PERIODIC))
    }

    @Test
    fun disabledAutomaticSyncDoesNotBlockManualOrChangeItsMappingResult() = runBlocking {
        lastSuccess = now
        autoEnabled = false
        assertEquals(SyncOutcome.Skipped(SyncSkipReason.DISABLED), sync(SyncSource.STARTUP))
        assertEquals(SyncOutcome.Skipped(SyncSkipReason.DISABLED), sync(SyncSource.PERIODIC))
        assertEquals(SyncOutcome.Success(true), sync(SyncSource.MANUAL) { true })
    }

    @Test
    fun invalidResponseDoesNotReplaceCacheOrSuppressNextAttempt() = runBlocking {
        var cache = listOf("existing")
        assertEquals(SyncOutcome.Failed(SyncFailure.INVALID_RESPONSE), sync(SyncSource.STARTUP) {
            cache = EduPrimeAttendanceParser.parse("<html>Unexpected response</html>").map { it.subjectCode }
            false
        })
        assertEquals(listOf("existing"), cache)
        assertEquals(0L, lastSuccess)
        assertTrue(events.any { "category=INVALID_RESPONSE" in it && "cache_commit=none" in it })
        assertEquals(SyncOutcome.Success(false), sync(SyncSource.CONNECTIVITY))
    }

    @Test
    fun cancellationPropagatesAndReleasesCoordinationGuard() = runBlocking {
        try {
            sync(SyncSource.STARTUP) { throw CancellationException() }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
        }
        assertEquals(0L, lastSuccess)
        assertEquals(SyncOutcome.Success(false), sync(SyncSource.CONNECTIVITY))
    }

    @Test
    fun displayUsesNewestTimestampAndDistinguishesNeverSynced() {
        assertFalse(SyncUiState().success)
        val state = SyncUiState(lastManualSyncAt = 30L, lastAutoSyncAt = 10L, lastStartupSyncAt = 20L)
        assertTrue(state.success)
        assertEquals(20L, state.latestAutomaticSyncAt)
        assertEquals(30L, state.latestSuccessfulSyncAt)
        assertEquals(40L, state.copy(lastAutoSyncAt = 40L).latestSuccessfulSyncAt)
    }
}
