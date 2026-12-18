package com.vnrvjiet.attendancemonitor.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

enum class SyncSource {
    STARTUP, CONNECTIVITY, PERIODIC, MANUAL
}

enum class SyncSkipReason {
    DISABLED, FRESH, IN_PROGRESS, AUTHENTICATION_PAUSED, SEMESTER_REVIEW, INCOMPLETE_SUBJECT_SET
}

enum class SyncFailure(val message: String) {
    MISSING_CREDENTIALS("Enter your EduPrime credentials in Settings."),
    AUTHENTICATION("EduPrime rejected the saved login. Check your credentials in Settings, then sync manually."),
    SESSION_EXPIRED("The EduPrime session expired. Try syncing again."),
    NO_INTERNET("No validated internet connection. Check your connection or sign in to Wi-Fi."),
    NETWORK("The connection to EduPrime was interrupted. Try again when it is stable."),
    TIMEOUT("EduPrime did not respond in time."),
    SERVER_UNAVAILABLE("EduPrime is temporarily unavailable. Try again later."),
    RATE_LIMITED("EduPrime has temporarily limited requests. Try again later."),
    PORTAL("EduPrime rejected the request."),
    INVALID_RESPONSE("EduPrime returned an unrecognized attendance response."),
    INTERNAL("Unable to complete synchronization.")
}

sealed interface SyncOutcome {
    data class Success(val hasMissingMappings: Boolean) : SyncOutcome
    data class Skipped(val reason: SyncSkipReason) : SyncOutcome
    data class Failed(
        val category: SyncFailure,
        val retryAtMillis: Long? = null,
        val deferred: Boolean = false
    ) : SyncOutcome
}

internal class SyncDeferred(val reason: SyncSkipReason) : Exception()

internal class SyncException(
    val category: SyncFailure,
    val retryAtMillis: Long? = null,
    val httpStatus: Int? = null,
    val deferred: Boolean = false
) : Exception(category.message)

internal class SyncCoordinator(
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val monotonicNanos: () -> Long = System::nanoTime,
    private val log: (String) -> Unit = {}
) {
    private val mutex = Mutex()
    private val syncAdmission = Mutex()
    private val attemptIds = AtomicLong()

    suspend fun <T> withExclusiveAccess(action: suspend () -> T): T = mutex.withLock { action() }

    suspend fun run(
        source: SyncSource,
        autoEnabled: () -> Boolean,
        lastSuccessAt: () -> Long,
        recordSuccess: (Long) -> Unit,
        refreshCache: suspend () -> Boolean,
        verify: suspend () -> Unit = {},
        skipAutomaticWork: () -> SyncSkipReason? = { null },
        onComplete: suspend (SyncOutcome) -> Unit = {}
    ): SyncOutcome {
        val attemptId = attemptIds.incrementAndGet()
        val start = monotonicNanos()
        var cacheCommitted = false

        fun event(fields: String) {
            val durationMs = (monotonicNanos() - start) / 1_000_000
            log("source=$source attempt=$attemptId $fields duration_ms=$durationMs cache_commit=${if (cacheCommitted) "committed" else "none"}")
        }

        fun skip(reason: SyncSkipReason): SyncOutcome.Skipped {
            event("phase=refresh decision=skip reason=$reason")
            return SyncOutcome.Skipped(reason)
        }

        suspend fun complete(outcome: SyncOutcome): SyncOutcome {
            try {
                onComplete(outcome)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                event("phase=notification outcome=failure category=INTERNAL")
            }
            return outcome
        }

        if (!syncAdmission.tryLock()) return skip(SyncSkipReason.IN_PROGRESS)
        var hasExclusiveAccess = false
        try {
            mutex.lock()
            hasExclusiveAccess = true
            if (source != SyncSource.MANUAL) {
                if (!autoEnabled()) return skip(SyncSkipReason.DISABLED)
                val lastSuccess = lastSuccessAt()
                if (lastSuccess > 0 && nowMillis() - lastSuccess in 0L..FRESHNESS_MILLIS) {
                    return skip(SyncSkipReason.FRESH)
                }
                skipAutomaticWork()?.let { return skip(it) }
            }

            event("phase=refresh decision=run")
            val hasMissingMappings = refreshCache()
            cacheCommitted = true
            recordSuccess(nowMillis())
            event("phase=refresh outcome=success")
            try {
                verify()
                event("phase=verification outcome=success")
            } catch (exception: CancellationException) {
                event("phase=verification outcome=cancelled")
                throw exception
            } catch (_: Exception) {
                event("phase=verification outcome=failure category=INTERNAL")
            }
            return complete(SyncOutcome.Success(hasMissingMappings))
        } catch (exception: SyncDeferred) {
            return skip(exception.reason)
        } catch (exception: CancellationException) {
            if (!cacheCommitted) event("phase=refresh outcome=cancelled")
            throw exception
        } catch (exception: Exception) {
            val failure = exception as? SyncException
            val category = failure?.category ?: SyncFailure.INTERNAL
            event("phase=refresh outcome=failure category=$category deferred=${failure?.deferred == true}")
            return complete(SyncOutcome.Failed(category, failure?.retryAtMillis, failure?.deferred == true))
        } finally {
            if (hasExclusiveAccess) mutex.unlock()
            syncAdmission.unlock()
        }
    }

    private companion object {
        const val FRESHNESS_MILLIS = 15 * 60 * 1000L
    }
}
