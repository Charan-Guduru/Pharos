package com.vnrvjiet.attendancemonitor.data.repository

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

internal fun portalHttpFailure(
    status: Int,
    retryAfter: String?,
    authenticated: Boolean,
    nowMillis: Long = System.currentTimeMillis()
): SyncException {
    val category = when {
        status == 429 -> SyncFailure.RATE_LIMITED
        status == 408 || status == 504 -> SyncFailure.TIMEOUT
        status in 500..599 -> SyncFailure.SERVER_UNAVAILABLE
        status in setOf(401, 403) && authenticated -> SyncFailure.SESSION_EXPIRED
        status == 401 -> SyncFailure.AUTHENTICATION
        else -> SyncFailure.PORTAL
    }
    val retryAt = if (status == 429 || status == 503) parseRetryAfter(retryAfter, nowMillis) else null
    return SyncException(category, retryAtMillis = retryAt, httpStatus = status)
}

private fun parseRetryAfter(header: String?, nowMillis: Long): Long? {
    val value = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val seconds = value.toLongOrNull()
    if (seconds != null) {
        return seconds.takeIf { it > 0 && it <= (Long.MAX_VALUE - nowMillis) / 1000L }
            ?.let { nowMillis + it * 1000L }
    }
    return try {
        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
            .toInstant().toEpochMilli().takeIf { it > nowMillis }
    } catch (_: DateTimeParseException) {
        null
    }
}
