package com.limelight.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class MouseCaptureModeTest {
    @Test fun autoOnlyCapturesAnExternalMouseOnARotatedFullscreenDisplay() {
        for (multiWindow in listOf(true, false)) {
            for (rotated in listOf(true, false)) {
                for (mouse in listOf(true, false)) {
                    assertEquals(!multiWindow && rotated && mouse,
                        MouseCaptureMode.AUTO.shouldCapture(multiWindow, rotated) { mouse })
                    assertEquals(true, MouseCaptureMode.ALWAYS.shouldCapture(multiWindow, rotated) { mouse })
                    assertEquals(false, MouseCaptureMode.NEVER.shouldCapture(multiWindow, rotated) { mouse })
                }
            }
        }
    }

    @Test fun explicitModeTakesPrecedenceOverLegacyLock() {
        assertEquals(MouseCaptureMode.AUTO, MouseCaptureMode.resolve(null, false))
        assertEquals(MouseCaptureMode.ALWAYS, MouseCaptureMode.resolve(null, true))
        assertEquals(MouseCaptureMode.NEVER, MouseCaptureMode.resolve("never", true))
        assertEquals(MouseCaptureMode.AUTO, MouseCaptureMode.resolve("auto", true))
        assertEquals(MouseCaptureMode.AUTO, MouseCaptureMode.resolve("unknown", false))
    }
}
