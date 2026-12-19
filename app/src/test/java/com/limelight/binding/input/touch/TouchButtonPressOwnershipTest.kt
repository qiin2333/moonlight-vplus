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

    @Test fun delayedReleaseFromAnOlderTouchCannotReleaseANewerPress() {
        val ownership = TouchButtonPressOwnership()
        val oldTouchToken = ownership.press(MouseButtonPacket.BUTTON_LEFT)
        assertTrue(ownership.release(MouseButtonPacket.BUTTON_LEFT, oldTouchToken))

        val newTouchToken = ownership.press(MouseButtonPacket.BUTTON_LEFT)
        assertFalse(ownership.release(MouseButtonPacket.BUTTON_LEFT, oldTouchToken))
        assertTrue(ownership.release(MouseButtonPacket.BUTTON_LEFT, newTouchToken))
    }
}

class AbsoluteTouchContextMovementTest {
    @Test fun longPressKeepsForwardingMovementAfterTheInitialDeadZone() {
        assertFalse(shouldUpdateAbsoluteTouchPosition(
            confirmedTap = false,
            confirmedLongPress = false,
            movedBeyondDeadZone = false
        ))
        assertTrue(shouldUpdateAbsoluteTouchPosition(
            confirmedTap = false,
            confirmedLongPress = true,
            movedBeyondDeadZone = false
        ))
    }
}
