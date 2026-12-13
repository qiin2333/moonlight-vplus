package com.limelight.utils.easytier

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanDirectRuntimeCapabilityTest {
    @Test
    fun onlyPinnedArm64BuildOnSupportedAndroidEnablesEntry() {
        val pin = "ab".repeat(32)
        assertFalse(LanDirectRuntime.supportsStrictBuild("", 33, true, "arm64-v8a"))
        assertFalse(LanDirectRuntime.supportsStrictBuild("AB".repeat(32), 33, true, "arm64-v8a"))
        assertFalse(LanDirectRuntime.supportsStrictBuild(pin, 22, true, "arm64-v8a"))
        assertFalse(LanDirectRuntime.supportsStrictBuild(pin, 33, false, "arm64-v8a"))
        assertFalse(LanDirectRuntime.supportsStrictBuild(pin, 33, true, "x86_64"))
        assertTrue(LanDirectRuntime.supportsStrictBuild(pin, 33, true, "arm64-v8a"))
    }
}
