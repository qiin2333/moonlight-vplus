package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownInputOwnersTest {
    private val keyA = CrownInputOwners.Channel(CrownInputOwners.Kind.KEY, 51)
    private val keyB = CrownInputOwners.Channel(CrownInputOwners.Kind.KEY, 52)
    private val mouseLeft = CrownInputOwners.Channel(CrownInputOwners.Kind.MOUSE, 1)
    private val mouseRight = CrownInputOwners.Channel(CrownInputOwners.Kind.MOUSE, 3)
    private val gamepadA = CrownInputOwners.Channel(CrownInputOwners.Kind.GAMEPAD, 4096)
    private val gamepadB = CrownInputOwners.Channel(CrownInputOwners.Kind.GAMEPAD, 8192)
    private val scrollUp = CrownInputOwners.Channel(CrownInputOwners.Kind.SCROLL, 1)
    private val scrollDown = CrownInputOwners.Channel(CrownInputOwners.Kind.SCROLL, -1)

    @Test
    fun interleavedSourcesEmitOnlyOnFirstPressAndLastRelease() {
        val owners = CrownInputOwners()
        val first = Any()
        val second = Any()
        val logical = mutableListOf<Boolean>()

        fun send(owner: Any, channel: CrownInputOwners.Channel, down: Boolean) {
            val changed = if (down) owners.press(owner, channel) else owners.release(owner, channel)
            if (changed) logical.add(down)
        }

        send(first, keyA, true)
        send(second, keyA, true)
        send(first, keyA, true) // Re-entered press from the same source is ignored.
        send(second, keyA, false)
        send(first, keyA, false)
        send(second, keyA, false) // Duplicate/late release is safe.
        assertEquals(listOf(true, false), logical)
        assertFalse(owners.isHeld(keyA))
    }

    @Test
    fun duplicatePressAndReleaseFromOneSourceAreIdempotent() {
        val owners = CrownInputOwners()
        val source = Any()
        assertTrue(owners.press(source, keyA))
        assertFalse(owners.press(source, keyA))
        assertEquals(1, owners.ownersOf(keyA).size)
        assertTrue(owners.release(source, keyA))
        assertFalse(owners.release(source, keyA))
        assertFalse(owners.isHeld(keyA))
    }

    @Test
    fun keyMouseGamepadAndScrollDirectionsStayIndependent() {
        val owners = CrownInputOwners()
        val source = Any()
        assertTrue(owners.press(source, keyA))
        assertTrue(owners.press(source, keyB))
        assertTrue(owners.press(source, mouseLeft))
        assertTrue(owners.press(source, mouseRight))
        assertTrue(owners.press(source, gamepadA))
        assertTrue(owners.press(source, scrollUp))
        assertTrue(owners.press(source, scrollDown))

        assertTrue(owners.release(source, mouseLeft))
        assertTrue(owners.release(source, scrollUp))
        assertTrue(owners.isHeld(keyA))
        assertTrue(owners.isHeld(keyB))
        assertTrue(owners.isHeld(mouseRight))
        assertTrue(owners.isHeld(gamepadA))
        assertTrue(owners.isHeld(scrollDown))
    }

    @Test
    fun gamepadBitsTrackOverlappingMasksByOwner() {
        val owners = CrownInputOwners()
        val combo = Any()
        val single = Any()
        val bit1 = CrownInputOwners.Channel(CrownInputOwners.Kind.GAMEPAD, 1)
        val bit2 = CrownInputOwners.Channel(CrownInputOwners.Kind.GAMEPAD, 2)
        val bit15 = CrownInputOwners.Channel(CrownInputOwners.Kind.GAMEPAD, 32768)

        assertTrue(owners.press(combo, bit1))
        assertTrue(owners.press(combo, bit2))
        assertFalse(owners.press(single, bit1))
        assertTrue(owners.press(single, bit15))
        assertEquals(32768 or 3, owners.activeGamepadMask())

        assertFalse(owners.release(combo, bit1))
        assertTrue(owners.release(combo, bit2))
        assertEquals(32768 or 1, owners.activeGamepadMask())
        assertFalse(owners.press(combo, bit1)) // still owned by single
        assertFalse(owners.release(combo, bit1))

        assertTrue(owners.release(single, bit1))
        assertTrue(owners.release(single, bit15))
        assertEquals(0, owners.activeGamepadMask())
    }

    @Test
    fun clearReleasesEveryChannelAndLateReleaseCannotCancelNewOwner() {
        val owners = CrownInputOwners()
        val oldLeft = Any()
        val oldRight = Any()
        val newSource = Any()

        owners.press(oldLeft, keyA)
        owners.press(oldLeft, mouseLeft)
        owners.press(oldRight, keyA)
        owners.press(oldRight, gamepadA)
        owners.press(oldRight, scrollUp)

        val released = owners.clear()
        assertEquals(setOf(keyA, mouseLeft, gamepadA, scrollUp), released.toSet())
        assertTrue(owners.activeChannels().isEmpty())
        assertTrue(owners.clear().isEmpty())

        assertTrue(owners.press(newSource, keyA))
        assertFalse(owners.release(oldLeft, keyA))
        assertFalse(owners.release(oldRight, keyA))
        assertTrue(owners.isHeld(keyA))
        assertTrue(owners.release(newSource, keyA))
        assertFalse(owners.isHeld(keyA))
    }

    @Test
    fun releaseOwnerOnlyReleasesChannelsThatBecameEmpty() {
        val owners = CrownInputOwners()
        val first = Any()
        val second = Any()
        owners.press(first, keyA)
        owners.press(first, mouseLeft)
        owners.press(second, keyA)

        assertEquals(listOf(mouseLeft), owners.releaseOwner(first))
        assertTrue(owners.isHeld(keyA))
        assertTrue(owners.release(second, keyA))
        assertFalse(owners.isHeld(keyA))
    }

    @Test
    fun reentrantPressDuringDispatchKeepsBothOwners() {
        val harness = ReentrantHarness()
        val first = Any()
        val second = Any()
        var nested = false
        harness.onDown = {
            if (!nested) {
                nested = true
                harness.send(second, keyA, true)
            }
        }

        harness.send(first, keyA, true)
        assertEquals(listOf(keyA to true), harness.events)
        assertTrue(harness.owners.isHeld(keyA))
        assertEquals(2, harness.owners.ownersOf(keyA).size)

        harness.send(first, keyA, false)
        assertTrue(harness.owners.isHeld(keyA))
        assertEquals(listOf(keyA to true), harness.events)
        harness.send(second, keyA, false)
        assertEquals(listOf(keyA to true, keyA to false), harness.events)
    }

    @Test
    fun reentrantClearAndNewPressDuringUpCallbackStayConsistent() {
        val harness = ReentrantHarness()
        val first = Any()
        val second = Any()
        var clearOnce = false
        harness.onDown = {
            if (!clearOnce) {
                clearOnce = true
                harness.clear()
            }
        }

        harness.send(first, keyA, true)
        assertFalse(harness.owners.isHeld(keyA))
        assertEquals(listOf(keyA to true, keyA to false), harness.events)

        var pressOnUp = true
        harness.onDown = null
        harness.onUp = {
            if (pressOnUp) {
                pressOnUp = false
                harness.send(second, keyA, true)
            }
        }
        harness.send(second, keyA, true)
        harness.events.clear()
        harness.send(second, keyA, false)
        assertTrue(harness.owners.isHeld(keyA))
        assertEquals(listOf(keyA to false, keyA to true), harness.events)
        assertFalse(harness.sendResult(first, keyA, false))
        assertTrue(harness.owners.isHeld(keyA))
        assertTrue(harness.sendResult(second, keyA, false))
        assertFalse(harness.owners.isHeld(keyA))
        assertEquals(listOf(keyA to false, keyA to true, keyA to false), harness.events)
    }

    @Test
    fun macroRunsCacheChildHandlersPerRunAndCancelOnlyTheirOwnSource() {
        val harness = ReentrantHarness()
        val childrenA = CrownSourceCache<Any> { Any() }
        val childrenB = CrownSourceCache<Any> { Any() }
        val sameTagA = childrenA.get("k51")
        val sameTagB = childrenB.get("k51")
        assertTrue(childrenA.get("k51") === sameTagA)
        assertFalse(sameTagA === sameTagB)

        fun send(children: CrownSourceCache<Any>, tag: String, down: Boolean): Boolean {
            val channel = when (tag) {
                "k51" -> keyA
                "m1" -> mouseLeft
                else -> scrollUp
            }
            return if (down) harness.owners.press(children.get(tag), channel)
            else harness.owners.release(children.get(tag), channel)
        }

        assertTrue(send(childrenA, "k51", true))
        assertFalse(send(childrenB, "k51", true))
        assertEquals(2, harness.owners.ownersOf(keyA).size)
        assertFalse(send(childrenA, "k51", true)) // repeated step reuses cached source

        assertFalse(send(childrenA, "k51", false))
        assertTrue(harness.owners.isHeld(keyA))
        assertTrue(send(childrenB, "k51", false))
        assertFalse(harness.owners.isHeld(keyA))
    }

    @Test
    fun singleShotExecutorContinuesAfterNormalReleaseButCancelReleasesCachedChild() {
        val harness = ReentrantHarness()
        val children = CrownSourceCache<Any> { Any() }
        var pending: Runnable? = null
        val steps = listOf(
            CrownBindingActions.Step.Input("k51", true),
            CrownBindingActions.Step.Wait(100),
            CrownBindingActions.Step.Input("k51", false)
        )
        val executor = CrownMacroExecutor(
            schedule = { runnable, _ -> pending = runnable },
            remove = { runnable -> if (pending === runnable) pending = null },
            send = { tag, down ->
                val channel = if (tag == "k51") keyA else scrollUp
                val owner = children.get(tag)
                val changed = if (down) harness.owners.press(owner, channel) else harness.owners.release(owner, channel)
                if (changed) harness.events.add(channel to down)
            }
        )
        assertTrue(executor.start(steps))
        // Normal release of a non-repeat macro does not cancel its remaining steps.
        assertTrue(executor.running)
        assertEquals(listOf(keyA to true), harness.events)
        pending!!.run()
        assertEquals(listOf(keyA to true, keyA to false), harness.events)

        assertTrue(executor.start(steps))
        assertTrue(harness.owners.isHeld(keyA))
        executor.cancel()
        assertFalse(harness.owners.isHeld(keyA))
        assertEquals(
            listOf(keyA to true, keyA to false, keyA to true, keyA to false),
            harness.events
        )
    }

    private class ReentrantHarness {
        val owners = CrownInputOwners()
        val events = mutableListOf<Pair<CrownInputOwners.Channel, Boolean>>()
        var onDown: ((CrownInputOwners.Channel) -> Unit)? = null
        var onUp: ((CrownInputOwners.Channel) -> Unit)? = null

        fun send(owner: Any, channel: CrownInputOwners.Channel, down: Boolean) {
            val changed = if (down) owners.press(owner, channel) else owners.release(owner, channel)
            if (!changed) return
            events.add(channel to down)
            if (down) onDown?.invoke(channel) else onUp?.invoke(channel)
        }

        fun sendResult(owner: Any, channel: CrownInputOwners.Channel, down: Boolean): Boolean {
            val before = events.size
            send(owner, channel, down)
            return events.size != before
        }

        fun clear() {
            val active = owners.clear()
            active.forEach { events.add(it to false) }
        }
    }
}
