package com.vnrvjiet.attendancemonitor.data.repository

import com.vnrvjiet.attendancemonitor.worker.BackgroundSyncPolicy
import com.vnrvjiet.attendancemonitor.worker.BackgroundSyncPolicy.Decision
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BackgroundSyncPolicyTest {
    @Test
    fun transientFailuresRetrySilentlyAndNotifyAtExhaustion() {
        val transient = listOf(
            SyncFailure.NETWORK, SyncFailure.NO_INTERNET, SyncFailure.TIMEOUT,
            SyncFailure.SERVER_UNAVAILABLE, SyncFailure.RATE_LIMITED, SyncFailure.SESSION_EXPIRED
        )
        for (category in transient) {
            val outcome = SyncOutcome.Failed(category)
            assertEquals(Decision.RETRY, BackgroundSyncPolicy.decide(outcome, 1))
            assertEquals(Decision.RETRY, BackgroundSyncPolicy.decide(outcome, 2))
            assertEquals(Decision.EXHAUSTED, BackgroundSyncPolicy.decide(outcome, 3))
        }
        assertFalse(BackgroundSyncPolicy.shouldNotify(Decision.RETRY, 1))
        assertTrue(BackgroundSyncPolicy.shouldNotify(Decision.EXHAUSTED, 3))
    }

    @Test
    fun authRequiresActionAndMalformedResponsesNotifyOnlyIfPersistent() {
        assertEquals(Decision.ACTION_REQUIRED,
            BackgroundSyncPolicy.decide(SyncOutcome.Failed(SyncFailure.AUTHENTICATION), 1))
        assertTrue(BackgroundSyncPolicy.shouldNotify(Decision.ACTION_REQUIRED, 1))
        assertEquals(Decision.TERMINAL,
            BackgroundSyncPolicy.decide(SyncOutcome.Failed(SyncFailure.INVALID_RESPONSE), 1))
        assertFalse(BackgroundSyncPolicy.shouldNotify(Decision.TERMINAL, 1))
        assertTrue(BackgroundSyncPolicy.shouldNotify(Decision.TERMINAL, 2))
    }

    @Test
    fun skipsAndServerDeferralsCompleteSilently() {
        for (reason in SyncSkipReason.entries) {
            assertEquals(Decision.COMPLETE, BackgroundSyncPolicy.decide(SyncOutcome.Skipped(reason), 1))
        }
        val deferred = SyncOutcome.Failed(SyncFailure.RATE_LIMITED, 90_000L, deferred = true)
        assertEquals(Decision.COMPLETE, BackgroundSyncPolicy.decide(deferred, 2))
        assertFalse(BackgroundSyncPolicy.shouldNotify(Decision.COMPLETE, 3))
    }

    @Test
    fun failedRefreshPreservesCacheAndTimestampThenRetryCommits() = runBlocking {
        val coordinator = SyncCoordinator(nowMillis = { 2_000_000L })
        var lastSuccess = 100L
        var cache = "previous"
        suspend fun attempt(available: Boolean): SyncOutcome = coordinator.run(
            source = SyncSource.PERIODIC,
            autoEnabled = { true },
            lastSuccessAt = { lastSuccess },
            recordSuccess = { lastSuccess = it },
            refreshCache = {
                if (!available) throw SyncException(SyncFailure.NETWORK)
                cache = "current"
                false
            }
        )

        assertEquals(Decision.RETRY, BackgroundSyncPolicy.decide(attempt(false), 1))
        assertEquals("previous", cache)
        assertEquals(100L, lastSuccess)
        val retry = attempt(true)
        assertEquals(SyncOutcome.Success(false), retry)
        assertEquals(Decision.COMPLETE, BackgroundSyncPolicy.decide(retry, 2))
        assertEquals("current", cache)
        assertEquals(2_000_000L, lastSuccess)
    }
}
