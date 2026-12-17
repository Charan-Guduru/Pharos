package com.vnrvjiet.attendancemonitor.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PortalHttpFailureTest {
    @Test
    fun classifiesStatusAndAuthenticationStage() {
        assertEquals(SyncFailure.AUTHENTICATION, portalHttpFailure(401, null, false).category)
        assertEquals(SyncFailure.SESSION_EXPIRED, portalHttpFailure(401, null, true).category)
        assertEquals(SyncFailure.TIMEOUT, portalHttpFailure(408, null, true).category)
        assertEquals(SyncFailure.TIMEOUT, portalHttpFailure(504, null, true).category)
        assertEquals(SyncFailure.SERVER_UNAVAILABLE, portalHttpFailure(503, null, true).category)
        assertEquals(SyncFailure.PORTAL, portalHttpFailure(404, null, true).category)
    }

    @Test
    fun parsesRetryAfterSecondsAndHttpDate() {
        val failure = portalHttpFailure(429, "60", true, nowMillis = 2_000L)
        assertEquals(SyncFailure.RATE_LIMITED, failure.category)
        assertEquals(62_000L, failure.retryAtMillis)
        assertEquals(60_000L, portalHttpFailure(503, "Thu, 01 Jan 1970 00:01:00 GMT", true, 0L).retryAtMillis)
        assertNull(portalHttpFailure(503, "invalid", true, 0L).retryAtMillis)
    }
}
