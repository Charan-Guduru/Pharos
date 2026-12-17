package com.vnrvjiet.attendancemonitor.worker

import com.vnrvjiet.attendancemonitor.data.repository.SyncFailure
import com.vnrvjiet.attendancemonitor.data.repository.SyncOutcome

internal object BackgroundSyncPolicy {
    private const val MAX_ATTEMPTS = 3

    enum class Decision { COMPLETE, RETRY, EXHAUSTED, ACTION_REQUIRED, TERMINAL }

    fun decide(outcome: SyncOutcome, attemptNumber: Int): Decision = when (outcome) {
        is SyncOutcome.Success, is SyncOutcome.Skipped -> Decision.COMPLETE
        is SyncOutcome.Failed -> when {
            outcome.deferred -> Decision.COMPLETE
            outcome.category in actionRequired -> Decision.ACTION_REQUIRED
            outcome.category !in transient -> Decision.TERMINAL
            attemptNumber < MAX_ATTEMPTS -> Decision.RETRY
            else -> Decision.EXHAUSTED
        }
    }

    fun shouldNotify(decision: Decision, consecutiveFailures: Int): Boolean = when (decision) {
        Decision.EXHAUSTED, Decision.ACTION_REQUIRED -> true
        Decision.TERMINAL -> consecutiveFailures >= 2
        Decision.RETRY -> consecutiveFailures >= MAX_ATTEMPTS
        Decision.COMPLETE -> false
    }

    private val actionRequired = setOf(SyncFailure.AUTHENTICATION, SyncFailure.MISSING_CREDENTIALS)
    private val transient = setOf(
        SyncFailure.NO_INTERNET,
        SyncFailure.NETWORK,
        SyncFailure.TIMEOUT,
        SyncFailure.SERVER_UNAVAILABLE,
        SyncFailure.RATE_LIMITED,
        SyncFailure.SESSION_EXPIRED
    )
}
