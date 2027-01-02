package com.limelight.utils.easytier

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteFailureHintsTest {
    @Test
    fun permissionHintStartsWithSecondFailureForTheSameHost() {
        val hints = RemoteFailureHints()
        assertFalse(hints.failed("first"))
        assertFalse(hints.failed("second"))
        assertTrue(hints.failed("first"))
        assertTrue(hints.failed("first"))
        hints.reset("first")
        assertFalse(hints.failed("first"))
        assertTrue(hints.failed("second"))
    }
}
