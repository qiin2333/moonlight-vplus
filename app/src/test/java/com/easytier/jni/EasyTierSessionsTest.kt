package com.easytier.jni

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EasyTierSessionsTest {
    @Test
    fun stoppingAnActiveSessionClosesItExactlyOnce() {
        val sessions = EasyTierSessions()
        val token = checkNotNull(sessions.request())
        var stops = 0
        assertNull(sessions.request())
        assertTrue(sessions.attach(token) { stops++; true })
        sessions.stop()
        sessions.stop()
        assertEquals(1, stops)
        assertNull(sessions.requested.value)
    }

    @Test
    fun cancelledStartAndStaleCallbacksCannotStopTheNextSession() {
        val sessions = EasyTierSessions()
        val cancelled = checkNotNull(sessions.request())
        sessions.stop(cancelled)
        val next = checkNotNull(sessions.request())
        var stopped = false
        assertTrue(sessions.attach(next) { stopped = true; true })
        assertFalse(sessions.attach(cancelled) { error("Cancelled session attached") })
        sessions.finish(cancelled)
        sessions.stop(cancelled)
        assertEquals(next, sessions.requested.value)
        assertFalse(stopped)
        sessions.stop(next)
        assertTrue(stopped)
    }

    @Test
    fun failedStopKeepsItsOwnerUntilRetrySucceeds() {
        val sessions = EasyTierSessions()
        val token = checkNotNull(sessions.request())
        var attempts = 0
        sessions.attach(token) { ++attempts == 2 }
        assertNull(sessions.failedStop.value)
        assertFalse(sessions.stop())
        assertEquals(token, sessions.requested.value)
        assertEquals(token, sessions.failedStop.value)
        assertNull(sessions.request())
        assertTrue(sessions.stop(token))
        assertNull(sessions.requested.value)
        assertNull(sessions.failedStop.value)
        assertTrue(sessions.stop(token))
        assertEquals(2, attempts)
    }

    @Test
    fun failedLifecycleCleanupCanBeRetriedWithoutAffectingTheNextStart() {
        val sessions = EasyTierSessions()
        val owner = checkNotNull(sessions.request())
        assertFalse(sessions.completeStop(owner, stopped = false))
        assertTrue(sessions.attach(owner) { true })
        assertEquals(owner, sessions.failedStop.value)
        assertTrue(sessions.stop(owner))
        val next = checkNotNull(sessions.request())
        sessions.completeStop(owner, stopped = false)
        assertEquals(next, sessions.requested.value)
        assertNull(sessions.failedStop.value)
    }
}
