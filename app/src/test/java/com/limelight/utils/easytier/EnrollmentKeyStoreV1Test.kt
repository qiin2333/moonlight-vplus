package com.limelight.utils.easytier

import org.junit.Assert.assertThrows
import org.junit.Test

class EnrollmentKeyStoreV1Test {
    @Test
    fun platformGateFailsClosedBeforeAndroid23() {
        assertThrows(IllegalStateException::class.java) { EnrollmentKeyStoreV1.requireSupportedSdk(22) }
        EnrollmentKeyStoreV1.requireSupportedSdk(23)
    }
}
