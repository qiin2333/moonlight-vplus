package com.limelight.binding.input.touch

import com.limelight.nvstream.input.MouseButtonPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchButtonPressOwnershipTest {
    @Test fun completedTouchPressCannotBeReleasedAgainByLaterCancellation() {
        val ownership = TouchButtonPressOwnership()
        ownership.press(MouseButtonPacket.BUTTON_LEFT)

        assertTrue(ownership.release(MouseButtonPacket.BUTTON_LEFT))
        assertFalse(ownership.release(MouseButtonPacket.BUTTON_LEFT))
        assertNull(ownership.releaseOwnedButton())
    }

    @Test fun cancellationReleasesTheTouchOwnedButtonOnlyOnce() {
        val ownership = TouchButtonPressOwnership()
        ownership.press(MouseButtonPacket.BUTTON_RIGHT)

        assertEquals(MouseButtonPacket.BUTTON_RIGHT, ownership.releaseOwnedButton())
        assertNull(ownership.releaseOwnedButton())
        assertFalse(ownership.release(MouseButtonPacket.BUTTON_RIGHT))
    }
}
