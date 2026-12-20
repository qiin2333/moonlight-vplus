package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.R
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.preferences.CrownEditorActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real editor preview regression for input sources, sliding, cancellation and cleanup. */
@RunWith(AndroidJUnit4::class)
class CrownInputDeviceTest {
    private data class Binding(val id: Long, val tag: String, val label: String, val toggle: Boolean = false,
                               val template: ContentValues? = null, val trackpad: Boolean = false)

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun withEditor(specs: List<Binding>, test: (ElementController, Map<Long, Element>) -> Unit) {
        val context = instrumentation.targetContext
        val profileId = -System.currentTimeMillis()
        SuperConfigDatabaseHelper(context).use { db ->
            try {
                db.insertConfig(ContentValues().apply {
                    put("config_id", profileId)
                    put("config_name", "Input device regression")
                })
                specs.forEachIndexed { index, spec ->
                    val ratio = (index + 1f) / (specs.size + 1f)
                    val centralX = (1280f * ratio).toInt()
                    val extras = """{"refW":1280,"refH":720,"anchorX":$ratio,"anchorY":0.5,"relW":0.13,"relH":0.13}"""
                    val attributes = spec.template ?: if (spec.toggle) DigitalSwitchButton.getInitialInfo() else DigitalCommonButton.getInitialInfo()
                    db.insertElement(attributes.apply {
                        put("config_id", profileId)
                        put("element_id", spec.id)
                        put(Element.COLUMN_STRING_ELEMENT_VALUE, spec.tag)
                        put(Element.COLUMN_STRING_ELEMENT_TEXT, spec.label)
                        put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, centralX)
                        put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 360)
                        put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, if (spec.trackpad) {
                            org.json.JSONObject(extras).put("isTrackpadMode", true).toString()
                        } else extras)
                    })
                }
                ActivityScenario.launch<CrownEditorActivity>(
                    CrownEditorActivity.createIntent(context, profileId)
                ).use { scenario ->
                    instrumentation.waitForIdleSync()
                    scenario.onActivity { activity ->
                        val loaded = elements(activity)
                        assertEquals("Only the isolated test elements should load",
                            specs.map { it.id }.toSet(), loaded.map { it.elementId }.toSet())
                        val byId = loaded.associateBy { it.elementId!! }
                        val ctrl = controller(loaded.first())
                        ctrl.enterPlaytest()
                        try {
                            assertTrue("Editor must be in preview/playtest mode", ctrl.isPlaytestMode())
                            assertEquals(ElementController.Mode.Normal, ctrl.getMode())
                            specs.forEach { spec ->
                                val key = byId.getValue(spec.id)
                                assertTrue("Key ${spec.id} must be visible in preview", key.isShown)
                                assertTrue("Key ${spec.id} must be laid out", key.width > 0 && key.height > 0)
                            }
                            test(ctrl, byId)
                        } finally {
                            ctrl.cancelActiveInput()
                            ctrl.exitPlaytest()
                        }
                    }
                }
            } finally {
                db.deleteConfig(profileId)
            }
        }
    }

    private fun elements(activity: CrownEditorActivity): List<Element> =
        activity.findViewById<FrameLayout>(R.id.layer_2_element).children.filterIsInstance<Element>().toList()

    private fun controller(element: Element): ElementController =
        Element::class.java.getDeclaredField("elementController").apply { isAccessible = true }
            .get(element) as ElementController

    private fun actionRouter(controller: ElementController): Any {
        val field = ElementController::class.java.declaredFields.firstOrNull {
            it.name == "actionRouter" || it.name == "actionRouter\$delegate"
        } ?: throw AssertionError("actionRouter field not found")
        field.isAccessible = true
        val raw = field.get(controller) ?: throw AssertionError("actionRouter is null")
        val router = if (raw is Lazy<*>) raw.value else raw
        return router ?: throw AssertionError("actionRouter delegate is not initialized")
    }

    @Suppress("UNCHECKED_CAST")
    private fun activeKeys(controller: ElementController): Set<Short> {
        val router = actionRouter(controller)
        val field = router.javaClass.getDeclaredField("activeKeys").apply { isAccessible = true }
        return (field.get(router) as Set<Short>).toSet()
    }

    @Suppress("UNCHECKED_CAST")
    private fun macroExecutors(controller: ElementController): Set<Any> {
        val router = actionRouter(controller)
        val field = router.javaClass.getDeclaredField("macroExecutors").apply { isAccessible = true }
        return (field.get(router) as Set<Any>).toSet()
    }

    private fun keySet(vararg codes: Int): Set<Short> = codes.map { it.toShort() }.toSet()

    private fun touch(view: View, action: Int, downTime: Long, eventTime: Long, x: Float, y: Float) {
        val event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        try {
            assertTrue("Element must consume touch action $action", view.onTouchEvent(event))
        } finally {
            event.recycle()
        }
    }

    private fun touchCenter(view: View, action: Int, downTime: Long, eventTime: Long = downTime) {
        touch(view, action, downTime, eventTime, view.width / 2f, view.height / 2f)
    }

    private fun localXTo(receiver: View, target: View): Float {
        assertEquals("Elements must share their parent canvas", receiver.parent, target.parent)
        return target.x + target.width / 2f - receiver.x
    }

    private fun localYTo(receiver: View, target: View): Float {
        assertEquals("Elements must share their parent canvas", receiver.parent, target.parent)
        return target.y + target.height / 2f - receiver.y
    }

    @Test
    fun ordinaryKeySlideAToBAndBackKeepsOnlyTheOriginalTouch() = withEditor(listOf(
        Binding(1L, "k29", "A"),
        Binding(2L, "k51", "B")
    )) { ctrl, keys ->
        val a = keys.getValue(1L)
        val b = keys.getValue(2L)
        val downTime = SystemClock.uptimeMillis()

        touchCenter(a, MotionEvent.ACTION_DOWN, downTime, downTime)
        assertEquals(keySet(29), activeKeys(ctrl))
        assertTrue("A is directly pressed", a.isPressed)
        assertFalse("B is not pressed yet", b.isPressed)

        touch(a, MotionEvent.ACTION_MOVE, downTime, downTime + 16L, localXTo(a, b), localYTo(a, b))
        assertEquals("Sliding into B stacks B on top of the directly held A", keySet(29, 51), activeKeys(ctrl))
        assertTrue("Original touch keeps A held while sliding", a.isPressed)
        assertTrue("Slide-in press activates B", b.isPressed)

        touchCenter(a, MotionEvent.ACTION_MOVE, downTime, downTime + 32L)
        assertEquals("Moving back to A releases B's slide-in source", keySet(29), activeKeys(ctrl))
        assertTrue("A remains directly held", a.isPressed)
        assertFalse("B slide-in press is cleared", b.isPressed)

        touchCenter(a, MotionEvent.ACTION_UP, downTime, downTime + 48L)
        assertTrue("Releasing A clears the final key", activeKeys(ctrl).isEmpty())
        assertFalse("A is released", a.isPressed)
        assertFalse("B stays unpressed", b.isPressed)
    }

    @Test
    fun androidWindowSplitsPointersAndKeepsIndependentSlideOwnership() = withEditor(listOf(
        Binding(1L, "k29", "A"), Binding(2L, "k51", "B")
    )) { ctrl, keys ->
        val a = keys.getValue(1L)
        val b = keys.getValue(2L)
        val root = a.rootView
        val time = SystemClock.uptimeMillis()
        var frame = 0L
        fun dispatch(action: Int, vararg points: Pair<Int, View>) {
            val props = Array(points.size) { i -> MotionEvent.PointerProperties().apply {
                id = points[i].first
                toolType = MotionEvent.TOOL_TYPE_FINGER
            } }
            val coords = Array(points.size) { i -> MotionEvent.PointerCoords().apply {
                val target = points[i].second
                val origin = IntArray(2).also { target.getLocationInWindow(it) }
                x = origin[0] + target.width / 2f
                y = origin[1] + target.height / 2f
                pressure = 1f
                size = 1f
            } }
            val event = MotionEvent.obtain(time, time + frame++, action, points.size, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue(root.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        dispatch(MotionEvent.ACTION_DOWN, 0 to a)
        assertEquals(keySet(29), activeKeys(ctrl))
        dispatch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0 to a, 1 to b)
        assertEquals(keySet(29, 51), activeKeys(ctrl))
        dispatch(MotionEvent.ACTION_MOVE, 0 to b, 1 to b)
        dispatch(MotionEvent.ACTION_POINTER_UP, 0 to b, 1 to b)
        assertEquals(keySet(51), activeKeys(ctrl))
        assertTrue(b.isPressed)
        dispatch(MotionEvent.ACTION_UP, 1 to b)
        assertTrue(activeKeys(ctrl).isEmpty())
        assertFalse(a.isPressed || b.isPressed)
    }

    @Test
    fun twoFingersOnAAndBReleaseIndependently() = withEditor(listOf(
        Binding(1L, "k29", "A"),
        Binding(2L, "k51", "B")
    )) { ctrl, keys ->
        val a = keys.getValue(1L)
        val b = keys.getValue(2L)
        val aDown = SystemClock.uptimeMillis()
        val bDown = aDown + 1L

        touchCenter(a, MotionEvent.ACTION_DOWN, aDown, aDown)
        assertEquals(keySet(29), activeKeys(ctrl))
        assertTrue(a.isPressed)

        touchCenter(b, MotionEvent.ACTION_DOWN, bDown, bDown)
        assertEquals("Both fingers are tracked at once", keySet(29, 51), activeKeys(ctrl))
        assertTrue(a.isPressed)
        assertTrue(b.isPressed)

        touchCenter(a, MotionEvent.ACTION_UP, aDown, aDown + 16L)
        assertEquals("Lifting A must not release B's finger", keySet(51), activeKeys(ctrl))
        assertFalse(a.isPressed)
        assertTrue(b.isPressed)

        touchCenter(b, MotionEvent.ACTION_UP, bDown, bDown + 16L)
        assertTrue(activeKeys(ctrl).isEmpty())
        assertFalse(b.isPressed)
    }

    @Test
    fun sameKeyFromMultipleSourcesStaysActiveUntilLastRelease() = withEditor(listOf(
        Binding(1L, "k29", "A"),
        Binding(2L, "k29", "B")
    )) { ctrl, keys ->
        val a = keys.getValue(1L)
        val b = keys.getValue(2L)
        val aDown = SystemClock.uptimeMillis()
        val bDown = aDown + 1L

        touchCenter(a, MotionEvent.ACTION_DOWN, aDown, aDown)
        assertEquals(keySet(29), activeKeys(ctrl))

        touchCenter(b, MotionEvent.ACTION_DOWN, bDown, bDown)
        assertEquals("Two elements bound to the same key share one logical press", keySet(29), activeKeys(ctrl))

        touchCenter(a, MotionEvent.ACTION_UP, aDown, aDown + 16L)
        assertEquals("B still owns the shared key after A releases", keySet(29), activeKeys(ctrl))

        touchCenter(a, MotionEvent.ACTION_UP, aDown, aDown + 24L)
        assertEquals("Duplicate release from A is a safe no-op", keySet(29), activeKeys(ctrl))

        touchCenter(b, MotionEvent.ACTION_UP, bDown, bDown + 16L)
        assertTrue("Last owner release emits the logical up", activeKeys(ctrl).isEmpty())

        touchCenter(b, MotionEvent.ACTION_UP, bDown, bDown + 24L)
        assertTrue("Duplicate final release is safe", activeKeys(ctrl).isEmpty())
    }

    @Test
    fun macroCancelOnlyCancelsItsOwnTouchAndNormalReleaseContinues() = withEditor(listOf(
        Binding(1L, CrownBindingActions.encodeMacro(listOf(
            CrownBindingActions.Step.Input("k45", true),
            CrownBindingActions.Step.Wait(2000),
            CrownBindingActions.Step.Input("k45", false)
        )), "Macro A"),
        Binding(2L, CrownBindingActions.encodeMacro(listOf(
            CrownBindingActions.Step.Input("k46", true),
            CrownBindingActions.Step.Wait(2000),
            CrownBindingActions.Step.Input("k46", false)
        )), "Macro B")
    )) { ctrl, keys ->
        val a = keys.getValue(1L)
        val b = keys.getValue(2L)
        val aDown = SystemClock.uptimeMillis()
        val bDown = aDown + 1L

        touchCenter(a, MotionEvent.ACTION_DOWN, aDown, aDown)
        assertEquals(keySet(45), activeKeys(ctrl))
        assertEquals(1, macroExecutors(ctrl).size)

        touchCenter(b, MotionEvent.ACTION_DOWN, bDown, bDown)
        assertEquals(keySet(45, 46), activeKeys(ctrl))
        assertEquals(2, macroExecutors(ctrl).size)

        touchCenter(b, MotionEvent.ACTION_CANCEL, bDown, bDown + 16L)
        assertEquals("Cancelling B releases only B's macro key", keySet(45), activeKeys(ctrl))
        assertEquals("A's macro executor keeps running", 1, macroExecutors(ctrl).size)

        touchCenter(a, MotionEvent.ACTION_UP, aDown, aDown + 16L)
        assertEquals("Normal release keeps the single-run macro running", keySet(45), activeKeys(ctrl))
        assertEquals("Normal release does not cancel the macro executor", 1, macroExecutors(ctrl).size)

        ctrl.cancelActiveInput()
        assertTrue("Global cleanup cancels the remaining macro", macroExecutors(ctrl).isEmpty())
        assertTrue("Global cleanup releases the remaining macro key", activeKeys(ctrl).isEmpty())
    }

    @Test
    fun heldMacroEndsWithItsButtonOrSecondSwitchTap() = withEditor(listOf(
        Binding(1L, CrownBindingActions.encodeMacro(listOf(
            CrownBindingActions.Step.Input("k59", true), CrownBindingActions.Step.Input("k51", true)
        ), hold = true), "Run"),
        Binding(2L, CrownBindingActions.encodeMacro(listOf(CrownBindingActions.Step.Input("k59", true)),
            hold = true), "Toggle Shift", toggle = true)
    )) { ctrl, keys ->
        val time = SystemClock.uptimeMillis()
        fun tapSwitch(offset: Long) {
            touchCenter(keys.getValue(2L), MotionEvent.ACTION_DOWN, time + offset)
            touchCenter(keys.getValue(2L), MotionEvent.ACTION_UP, time + offset, time + offset + 10)
        }
        tapSwitch(0)
        assertEquals(keySet(59), activeKeys(ctrl))
        touchCenter(keys.getValue(1L), MotionEvent.ACTION_DOWN, time + 20)
        assertEquals(keySet(59, 51), activeKeys(ctrl))
        assertEquals(2, macroExecutors(ctrl).size)
        touchCenter(keys.getValue(1L), MotionEvent.ACTION_UP, time + 20, time + 30)
        assertEquals(keySet(59), activeKeys(ctrl))
        tapSwitch(40)
        assertTrue(activeKeys(ctrl).isEmpty())
        assertTrue(macroExecutors(ctrl).isEmpty())
        tapSwitch(60)
        ctrl.cancelActiveInput()
        assertTrue(activeKeys(ctrl).isEmpty())
        tapSwitch(80)
        assertEquals("Switch is synchronized after cleanup", keySet(59), activeKeys(ctrl))
    }

    @Test
    fun cancelledGroupDoesNotToggleAndAnalogSticksForgetPreviousTouch() = withEditor(listOf(
        Binding(1L, "2", "Group", template = GroupButton.getInitialInfo()),
        Binding(2L, "k29", "Child"),
        Binding(3L, "LS", "Left", template = AnalogStick.getInitialInfo().apply {
            put(Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE, "k59")
        }),
        Binding(4L, "RS", "Right", template = InvisibleAnalogStick.getInitialInfo().apply {
            put(Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE, "k60")
        }),
        Binding(5L, "null", "Digital", template = InvisibleDigitalStick.getInitialInfo())
    )) { ctrl, views ->
        val time = SystemClock.uptimeMillis()
        val group = views.getValue(1L)
        val child = views.getValue(2L)
        touchCenter(group, MotionEvent.ACTION_DOWN, time)
        touchCenter(group, MotionEvent.ACTION_CANCEL, time, time + 1)
        assertTrue(child.isShown)
        for (id in listOf(1L, 3L, 4L, 5L)) touchCenter(views.getValue(id), MotionEvent.ACTION_DOWN, time + 2)
        ctrl.cancelActiveInput()
        for (id in listOf(1L, 3L, 4L, 5L)) {
            val view = views.getValue(id)
            assertFalse(view.isPressed)
            touchCenter(view, MotionEvent.ACTION_UP, time + 2, time + 3)
            touchCenter(view, MotionEvent.ACTION_DOWN, time + 4)
            assertTrue("First press after cleanup cannot be a double tap", activeKeys(ctrl).isEmpty())
            touchCenter(view, MotionEvent.ACTION_UP, time + 4, time + 5)
        }
        assertFalse("Only the final completed tap toggles the group", child.isShown)
    }

    @Test
    fun heldWheelAndCombinationReleaseIndependentlyAndPopupSkipsTheEntireChord() {
        val hold = CrownBindingActions.encodeMacro(listOf(CrownBindingActions.Step.Input("k59", true)), hold = true)
        val chord = WheelPadBindings.serialize(List(8) { "k51+$hold" })
        withEditor(listOf(
            Binding(1L, chord, "", template = WheelPad.getInitialInfo()),
            Binding(2L, chord, "Popup", template = WheelPad.getInitialInfo()),
            Binding(3L, hold, "Combo", template = DigitalCombineButton.getInitialInfo().apply {
                put(Element.COLUMN_STRING_ELEMENT_UP_VALUE, "k45")
            })
        )) { ctrl, views ->
            val time = SystemClock.uptimeMillis()
            val wheel = views.getValue(1L)
            val popup = views.getValue(2L)
            val combo = views.getValue(3L)
            touchCenter(combo, MotionEvent.ACTION_DOWN, time)
            assertEquals(keySet(59, 45), activeKeys(ctrl))
            touch(wheel, MotionEvent.ACTION_DOWN, time, time + 1, wheel.width * 0.8f, wheel.height / 2f)
            assertEquals(keySet(59, 45, 51), activeKeys(ctrl))
            assertEquals(2, macroExecutors(ctrl).size)
            touchCenter(wheel, MotionEvent.ACTION_MOVE, time, time + 2)
            assertEquals(keySet(59, 45), activeKeys(ctrl))
            assertEquals(1, macroExecutors(ctrl).size)
            touchCenter(wheel, MotionEvent.ACTION_UP, time, time + 3)
            touchCenter(combo, MotionEvent.ACTION_CANCEL, time, time + 4)
            assertTrue(activeKeys(ctrl).isEmpty())
            assertTrue(macroExecutors(ctrl).isEmpty())
            touchCenter(popup, MotionEvent.ACTION_DOWN, time + 5)
            touch(popup, MotionEvent.ACTION_MOVE, time + 5, time + 6, popup.width * 1.2f, popup.height / 2f)
            touch(popup, MotionEvent.ACTION_UP, time + 5, time + 7, popup.width * 1.2f, popup.height / 2f)
            assertTrue(activeKeys(ctrl).isEmpty())
            assertTrue(macroExecutors(ctrl).isEmpty())
        }
    }

    @Test
    fun delayedTrackpadMacroCancelsWithItsOwnTouchOnly() {
        val macro = CrownBindingActions.encodeMacro(listOf(CrownBindingActions.Step.Input("k59", true),
            CrownBindingActions.Step.Wait(5000), CrownBindingActions.Step.Input("k59", false)))
        withEditor(listOf(
            Binding(1L, macro, "Pad", template = DigitalMovableButton.getInitialInfo(), trackpad = true),
            Binding(2L, macro, "Key")
        )) { ctrl, views ->
            val time = SystemClock.uptimeMillis()
            val pad = views.getValue(1L) as DigitalMovableButton
            val key = views.getValue(2L)
            touchCenter(key, MotionEvent.ACTION_DOWN, time)
            touchCenter(pad, MotionEvent.ACTION_DOWN, time + 1)
            // Run the actual delayed callback outside the DOWN dispatch stack.
            val timer = DigitalMovableButton::class.java.getDeclaredField("dragTimerRunnable")
                .apply { isAccessible = true }.get(pad) as Runnable
            timer.run()
            assertTrue(pad.isPressed)
            assertEquals(2, macroExecutors(ctrl).size)
            touchCenter(pad, MotionEvent.ACTION_CANCEL, time + 1, time + 320)
            assertEquals(1, macroExecutors(ctrl).size)
            assertEquals(keySet(59), activeKeys(ctrl))
            touchCenter(key, MotionEvent.ACTION_CANCEL, time, time + 321)
            assertTrue(macroExecutors(ctrl).isEmpty())
            assertTrue(activeKeys(ctrl).isEmpty())
        }
    }

    @Test
    fun groupLongPressIsCancelledOnTouchCancellationAndPreviewExit() = withEditor(listOf(
        Binding(1L, "-1", "Group", template = GroupButton.getInitialInfo())
    )) { ctrl, views ->
        val group = views.getValue(1L)
        val callback = GroupButton::class.java.getDeclaredField("longClickRunnable")
            .apply { isAccessible = true }.get(group) as Runnable
        val t = SystemClock.uptimeMillis()
        touchCenter(group, MotionEvent.ACTION_DOWN, t)
        if (android.os.Build.VERSION.SDK_INT >= 29) assertTrue(ctrl.getHandler().hasCallbacks(callback))
        touchCenter(group, MotionEvent.ACTION_CANCEL, t, t + 10)
        assertFalse(group.isPressed)
        if (android.os.Build.VERSION.SDK_INT >= 29) assertFalse(ctrl.getHandler().hasCallbacks(callback))
        touchCenter(group, MotionEvent.ACTION_DOWN, t + 20)
        assertTrue(group.isPressed)
        ctrl.exitPlaytest()
        assertFalse(group.isPressed)
        if (android.os.Build.VERSION.SDK_INT >= 29) assertFalse(ctrl.getHandler().hasCallbacks(callback))
    }

    @Test
    fun doubleTapEnteringEditResetsEveryStickBeforePreviewRestarts() = withEditor(listOf(
        AnalogStick.getInitialInfo(), DigitalStick.getInitialInfo(),
        InvisibleAnalogStick.getInitialInfo(), InvisibleDigitalStick.getInitialInfo()
    ).mapIndexed { index, template ->
        template.put(Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE, "EMS")
        Binding(index + 1L, template.getAsString(Element.COLUMN_STRING_ELEMENT_VALUE) ?: "null", "Stick", template = template)
    }) { ctrl, views ->
        for (stick in views.values) {
            val time = SystemClock.uptimeMillis()
            touchCenter(stick, MotionEvent.ACTION_DOWN, time)
            touchCenter(stick, MotionEvent.ACTION_UP, time, time + 10)
            touchCenter(stick, MotionEvent.ACTION_DOWN, time + 350)
            assertEquals(stick.javaClass.simpleName, ElementController.Mode.Edit, ctrl.getMode())
            assertFalse(stick.isPressed)
            assertTrue(activeKeys(ctrl).isEmpty())
            ctrl.enterPlaytest()
            touchCenter(stick, MotionEvent.ACTION_DOWN, time + 370)
            assertTrue(ctrl.isPlaytestMode())
            touchCenter(stick, MotionEvent.ACTION_CANCEL, time + 370, time + 380)
            assertFalse(stick.isPressed)
        }
    }

    @Test
    fun switchEnteringEditDoesNotRearmItsLongClickTimer() = withEditor(listOf(
        Binding(1L, "EMS", "Edit", toggle = true)
    )) { ctrl, views ->
        val button = views.getValue(1L)
        touchCenter(button, MotionEvent.ACTION_DOWN, SystemClock.uptimeMillis())
        assertEquals(ElementController.Mode.Edit, ctrl.getMode())
        assertFalse(button.isPressed)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val pending = DigitalSwitchButton::class.java.getDeclaredField("longClickRunnable")
                .apply { isAccessible = true }.get(button) as Runnable
            assertFalse(ctrl.getHandler().hasCallbacks(pending))
        }
    }

    @Test
    fun invisibleDigitalStickClearsCancelledTapAndReleasesZeroDeadZone() = withEditor(listOf(
        Binding(1L, "null", "Invisible", template = InvisibleDigitalStick.getInitialInfo().apply {
            put(Element.COLUMN_INT_ELEMENT_SENSE, 0)
        })
    )) { ctrl, views ->
        val stick = views.getValue(1L)
        val time = SystemClock.uptimeMillis()
        touchCenter(stick, MotionEvent.ACTION_DOWN, time)
        touchCenter(stick, MotionEvent.ACTION_CANCEL, time, time + 1)
        touchCenter(stick, MotionEvent.ACTION_DOWN, time + 2)
        assertTrue(activeKeys(ctrl).isEmpty())
        touch(stick, MotionEvent.ACTION_MOVE, time + 2, time + 3, stick.width * 0.85f, stick.height / 2f)
        assertEquals(keySet(32), activeKeys(ctrl))
        touchCenter(stick, MotionEvent.ACTION_UP, time + 2, time + 4)
        assertTrue(activeKeys(ctrl).isEmpty())
    }

    @Test
    fun digitalStickReleasesAtZeroDeadZoneAndCancelDoesNotStartADoubleTap() = withEditor(listOf(
        Binding(1L, "null", "Stick", template = DigitalStick.getInitialInfo().apply {
            put(Element.COLUMN_INT_ELEMENT_SENSE, 0)
        })
    )) { ctrl, views ->
        val stick = views.getValue(1L)
        val time = SystemClock.uptimeMillis()
        touch(stick, MotionEvent.ACTION_DOWN, time, time, stick.width * 0.8f, stick.height / 2f)
        assertEquals(keySet(32), activeKeys(ctrl))
        touchCenter(stick, MotionEvent.ACTION_MOVE, time, time + 1)
        assertTrue(activeKeys(ctrl).isEmpty())
        touchCenter(stick, MotionEvent.ACTION_CANCEL, time, time + 2)
        touchCenter(stick, MotionEvent.ACTION_DOWN, time + 3)
        assertTrue(activeKeys(ctrl).isEmpty())
        touchCenter(stick, MotionEvent.ACTION_UP, time + 3, time + 4)
        touchCenter(stick, MotionEvent.ACTION_DOWN, time + 5)
        assertEquals(keySet(59), activeKeys(ctrl))
        touchCenter(stick, MotionEvent.ACTION_UP, time + 5, time + 6)
        assertTrue(activeKeys(ctrl).isEmpty())
    }

    @Test
    fun enteringEditOnADiagonalStopsRemainingDirections() = withEditor(listOf(
        Binding(1L, "null", "Pad", template = DigitalPad.getInitialInfo().apply {
            put(Element.COLUMN_STRING_ELEMENT_LEFT_VALUE, "EMS")
        }),
        Binding(2L, "null", "Stick", template = DigitalStick.getInitialInfo().apply {
            put(Element.COLUMN_STRING_ELEMENT_LEFT_VALUE, "EMS")
        })
    )) { ctrl, views ->
        for (view in views.values) {
            val time = SystemClock.uptimeMillis()
            touch(view, MotionEvent.ACTION_DOWN, time, time, view.width * 0.24f, view.height * 0.24f)
            assertEquals(ElementController.Mode.Edit, ctrl.getMode())
            assertTrue("No up-direction key after EMS", activeKeys(ctrl).isEmpty())
            assertFalse(view.isPressed)
            ctrl.enterPlaytest()
            touch(view, MotionEvent.ACTION_DOWN, time + 500, time + 500, view.width / 2f, view.height * 0.2f)
            assertEquals(keySet(51), activeKeys(ctrl))
            touchCenter(view, MotionEvent.ACTION_UP, time + 500, time + 501)
            assertTrue(activeKeys(ctrl).isEmpty())
        }
    }

    @Test
    fun staleWheelEventsCannotRestartOrReleaseAHeldMacroAfterCleanup() {
        val hold = CrownBindingActions.encodeMacro(listOf(CrownBindingActions.Step.Input("k59", true)), hold = true)
        withEditor(listOf(Binding(1L, WheelPadBindings.serialize(List(8) { hold }), "",
            template = WheelPad.getInitialInfo()))) { ctrl, views ->
            val wheel = views.getValue(1L)
            val time = SystemClock.uptimeMillis()
            val x = wheel.width * 0.8f
            val y = wheel.height / 2f
            touch(wheel, MotionEvent.ACTION_DOWN, time, time, x, y)
            assertEquals(keySet(59), activeKeys(ctrl))
            ctrl.cancelActiveInput()
            touch(wheel, MotionEvent.ACTION_MOVE, time, time + 1, x, y)
            assertTrue(activeKeys(ctrl).isEmpty())
            assertTrue(macroExecutors(ctrl).isEmpty())
            touch(wheel, MotionEvent.ACTION_DOWN, time + 2, time + 2, x, y)
            touch(wheel, MotionEvent.ACTION_CANCEL, time, time + 1, x, y)
            assertEquals("Old CANCEL cannot end a new gesture", keySet(59), activeKeys(ctrl))
            touch(wheel, MotionEvent.ACTION_UP, time, time + 3, x, y)
            assertEquals(keySet(59), activeKeys(ctrl))
            touch(wheel, MotionEvent.ACTION_CANCEL, time + 4, time + 4, x, y)
            assertTrue("A current parent-generated CANCEL stops the macro", macroExecutors(ctrl).isEmpty())
            assertTrue(activeKeys(ctrl).isEmpty())
        }
    }

    @Test
    fun globalCancelClearsSourcesAndLateUpCannotReleaseANewSource() = withEditor(listOf(
        Binding(1L, "k29", "A"),
        Binding(2L, "k29", "B")
    )) { ctrl, keys ->
        val a = keys.getValue(1L)
        val b = keys.getValue(2L)
        val oldADown = SystemClock.uptimeMillis()
        val oldBDown = oldADown + 1L

        touchCenter(a, MotionEvent.ACTION_DOWN, oldADown, oldADown)
        touchCenter(b, MotionEvent.ACTION_DOWN, oldBDown, oldBDown)
        assertEquals(keySet(29), activeKeys(ctrl))

        ctrl.cancelActiveInput()
        assertTrue("Global cancel clears every active key", activeKeys(ctrl).isEmpty())
        assertTrue("Global cancel clears every macro executor", macroExecutors(ctrl).isEmpty())

        val newBDown = SystemClock.uptimeMillis()
        touchCenter(b, MotionEvent.ACTION_DOWN, newBDown, newBDown)
        assertEquals("A new press is tracked after global cleanup", keySet(29), activeKeys(ctrl))

        touchCenter(a, MotionEvent.ACTION_UP, oldADown, oldADown + 16L)
        assertEquals("A late UP from a cleared source cannot release the later source",
            keySet(29), activeKeys(ctrl))

        touchCenter(b, MotionEvent.ACTION_UP, newBDown, newBDown + 16L)
        assertTrue("Releasing the later source clears the key", activeKeys(ctrl).isEmpty())
    }
}
