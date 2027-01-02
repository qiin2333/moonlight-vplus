package com.limelight.binding.input

import com.limelight.preferences.PreferenceConfiguration
import com.limelight.utils.ConfigurationSyncManager
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class StylusMappingReviewFixesTest {
    @Test
    fun canceledFingerPointerUpDoesNotCancelActiveStylusState() {
        // Canceled stylus UP / POINTER_UP cancels mapped pen state.
        assertTrue(
            isCanceledStylusUpAction(
                StylusMotionActions.UP, STYLUS_MOTION_FLAG_CANCELED, actionPointerIsStylus = true
            )
        )
        assertTrue(
            isCanceledStylusUpAction(
                StylusMotionActions.POINTER_UP, STYLUS_MOTION_FLAG_CANCELED, actionPointerIsStylus = true
            )
        )
        // Canceled finger POINTER_UP in a mixed event must leave the pen state alone.
        assertFalse(
            isCanceledStylusUpAction(
                StylusMotionActions.POINTER_UP, STYLUS_MOTION_FLAG_CANCELED, actionPointerIsStylus = false
            )
        )
        assertFalse(
            isCanceledStylusUpAction(
                StylusMotionActions.UP, STYLUS_MOTION_FLAG_CANCELED, actionPointerIsStylus = false
            )
        )
        // Non-canceled flags and ACTION_CANCEL are not canceled-UP cases.
        assertFalse(
            isCanceledStylusUpAction(
                StylusMotionActions.POINTER_UP, 0, actionPointerIsStylus = true
            )
        )
        assertFalse(
            isCanceledStylusUpAction(
                StylusMotionActions.CANCEL, STYLUS_MOTION_FLAG_CANCELED, actionPointerIsStylus = true
            )
        )
    }

    @Test
    fun failedNativeDownRetriesDownBeforeMoveAndCleansUpOnUpOrCancel() {
        val state = NativeTouchDownRetryState()
        state.markDownFailed(7)
        assertTrue(state.needsDownRetry(7))
        assertEquals(
            listOf(NativeTouchMoveStep.RETRY_DOWN, NativeTouchMoveStep.MOVE),
            nativeTouchMoveSteps(state.needsDownRetry(7))
        )

        // After the retried DOWN succeeds, the same MOVE attempt continues with MOVE only.
        state.onDownSent(7)
        assertFalse(state.needsDownRetry(7))
        assertEquals(
            listOf(NativeTouchMoveStep.MOVE),
            nativeTouchMoveSteps(state.needsDownRetry(7))
        )

        // UP for a pointer whose DOWN never reached the host is skipped and clears state.
        state.markDownFailed(8)
        assertTrue(state.onPointerUp(8))
        assertFalse(state.needsDownRetry(8))
        assertTrue(state.pendingPointerIds().isEmpty())
        // UP for a delivered pointer is not skipped.
        assertFalse(state.onPointerUp(9))

        // Cancel sends host cancels only for delivered pointers, skipping pending DOWN ones.
        state.markDownFailed(10)
        val pendingIds = state.pendingPointerIds()
        assertEquals(listOf(10), pendingIds)
        assertEquals(listOf(101), nativeTouchCancelHostIds(listOf(100, 101), listOf(100)))
        state.clear()
        assertFalse(state.needsDownRetry(10))
        assertTrue(state.pendingPointerIds().isEmpty())
    }

    @Test
    fun canceledUpAndPointerUpAreRecognized() {
        assertTrue(isCanceledUpAction(StylusMotionActions.UP, STYLUS_MOTION_FLAG_CANCELED))
        assertTrue(isCanceledUpAction(StylusMotionActions.POINTER_UP, STYLUS_MOTION_FLAG_CANCELED))
        assertFalse(isCanceledUpAction(StylusMotionActions.MOVE, STYLUS_MOTION_FLAG_CANCELED))
        assertFalse(isCanceledUpAction(StylusMotionActions.CANCEL, STYLUS_MOTION_FLAG_CANCELED))
        assertFalse(isCanceledUpAction(StylusMotionActions.UP, 0))
        assertFalse(isCanceledUpAction(StylusMotionActions.POINTER_UP, 0))
    }

    @Test
    fun nativeTouchSendOutcomeDistinguishesUnsupportedFromTransientFailure() {
        assertEquals(StylusTouchSendOutcome.SENT, classifyTouchSendOutcome(0))
        assertEquals(
            StylusTouchSendOutcome.UNSUPPORTED,
            classifyTouchSendOutcome(STYLUS_LI_ERR_UNSUPPORTED)
        )
        assertEquals(StylusTouchSendOutcome.FAILED, classifyTouchSendOutcome(-1))
        assertEquals(StylusTouchSendOutcome.FAILED, classifyTouchSendOutcome(-2))
        assertEquals(StylusTouchSendOutcome.FAILED, classifyTouchSendOutcome(-5502))
    }

    @Test
    fun panZoomCancellationBroadcastsOnlyWhenNoStylusPointerIsActive() {
        assertEquals(
            PanZoomTouchCancellation.CancelAll,
            computePanZoomTouchCancellation(fingerPointerIds = listOf(0, 1, 2), stylusHostPointerIds = emptyList())
        )
        assertEquals(
            PanZoomTouchCancellation.CancelPointers(listOf(0, 2)),
            computePanZoomTouchCancellation(fingerPointerIds = listOf(0, 2, 0), stylusHostPointerIds = listOf(100))
        )
    }

    @Test
    fun filteredFingerEventReachesOwnedGestureBeforeCoreHandler() {
        val order = mutableListOf<String>()
        val filtered = Any()
        var coreEvent: Any? = null

        val handled = dispatchFilteredFingerEvent(
            filteredEvent = filtered,
            handleOwnedGesture = { event ->
                order += "owned"
                assertSame(filtered, event)
                true
            },
            handleCore = { event ->
                order += "core"
                coreEvent = event
                true
            }
        )

        assertTrue(handled)
        assertEquals(listOf("owned"), order)
        assertEquals(null, coreEvent)

        order.clear()
        val handledByCore = dispatchFilteredFingerEvent(
            filteredEvent = filtered,
            handleOwnedGesture = { event ->
                order += "owned"
                assertSame(filtered, event)
                false
            },
            handleCore = { event ->
                order += "core"
                coreEvent = event
                assertSame(filtered, event)
                true
            }
        )
        assertTrue(handledByCore)
        assertEquals(listOf("owned", "core"), order)
        assertSame(filtered, coreEvent)
    }

    @Test
    fun historySelectionIsAscendingAndSkipsNonMonotonicOrFutureSamples() {
        assertArrayEquals(
            intArrayOf(0, 1, 2),
            selectAscendingHistoryIndices(longArrayOf(100L, 110L, 120L), 130L)
        )
        // Non-monotonic history: skip 105 (<= 110) and 140 (>= current).
        assertArrayEquals(
            intArrayOf(0, 1, 3),
            selectAscendingHistoryIndices(longArrayOf(100L, 110L, 105L, 120L, 140L), 130L)
        )
        // Duplicate/equal timestamps are skipped; sample equal to current is not replayed.
        assertArrayEquals(
            intArrayOf(0, 2),
            selectAscendingHistoryIndices(longArrayOf(100L, 100L, 120L, 130L), 130L)
        )
        assertArrayEquals(intArrayOf(), selectAscendingHistoryIndices(longArrayOf(200L), 130L))
        assertArrayEquals(intArrayOf(), selectAscendingHistoryIndices(longArrayOf(), 130L))
    }

    @Test
    fun fallbackPulseIsPreemptedByNewContactAndClearedAfterPenUp() {
        val state = StylusFallbackTouchState()
        assertFalse(state.contactActive)
        assertFalse(state.hasPendingPulse())

        // Tap lifts -> contact ends but the 100 ms left-button pulse stays pending.
        state.onDown()
        assertTrue(state.contactActive)
        state.onUp(pulsePendingAfterUp = true)
        assertFalse(state.contactActive)
        assertTrue(state.hasPendingPulse())

        // A new contact preempts the pending pulse before it can release the next drag.
        state.onDown()
        assertTrue(state.contactActive)
        assertFalse(state.hasPendingPulse())

        // Pen up in the pulse window, then releaseAll/cancel: pulse must be tracked and cleared.
        state.onUp(pulsePendingAfterUp = true)
        assertTrue(state.hasPendingPulse())
        state.onCancel()
        assertFalse(state.hasPendingPulse())
        assertFalse(state.contactActive)

        // Active contact cancel also clears state.
        state.onDown()
        state.onCancel()
        assertFalse(state.contactActive)
        assertFalse(state.hasPendingPulse())
    }

    @Test
    fun showStylusModeInMenuPreferenceMatchesXmlAndSyncPolicy() {
        val key = PreferenceConfiguration.SHOW_STYLUS_MODE_IN_MENU_PREF_STRING
        assertEquals("checkbox_show_stylus_mode_in_menu", key)
        assertTrue(ConfigurationSyncManager.isPortableDefaultPreferenceKey(key))
        assertTrue(
            ConfigurationSyncManager.isPortableDefaultPreferenceKey(
                PreferenceConfiguration.STYLUS_MAPPING_MODE_PREF_STRING,
            )
        )
        assertFalse(key in PreferenceConfiguration.nonXmlResetPreferenceKeys)

        val mainDir = listOf(File("src/main"), File("app/src/main")).first(File::isDirectory)
        val document = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(File(mainDir, "res/xml/preferences.xml"))
        val androidNs = "http://schemas.android.com/apk/res/android"
        val checkboxes = document.getElementsByTagName("CheckBoxPreference")
        val matches = (0 until checkboxes.length)
            .map { checkboxes.item(it) as Element }
            .filter { it.getAttributeNS(androidNs, "key") == key }

        assertEquals(1, matches.size)
        val pref = matches.single()
        assertEquals("false", pref.getAttributeNS(androidNs, "defaultValue"))
        assertEquals("@string/title_show_stylus_mode_in_menu", pref.getAttributeNS(androidNs, "title"))
        assertEquals("@string/summary_show_stylus_mode_in_menu", pref.getAttributeNS(androidNs, "summary"))
        val parentCategory = pref.parentNode as Element
        assertEquals("PreferenceCategory", parentCategory.tagName)
        assertEquals("category_settings_input_touch", parentCategory.getAttributeNS(androidNs, "key"))
    }
}
