package com.limelight.binding.input.touchpad

import com.limelight.nvstream.jni.MoonBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ScreenNativeTouchpadHandlerTest {
    private val padWidth = 145.toShort()
    private val padHeight = 47.toShort()
    private val wideSecondX = 0.1f + 120f / 145f

    private data class SentFrame(
        val contacts: List<Contact>,
        val widthMm: Short,
        val heightMm: Short,
        val buttonState: Byte
    )

    private data class CompactorEdgeCase(
        val name: String,
        val anchor: Contact,
        val follower: Contact,
        val boundaryX: Float,
        val boundaryY: Float,
        val boundaryOutputX: Float,
        val boundaryOutputY: Float,
        val reverseX: Float,
        val reverseY: Float,
        val expectedReverseX: Float,
        val expectedReverseY: Float
    )

    private class RecordingTransport(
        var sendResult: Boolean = true,
        var cancelResult: Boolean = true
    ) : ScreenTouchpadTransport {
        val frames = mutableListOf<SentFrame>()
        var cancelAllCalls = 0

        override fun sendFrame(
            contacts: List<Contact>,
            widthMm: Short,
            heightMm: Short,
            buttonState: Byte
        ): Boolean {
            frames.add(SentFrame(contacts.toList(), widthMm, heightMm, buttonState))
            return sendResult
        }

        override fun cancelAll(): Boolean {
            cancelAllCalls++
            return cancelResult
        }
    }

    // ---- Physical size conversion ----

    @Test
    fun physicalSizeUsesRealDpiForLandscapePhone() {
        val (width, height) = ScreenNativeTouchpadHandler.computePhysicalSizeMm(
            2177, 708, 386f, 380f
        )
        assertEquals(143, width.toInt())
        assertEquals(47, height.toInt())

        val topLevel = computePhysicalSizeMm(2177, 708, 386f, 380f)
        assertEquals(width, topLevel.first)
        assertEquals(height, topLevel.second)
    }

    @Test
    fun physicalSizeFallsBackForInvalidInputs() {
        val invalidInputs = listOf(
            Triple(0, 708, 386f to 380f),
            Triple(2177, 0, 386f to 380f),
            Triple(-10, 708, 386f to 380f),
            Triple(2177, 708, 0f to 380f),
            Triple(2177, 708, 386f to -1f),
            Triple(2177, 708, Float.NaN to 380f),
            Triple(2177, 708, 386f to Float.POSITIVE_INFINITY),
            Triple(2177, 708, Float.NEGATIVE_INFINITY to 380f)
        )
        for ((widthPx, heightPx, dpi) in invalidInputs) {
            val (width, height) = ScreenNativeTouchpadHandler.computePhysicalSizeMm(
                widthPx, heightPx, dpi.first, dpi.second
            )
            assertEquals("width fallback for $widthPx x $heightPx @ $dpi", 120, width.toInt())
            assertEquals("height fallback for $widthPx x $heightPx @ $dpi", 70, height.toInt())
        }
    }

    @Test
    fun physicalSizeClampsOversizeWhileKeepingAspectRatio() {
        val (width, height) = ScreenNativeTouchpadHandler.computePhysicalSizeMm(
            4000, 2000, 200f, 200f
        )
        // 508 x 254 mm raw -> scaled by 200 / 508 without stretching either axis.
        assertEquals(200, width.toInt())
        assertEquals(100, height.toInt())
        assertClose(2f, width.toFloat() / height.toFloat(), 0.05f)
    }

    @Test
    fun physicalSizeClampsUndersizeWhileKeepingAspectRatio() {
        val (width, height) = ScreenNativeTouchpadHandler.computePhysicalSizeMm(
            200, 100, 400f, 400f
        )
        // 12.7 x 6.35 mm raw -> scaled up until the smaller axis reaches 40 mm.
        assertEquals(80, width.toInt())
        assertEquals(40, height.toInt())
        assertClose(2f, width.toFloat() / height.toFloat(), 0.05f)
    }

    @Test
    fun physicalSizeAlwaysStaysWithinBoundsForExtremeInput() {
        val (width, height) = ScreenNativeTouchpadHandler.computePhysicalSizeMm(
            10000, 400, 300f, 300f
        )
        assertTrue(width.toInt() in 40..200)
        assertTrue(height.toInt() in 40..200)
        assertEquals(200, width.toInt())
        assertEquals(40, height.toInt())
    }

    // ---- Compactor ----

    @Test
    fun compactorPassesThroughSingleFinger() {
        val compactor = ScreenTouchpadCompactor()
        val down = Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 1, 0.25f, 0.4f, 0.8f)
        val downOutput = compactor.compact(listOf(down), padWidth, padHeight).single()
        assertEquals(MoonBridge.LI_TOUCH_EVENT_DOWN, downOutput.eventType)
        assertEquals(1, downOutput.pointerId)
        assertClose(0.25f, downOutput.x)
        assertClose(0.4f, downOutput.y)
        assertClose(0.8f, downOutput.pressure)

        val move = Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 1, 0.5f, 0.6f, 0.8f)
        val moveOutput = compactor.compact(listOf(move), padWidth, padHeight).single()
        assertClose(0.5f, moveOutput.x)
        assertClose(0.6f, moveOutput.y)
    }

    @Test
    fun compactorPassesThroughContactsWithinTargetDistance() {
        val compactor = ScreenTouchpadCompactor()
        val first = Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 1, 0.30f, 0.5f, 1f)
        compactor.compact(listOf(first), padWidth, padHeight)

        // 0.30 -> 0.50 on 145 mm is 29 mm, below the 36 mm threshold.
        val frame = listOf(
            Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 1, 0.30f, 0.5f, 1f),
            Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 2, 0.50f, 0.5f, 1f)
        )
        val output = compactor.compact(frame, padWidth, padHeight)
        assertClose(0.30f, output[0].x)
        assertClose(0.50f, output[1].x)

        val distanceMm = (output[1].x - output[0].x) * padWidth
        assertTrue(distanceMm <= 36f + 0.001f)
    }

    @Test
    fun compactorCompactsWideTwoThumbContactsToTargetDistance() {
        val compactor = ScreenTouchpadCompactor()
        val output = compactWidePair(compactor)
        assertClose(0.1f, output[0].x)
        val distanceMm = (output[1].x - output[0].x) * padWidth
        assertTrue("distance was $distanceMm mm", distanceMm <= 36.5f)
        assertClose(36f, distanceMm, 0.05f)
        assertTrue(output[1].x > output[0].x)
    }

    @Test
    fun compactorKeepsOneToOneTranslationWhenBothThumbsSlide() {
        val compactor = ScreenTouchpadCompactor()
        val initial = compactWidePair(compactor)
        val shift = 0.05f
        val moved = compactor.compact(
            listOf(
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 1, 0.1f + shift, 0.5f, 1f),
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 2, wideSecondX + shift, 0.5f, 1f)
            ),
            padWidth,
            padHeight
        )
        assertClose(shift, moved[0].x - initial[0].x, 0.0005f)
        assertClose(shift, moved[1].x - initial[1].x, 0.0005f)
        val distanceMm = (moved[1].x - moved[0].x) * padWidth
        assertTrue(distanceMm <= 36.5f)
    }

    @Test
    fun compactorLiftingSecondaryLeavesAnchorUntouched() {
        val compactor = ScreenTouchpadCompactor()
        val initial = compactWidePair(compactor)
        val liftSecondary = compactor.compact(
            listOf(
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 1, 0.1f, 0.5f, 1f),
                Contact(MoonBridge.LI_TOUCH_EVENT_UP, 2, wideSecondX, 0.5f, 1f)
            ),
            padWidth,
            padHeight
        )
        assertClose(0.1f, liftSecondary[0].x)
        assertClose(initial[1].x, liftSecondary[1].x)

        val anchorMove = compactor.compact(
            listOf(Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 1, 0.2f, 0.5f, 1f)),
            padWidth,
            padHeight
        )
        assertClose(0.2f, anchorMove.single().x)
    }

    @Test
    fun compactorPromotesAnchorWithoutJumpAndRetainsOffset() {
        val compactor = ScreenTouchpadCompactor()
        val initial = compactWidePair(compactor)
        val liftAnchor = compactor.compact(
            listOf(
                Contact(MoonBridge.LI_TOUCH_EVENT_UP, 1, 0.1f, 0.5f, 1f),
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 2, wideSecondX, 0.5f, 1f)
            ),
            padWidth,
            padHeight
        )
        val survivor = liftAnchor[1]
        assertClose(initial[1].x, survivor.x)

        val shift = 0.05f
        val next = compactor.compact(
            listOf(
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 2, wideSecondX + shift, 0.5f, 1f)
            ),
            padWidth,
            padHeight
        ).single()
        assertClose(shift, next.x - survivor.x, 0.0005f)
    }

    @Test
    fun compactorResetsAfterAllContactsLift() {
        val compactor = ScreenTouchpadCompactor()
        compactWidePair(compactor)

        compactor.compact(
            listOf(
                Contact(MoonBridge.LI_TOUCH_EVENT_UP, 1, 0.1f, 0.5f, 1f),
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 2, wideSecondX, 0.5f, 1f)
            ),
            padWidth,
            padHeight
        )
        compactor.compact(
            listOf(Contact(MoonBridge.LI_TOUCH_EVENT_UP, 2, wideSecondX, 0.5f, 1f)),
            padWidth,
            padHeight
        )

        // A fresh pair starts clean: the first new finger becomes the anchor again.
        val first = compactor.compact(
            listOf(Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 10, 0.5f, 0.5f, 1f)),
            padWidth,
            padHeight
        ).single()
        assertClose(0.5f, first.x)
        val second = compactor.compact(
            listOf(
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 10, 0.5f, 0.5f, 1f),
                Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 11, 0.9f, 0.5f, 1f)
            ),
            padWidth,
            padHeight
        )
        assertClose(0.5f, second[0].x)
        val newDistanceMm = (second[1].x - second[0].x) * padWidth
        assertTrue(newDistanceMm <= 36.5f)
        assertTrue(second[1].x > second[0].x)
    }

    @Test
    fun compactorDisabledLeavesWideContactsUntouched() {
        val compactor = ScreenTouchpadCompactor(compactWideTwoThumb = false)
        val output = compactWidePair(compactor)
        assertClose(0.1f, output[0].x)
        assertClose(wideSecondX, output[1].x)
    }

    @Test
    fun compactorPinchingDoesNotCrossAnchor() {
        val compactor = ScreenTouchpadCompactor()
        compactWidePair(compactor)

        // Both raw fingers pinch inward but keep their physical order (B right of A).
        val pinched = compactor.compact(
            listOf(
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 1, 0.5f, 0.5f, 1f),
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 2, 0.6f, 0.5f, 1f)
            ),
            padWidth,
            padHeight
        )
        assertTrue("secondary must stay right of anchor", pinched[1].x > pinched[0].x)
        val distanceMm = (pinched[1].x - pinched[0].x) * padWidth
        assertTrue(distanceMm <= 36.5f)
    }

    @Test
    fun compactorThreeFingerHandoffWithCoincidentFollowerDoesNotMoveSurvivors() {
        val compactor = ScreenTouchpadCompactor()
        val a = Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 1, 0.5f, 0.5f, 1f)
        val b = Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 2, 0.9f, 0.5f, 1f)
        val c = Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 3, 0.95f, 0.5f, 1f)
        compactor.compact(listOf(a), padWidth, padHeight)
        compactor.compact(listOf(a.copy(eventType = MoonBridge.LI_TOUCH_EVENT_MOVE), b), padWidth, padHeight)
        val compacted = compactor.compact(
            listOf(
                a.copy(eventType = MoonBridge.LI_TOUCH_EVENT_MOVE),
                b.copy(eventType = MoonBridge.LI_TOUCH_EVENT_MOVE),
                c
            ),
            padWidth,
            padHeight
        ).associateBy { it.pointerId }
        val beforeB = compacted.getValue(2)
        val beforeC = compacted.getValue(3)
        assertClose(108.5f / padWidth, beforeB.x)
        assertClose(108.5f / padWidth, beforeC.x)

        val liftA = compactor.compact(
            listOf(
                a.copy(eventType = MoonBridge.LI_TOUCH_EVENT_UP),
                b.copy(eventType = MoonBridge.LI_TOUCH_EVENT_MOVE),
                c.copy(eventType = MoonBridge.LI_TOUCH_EVENT_MOVE)
            ),
            padWidth,
            padHeight
        ).associateBy { it.pointerId }
        assertEquals(beforeB.x, liftA.getValue(2).x, 0f)
        assertEquals(beforeB.y, liftA.getValue(2).y, 0f)
        assertEquals(beforeC.x, liftA.getValue(3).x, 0f)
        assertEquals(beforeC.y, liftA.getValue(3).y, 0f)

        val idle = compactor.compact(
            listOf(
                b.copy(eventType = MoonBridge.LI_TOUCH_EVENT_MOVE),
                c.copy(eventType = MoonBridge.LI_TOUCH_EVENT_MOVE)
            ),
            padWidth,
            padHeight
        ).associateBy { it.pointerId }
        assertEquals(beforeB.x, idle.getValue(2).x, 0f)
        assertEquals(beforeC.x, idle.getValue(3).x, 0f)
    }

    @Test
    fun compactorClampsOutputsToUnitRange() {
        val compactor = ScreenTouchpadCompactor()
        val down = compactor.compact(
            listOf(Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 1, 1.5f, -0.2f, 1f)),
            padWidth,
            padHeight
        ).single()
        assertClose(1f, down.x)
        assertClose(0f, down.y)

        val move = compactor.compact(
            listOf(Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 1, Float.NaN, 2f, 1f)),
            padWidth,
            padHeight
        ).single()
        assertTrue(move.x in 0f..1f)
        assertTrue(move.y in 0f..1f)
    }

    @Test
    fun compactorClampedSurvivorRespondsImmediatelyToReverseDragAtEveryEdge() {
        val cases = listOf(
            CompactorEdgeCase(
                "left",
                Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 1, 0.05f, 0.5f, 1f),
                Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 2, 1.0f, 0.5f, 1f),
                0f, 0.5f,
                0f, 0.5f,
                10f / padWidth.toFloat(), 0.5f,
                10f / padWidth.toFloat(), 0.5f
            ),
            CompactorEdgeCase(
                "top",
                Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 1, 0.5f, 0.05f, 1f),
                Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 2, 0.5f, 1.0f, 1f),
                0.5f, 0f,
                0.5f, 0f,
                0.5f, 5f / padHeight.toFloat(),
                0.5f, 5f / padHeight.toFloat()
            ),
            CompactorEdgeCase(
                "right",
                Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 1, 0.95f, 0.5f, 1f),
                Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 2, 0f, 0.5f, 1f),
                1f, 0.5f,
                1f, 0.5f,
                135f / padWidth.toFloat(), 0.5f,
                135f / padWidth.toFloat(), 0.5f
            ),
            CompactorEdgeCase(
                "bottom",
                Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 1, 0.5f, 0.95f, 1f),
                Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 2, 0.5f, 0f, 1f),
                0.5f, 1f,
                0.5f, 1f,
                0.5f, 42f / padHeight.toFloat(),
                0.5f, 42f / padHeight.toFloat()
            )
        )

        for (case in cases) {
            val compactor = ScreenTouchpadCompactor()
            compactor.compact(listOf(case.anchor), padWidth, padHeight)
            compactor.compact(
                listOf(
                    case.anchor.copy(eventType = MoonBridge.LI_TOUCH_EVENT_MOVE),
                    case.follower
                ),
                padWidth,
                padHeight
            )
            val afterLift = compactor.compact(
                listOf(
                    case.anchor.copy(eventType = MoonBridge.LI_TOUCH_EVENT_UP),
                    case.follower.copy(eventType = MoonBridge.LI_TOUCH_EVENT_MOVE)
                ),
                padWidth,
                padHeight
            )
            val survivor = afterLift[1]

            val clamped = compactor.compact(
                listOf(
                    Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 2, case.boundaryX, case.boundaryY, 1f)
                ),
                padWidth,
                padHeight
            ).single()
            assertClose(case.boundaryOutputX, clamped.x)
            assertClose(case.boundaryOutputY, clamped.y)

            val reversed = compactor.compact(
                listOf(
                    Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 2, case.reverseX, case.reverseY, 1f)
                ),
                padWidth,
                padHeight
            ).single()
            assertClose(case.expectedReverseX, reversed.x)
            assertClose(case.expectedReverseY, reversed.y)
            assertTrue(
                "${case.name}: reverse drag must immediately move away from boundary",
                abs(reversed.x - clamped.x) > 0.01f || abs(reversed.y - clamped.y) > 0.01f
            )
            assertTrue(
                "${case.name}: survivor moved from $survivor to $reversed",
                survivor.x != reversed.x || survivor.y != reversed.y
            )
        }
    }

    // ---- Handler pure frame state machine ----

    @Test
    fun handlerSendsDownMoveUpSequence() {
        val transport = RecordingTransport()
        val handler = ScreenNativeTouchpadHandler()

        assertTrue(
            handler.handleFrame(
                TouchFrameAction.DOWN,
                listOf(TouchSample(7, 0.2f, 0.3f, 0.5f)),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 7
            )
        )
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.MOVE,
                listOf(TouchSample(7, 0.4f, 0.5f, 0.6f)),
                padWidth,
                padHeight,
                transport
            )
        )
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.UP,
                listOf(TouchSample(7, 0.4f, 0.5f, 0.6f)),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 7
            )
        )

        assertEquals(3, transport.frames.size)
        val down = transport.frames[0]
        assertEquals(1, down.contacts.size)
        assertEquals(MoonBridge.LI_TOUCH_EVENT_DOWN, down.contacts[0].eventType)
        assertEquals(7, down.contacts[0].pointerId)
        assertClose(0.2f, down.contacts[0].x)
        assertClose(0.3f, down.contacts[0].y)
        assertClose(0.5f, down.contacts[0].pressure)
        assertEquals(padWidth, down.widthMm)
        assertEquals(padHeight, down.heightMm)

        val move = transport.frames[1].contacts.single()
        assertEquals(MoonBridge.LI_TOUCH_EVENT_MOVE, move.eventType)
        assertEquals(7, move.pointerId)
        assertClose(0.4f, move.x)
        assertClose(0.5f, move.y)
        assertClose(0.6f, move.pressure)

        val up = transport.frames[2].contacts.single()
        assertEquals(MoonBridge.LI_TOUCH_EVENT_UP, up.eventType)
        assertEquals(7, up.pointerId)
        assertClose(0.4f, up.x)
    }

    @Test
    fun handlerSecondDownMarksNewPointerDownAndOthersMove() {
        val transport = RecordingTransport()
        val handler = ScreenNativeTouchpadHandler()
        handler.handleFrame(
            TouchFrameAction.DOWN,
            listOf(TouchSample(0, 0.2f, 0.5f, 1f)),
            padWidth,
            padHeight,
            transport,
            actionPointerId = 0
        )
        transport.frames.clear()

        val buttonState = 0x01.toByte()
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.DOWN,
                listOf(TouchSample(0, 0.2f, 0.5f, 1f), TouchSample(1, 0.4f, 0.5f, 0.8f)),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 1,
                buttonState = buttonState
            )
        )
        val frame = transport.frames.single()
        assertEquals(buttonState, frame.buttonState)
        assertEquals(2, frame.contacts.size)

        val down = frame.contacts[0]
        assertEquals(1, down.pointerId)
        assertEquals(MoonBridge.LI_TOUCH_EVENT_DOWN, down.eventType)
        assertClose(0.4f, down.x)
        assertClose(0.8f, down.pressure)

        val other = frame.contacts[1]
        assertEquals(0, other.pointerId)
        assertEquals(MoonBridge.LI_TOUCH_EVENT_MOVE, other.eventType)
        assertClose(0.2f, other.x)
    }

    @Test
    fun handlerTracksAtMostFivePointersAndNeverRevivesIgnoredSixth() {
        val transport = RecordingTransport()
        val handler = ScreenNativeTouchpadHandler()
        for (id in 0 until 5) {
            assertTrue(
                handler.handleFrame(
                    TouchFrameAction.DOWN,
                    listOf(TouchSample(id, 0.1f + id * 0.05f, 0.5f, 1f)),
                    padWidth,
                    padHeight,
                    transport,
                    actionPointerId = id
                )
            )
        }
        assertEquals(5, transport.frames.size)
        transport.frames.clear()

        val sixSamples = (0..5).map { TouchSample(it, 0.1f + it * 0.05f, 0.5f, 1f) }
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.DOWN,
                sixSamples,
                padWidth,
                padHeight,
                transport,
                actionPointerId = 5
            )
        )
        val sixthDownFrame = transport.frames.single().contacts
        assertEquals(5, sixthDownFrame.size)
        assertTrue(sixthDownFrame.none { it.pointerId == 5 })
        assertTrue(sixthDownFrame.all { it.eventType == MoonBridge.LI_TOUCH_EVENT_MOVE })

        transport.frames.clear()
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.MOVE,
                sixSamples.map { it.copy(x = it.x + 0.01f) },
                padWidth,
                padHeight,
                transport
            )
        )
        val moveFrame = transport.frames.single().contacts
        assertEquals(5, moveFrame.size)
        assertTrue(moveFrame.none { it.pointerId == 5 })

        transport.frames.clear()
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.UP,
                sixSamples,
                padWidth,
                padHeight,
                transport,
                actionPointerId = 5
            )
        )
        val sixthUpFrame = transport.frames.single().contacts
        assertEquals(5, sixthUpFrame.size)
        assertTrue(sixthUpFrame.none { it.pointerId == 5 })
        assertTrue(sixthUpFrame.none { it.eventType == MoonBridge.LI_TOUCH_EVENT_UP })

        transport.frames.clear()
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.UP,
                sixSamples,
                padWidth,
                padHeight,
                transport,
                actionPointerId = 1
            )
        )
        val liftTracked = transport.frames.single().contacts
        assertEquals(5, liftTracked.size)
        assertEquals(1, liftTracked.last().pointerId)
        assertEquals(MoonBridge.LI_TOUCH_EVENT_UP, liftTracked.last().eventType)

        // A slot is free, but MOVE from the previously ignored sixth pointer must not promote it.
        transport.frames.clear()
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.MOVE,
                sixSamples,
                padWidth,
                padHeight,
                transport
            )
        )
        val afterLift = transport.frames.single().contacts
        assertEquals(4, afterLift.size)
        assertEquals(setOf(0, 2, 3, 4), afterLift.map { it.pointerId }.toSet())
    }

    @Test
    fun handlerCancelClearsStateAndCallsTransportCancelAll() {
        val transport = RecordingTransport()
        val handler = ScreenNativeTouchpadHandler()
        handler.handleFrame(
            TouchFrameAction.DOWN,
            listOf(TouchSample(3, 0.3f, 0.3f, 1f)),
            padWidth,
            padHeight,
            transport,
            actionPointerId = 3
        )
        transport.frames.clear()

        assertTrue(
            handler.handleFrame(
                TouchFrameAction.CANCEL,
                emptyList(),
                padWidth,
                padHeight,
                transport
            )
        )
        assertEquals(1, transport.cancelAllCalls)
        assertTrue(transport.frames.isEmpty())
        assertFalse(
            handler.handleFrame(
                TouchFrameAction.MOVE,
                listOf(TouchSample(3, 0.4f, 0.4f, 1f)),
                padWidth,
                padHeight,
                transport
            )
        )
        assertTrue(transport.frames.isEmpty())

        assertTrue(
            handler.handleFrame(
                TouchFrameAction.DOWN,
                listOf(TouchSample(4, 0.4f, 0.4f, 1f)),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 4
            )
        )
        transport.cancelResult = false
        assertFalse(handler.cancelAll(transport))
        assertEquals(2, transport.cancelAllCalls)
        assertFalse(
            handler.handleFrame(
                TouchFrameAction.MOVE,
                listOf(TouchSample(4, 0.4f, 0.4f, 1f)),
                padWidth,
                padHeight,
                transport
            )
        )
    }

    @Test
    fun handlerPropagatesTransportFalseResultAndStillTracksPointers() {
        val transport = RecordingTransport(sendResult = false)
        val handler = ScreenNativeTouchpadHandler()

        assertFalse(
            handler.handleFrame(
                TouchFrameAction.DOWN,
                listOf(TouchSample(2, 0.3f, 0.4f, 1f)),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 2
            )
        )
        assertFalse(
            handler.handleFrame(
                TouchFrameAction.MOVE,
                listOf(TouchSample(2, 0.35f, 0.45f, 1f)),
                padWidth,
                padHeight,
                transport
            )
        )
        assertEquals(2, transport.frames.size)
        assertEquals(1, transport.frames[0].contacts.size)
        assertEquals(1, transport.frames[1].contacts.size)

        transport.cancelResult = false
        assertFalse(handler.cancelAll(transport))
        assertFalse(
            handler.handleFrame(
                TouchFrameAction.MOVE,
                listOf(TouchSample(2, 0.4f, 0.5f, 1f)),
                padWidth,
                padHeight,
                transport
            )
        )
        assertEquals(2, transport.frames.size)
    }

    @Test
    fun handlerUpWithCanceledFlagSendsCancelEvent() {
        val transport = RecordingTransport()
        val handler = ScreenNativeTouchpadHandler()
        handler.handleFrame(
            TouchFrameAction.DOWN,
            listOf(TouchSample(5, 0.3f, 0.3f, 1f)),
            padWidth,
            padHeight,
            transport,
            actionPointerId = 5
        )
        transport.frames.clear()

        assertTrue(
            handler.handleFrame(
                TouchFrameAction.UP,
                listOf(TouchSample(5, 0.3f, 0.3f, 1f)),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 5,
                canceled = true
            )
        )
        val contact = transport.frames.single().contacts.single()
        assertEquals(MoonBridge.LI_TOUCH_EVENT_CANCEL, contact.eventType)
        assertEquals(5, contact.pointerId)
    }

    @Test
    fun handlerResetClearsTrackedPointers() {
        val transport = RecordingTransport()
        val handler = ScreenNativeTouchpadHandler()
        handler.handleFrame(
            TouchFrameAction.DOWN,
            listOf(TouchSample(1, 0.3f, 0.3f, 1f)),
            padWidth,
            padHeight,
            transport,
            actionPointerId = 1
        )
        transport.frames.clear()

        handler.reset()
        assertFalse(
            handler.handleFrame(
                TouchFrameAction.MOVE,
                listOf(TouchSample(1, 0.4f, 0.4f, 1f)),
                padWidth,
                padHeight,
                transport
            )
        )
        assertTrue(transport.frames.isEmpty())
    }

    @Test
    fun handlerUpSendsMoveForOtherTrackedPointerThenRemovesLiftedOne() {
        val transport = RecordingTransport()
        val handler = ScreenNativeTouchpadHandler()
        handler.handleFrame(
            TouchFrameAction.DOWN,
            listOf(TouchSample(0, 0.2f, 0.5f, 1f)),
            padWidth,
            padHeight,
            transport,
            actionPointerId = 0
        )
        handler.handleFrame(
            TouchFrameAction.DOWN,
            listOf(TouchSample(0, 0.2f, 0.5f, 1f), TouchSample(1, 0.4f, 0.5f, 1f)),
            padWidth,
            padHeight,
            transport,
            actionPointerId = 1
        )
        transport.frames.clear()

        assertTrue(
            handler.handleFrame(
                TouchFrameAction.UP,
                listOf(TouchSample(0, 0.2f, 0.5f, 1f), TouchSample(1, 0.4f, 0.5f, 1f)),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 0
            )
        )
        val frame = transport.frames.single().contacts
        assertEquals(2, frame.size)
        assertEquals(MoonBridge.LI_TOUCH_EVENT_MOVE, frame[0].eventType)
        assertEquals(1, frame[0].pointerId)
        assertEquals(MoonBridge.LI_TOUCH_EVENT_UP, frame[1].eventType)
        assertEquals(0, frame[1].pointerId)

        transport.frames.clear()
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.MOVE,
                listOf(TouchSample(0, 0.9f, 0.9f, 1f), TouchSample(1, 0.5f, 0.5f, 1f)),
                padWidth,
                padHeight,
                transport
            )
        )
        val nextFrame = transport.frames.single().contacts
        assertEquals(listOf(1), nextFrame.map { it.pointerId })
    }

    @Test
    fun handlerClampsIncomingNormalizedCoordinatesAndPressure() {
        val transport = RecordingTransport()
        val handler = ScreenNativeTouchpadHandler()
        handler.handleFrame(
            TouchFrameAction.DOWN,
            listOf(TouchSample(0, 2f, -1f, 3f)),
            padWidth,
            padHeight,
            transport,
            actionPointerId = 0
        )
        val contact = transport.frames.single().contacts.single()
        assertClose(1f, contact.x)
        assertClose(0f, contact.y)
        assertClose(1f, contact.pressure)
    }

    @Test
    fun handlerRoutesWideTwoThumbFrameThroughCompactor() {
        val transport = RecordingTransport()
        val handler = ScreenNativeTouchpadHandler()
        handler.handleFrame(
            TouchFrameAction.DOWN,
            listOf(TouchSample(0, 0.1f, 0.5f, 1f)),
            padWidth,
            padHeight,
            transport,
            actionPointerId = 0
        )
        transport.frames.clear()
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.DOWN,
                listOf(TouchSample(0, 0.1f, 0.5f, 1f), TouchSample(1, wideSecondX, 0.5f, 1f)),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 1
            )
        )
        val frame = transport.frames.single().contacts
        assertEquals(2, frame.size)
        val down = frame[0]
        val move = frame[1]
        assertEquals(1, down.pointerId)
        assertEquals(0, move.pointerId)
        val distanceMm = abs(down.x - move.x) * padWidth
        assertTrue("distance was $distanceMm mm", distanceMm <= 36.5f)
    }

    @Test
    fun handlerThreeFingerHandoffKeepsSurvivorsFixedAndTranslatesOneToOne() {
        val transport = RecordingTransport()
        val handler = ScreenNativeTouchpadHandler()
        val a = TouchSample(1, 0.5f, 0.5f, 1f)
        val b = TouchSample(2, 0.1f, 0.5f, 1f)
        val c = TouchSample(3, 0.9f, 0.5f, 1f)
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.DOWN,
                listOf(a),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 1
            )
        )
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.DOWN,
                listOf(a, b),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 2
            )
        )
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.DOWN,
                listOf(a, b, c),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 3
            )
        )
        val beforeLift = transport.frames.last().contacts.associateBy { it.pointerId }
        val beforeB = beforeLift.getValue(2)
        val beforeC = beforeLift.getValue(3)
        assertClose(72f, abs(beforeC.x - beforeB.x) * padWidth, 0.5f)
        transport.frames.clear()

        assertTrue(
            handler.handleFrame(
                TouchFrameAction.UP,
                listOf(a, b, c),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 1
            )
        )
        val liftFrame = transport.frames.single().contacts.associateBy { it.pointerId }
        assertEquals(MoonBridge.LI_TOUCH_EVENT_UP, liftFrame.getValue(1).eventType)
        assertClose(beforeB.x, liftFrame.getValue(2).x)
        assertClose(beforeC.x, liftFrame.getValue(3).x)
        transport.frames.clear()

        assertTrue(
            handler.handleFrame(
                TouchFrameAction.MOVE,
                listOf(b, c),
                padWidth,
                padHeight,
                transport
            )
        )
        val idleFrame = transport.frames.single().contacts.associateBy { it.pointerId }
        assertClose(beforeB.x, idleFrame.getValue(2).x)
        assertClose(beforeC.x, idleFrame.getValue(3).x)
        transport.frames.clear()

        val shift = 0.05f
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.MOVE,
                listOf(b.copy(x = b.x + shift), c.copy(x = c.x + shift)),
                padWidth,
                padHeight,
                transport
            )
        )
        val movedFrame = transport.frames.single().contacts.associateBy { it.pointerId }
        assertClose(shift, movedFrame.getValue(2).x - beforeB.x)
        assertClose(shift, movedFrame.getValue(3).x - beforeC.x)
    }

    private fun compactWidePair(compactor: ScreenTouchpadCompactor): List<Contact> {
        val first = compactor.compact(
            listOf(Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 1, 0.1f, 0.5f, 1f)),
            padWidth,
            padHeight
        )
        assertEquals(1, first.size)
        return compactor.compact(
            listOf(
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 1, 0.1f, 0.5f, 1f),
                Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 2, wideSecondX, 0.5f, 1f)
            ),
            padWidth,
            padHeight
        )
    }

    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 0.0005f) {
        assertTrue(
            "expected $expected but was $actual (tolerance $tolerance)",
            abs(expected - actual) <= tolerance
        )
    }
}
