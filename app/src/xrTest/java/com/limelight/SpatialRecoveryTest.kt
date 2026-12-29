package com.limelight

import org.junit.Assert.*
import org.junit.Test

class SpatialRecoveryTest {
    @Test fun retryOnlyNetworkOrVideoLoss() {
        for (code in listOf(-1, -100, -101, -102)) assertTrue(SpatialRecovery.transient(code))
        for (code in listOf(0, -103, -104, -6410)) assertFalse(SpatialRecovery.transient(code))
    }

    @Test fun noRetryLoopOrBlockedForegroundResume() {
        assertTrue(SpatialRecovery.allowed(false, -1, 500))
        assertFalse(SpatialRecovery.allowed(false, 500, 60499))
        assertTrue(SpatialRecovery.allowed(false, 500, 60500))
        assertTrue(SpatialRecovery.allowed(true, 500, 501))
    }
}
