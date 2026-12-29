package com.limelight.utils

import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.MotionEvent
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.content.Context
import android.os.SystemClock
import android.widget.FrameLayout
import android.graphics.Insets
import android.view.WindowInsets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SdkSuppress
import com.limelight.Game
import com.limelight.HelpActivity
import com.limelight.R
import com.limelight.binding.input.advance_setting.KeyboardUIController
import com.limelight.nvstream.RemoteTextContext
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.ui.StreamView
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Emulator keyboard plus deterministic injected Insets; not a vendor compatibility matrix. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class RemoteImeAvoidanceTest {
    @get:Rule val rule = ActivityScenarioRule<HelpActivity>(
        Intent(ApplicationProvider.getApplicationContext(), HelpActivity::class.java)
            .setData(Uri.parse("about:blank")),
    )

    private fun context() = RemoteTextContext(
        flags = 0xB3, revision = 1, activationId = 2, inputToken = 3,
        source = 2, cause = 1, anchorX = 800, anchorY = 1000,
        elementLeft = 0, elementTop = 0, elementRight = 1920, elementBottom = 1080,
        caretLeft = 0, caretTop = 0, caretRight = 0, caretBottom = 0,
        captureWidth = 1920, captureHeight = 1080,
    )

    @Test fun imeOffsetBeforeFirstSurfaceChangeIsDeferredAndRestored() {
        rule.scenario.onActivity { activity ->
            val root = FrameLayout(activity)
            val stream = StreamView(activity)
            val cursor = View(activity)
            root.addView(stream, FrameLayout.LayoutParams(800, 400, Gravity.CENTER))
            root.addView(cursor, FrameLayout.LayoutParams(800, 400, Gravity.CENTER))

            val pan = PanZoomHandler(activity, stream, cursor) {}
            pan.setImeOffsetY(-80f)

            root.measure(
                View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, 1000, 600)
            assertEquals(100f, stream.x, 0f)
            assertEquals(100f, stream.y, 0f)

            pan.handleSurfaceChange()

            assertEquals(100f, stream.x, 0f)
            assertEquals(20f, stream.y, 0f)
            assertEquals(stream.x, cursor.x, 0f)
            assertEquals(stream.y, cursor.y, 0f)

            pan.setImeOffsetY(0f)
            assertEquals(100f, stream.y, 0f)
            assertEquals(stream.y, cursor.y, 0f)
        }
    }

    @Test fun firstSurfaceChangePreservesConfiguredStreamPosition() {
        rule.scenario.onActivity { activity ->
            val root = FrameLayout(activity)
            val stream = StreamView(activity)
            val cursor = View(activity)
            root.addView(
                stream,
                FrameLayout.LayoutParams(800, 400, Gravity.TOP or Gravity.END),
            )
            root.addView(
                cursor,
                FrameLayout.LayoutParams(800, 400, Gravity.TOP or Gravity.END),
            )
            root.measure(
                View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, 1000, 600)
            assertEquals(200f, stream.x, 0f)
            assertEquals(0f, stream.y, 0f)

            val pan = PanZoomHandler(activity, stream, cursor) {}
            pan.setImeOffsetY(0f)
            pan.handleSurfaceChange()

            assertEquals(200f, stream.x, 0f)
            assertEquals(0f, stream.y, 0f)
            assertEquals(stream.x, cursor.x, 0f)
            assertEquals(stream.y, cursor.y, 0f)
        }
    }

    @Test fun surfaceChangesAdoptDisplayLayoutUntilUserTransforms() {
        rule.scenario.onActivity { activity ->
            val root = FrameLayout(activity)
            val stream = StreamView(activity)
            val cursor = View(activity)
            val streamParams = FrameLayout.LayoutParams(800, 400, Gravity.TOP or Gravity.END)
            val cursorParams = FrameLayout.LayoutParams(800, 400, Gravity.TOP or Gravity.END)
            root.addView(stream, streamParams)
            root.addView(cursor, cursorParams)
            fun layoutRoot() {
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                )
                root.layout(0, 0, 1000, 600)
            }
            layoutRoot()

            val pan = PanZoomHandler(activity, stream, cursor) {}
            pan.handleSurfaceChange()
            assertEquals(200f, stream.x, 0f)
            assertEquals(0f, stream.y, 0f)

            streamParams.gravity = Gravity.BOTTOM or Gravity.START
            cursorParams.gravity = Gravity.BOTTOM or Gravity.START
            stream.layoutParams = streamParams
            cursor.layoutParams = cursorParams
            layoutRoot()
            pan.handleSurfaceChange()

            assertEquals(0f, stream.x, 0f)
            assertEquals(200f, stream.y, 0f)
            assertEquals(stream.x, cursor.x, 0f)
            assertEquals(stream.y, cursor.y, 0f)
        }
    }

    @Test fun increasingImeInsetRecalculatesAutomaticAvoidance() {
        rule.scenario.onActivity { activity ->
            val root = FrameLayout(activity)
            val stream = StreamView(activity)
            val cursor = View(activity)
            root.addView(stream)
            root.addView(cursor)
            root.layout(0, 0, 1920, 1080)
            stream.layout(0, 0, 1920, 1080)
            cursor.layout(0, 0, 1920, 1080)
            val prefs = PreferenceConfiguration().apply { enablePip = false }
            val game = Game().apply { prefConfig = prefs }
            val pan = PanZoomHandler(activity, stream, cursor) { game.updatePipAutoEnter() }
            val controller = RemoteImeController(activity, stream, pan)
            controller.handle(context())
            fun inset(bottom: Int) {
                stream.dispatchApplyWindowInsets(WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, bottom))
                    .setVisible(WindowInsets.Type.ime(), true).build())
            }
            try {
                inset(300)
                val initial = stream.y
                inset(400)
                assertEquals(initial - 100f, stream.y, 0.1f)
            } finally {
                controller.dispose()
            }
        }
    }

    @Test fun manualPanTakesControlAndReopeningDoesNotReuseAnchor() {
        rule.scenario.onActivity { activity ->
            val root = FrameLayout(activity)
            val stream = StreamView(activity)
            val cursor = View(activity)
            root.addView(stream)
            root.addView(cursor)
            root.layout(0, 0, 1920, 1080)
            // Larger content permits genuine scrolling through the production gesture handler.
            stream.layout(0, 0, 1920, 2160)
            cursor.layout(0, 0, 1920, 2160)
            val pan = PanZoomHandler(activity, stream, cursor) {}
            val controller = RemoteImeController(activity, stream, pan)
            controller.handle(context())
            fun dispatch(visible: Boolean) {
                stream.dispatchApplyWindowInsets(WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, if (visible) 400 else 0))
                    .setVisible(WindowInsets.Type.ime(), visible).build())
            }
            try {
                dispatch(true)
                val before = stream.y
                val start = SystemClock.uptimeMillis()
                fun touch(action: Int, elapsed: Long, y: Float) {
                    val event = MotionEvent.obtain(start, start + elapsed, action, 800f, y, 0)
                    pan.handleTouchEvent(event)
                    event.recycle()
                }
                touch(MotionEvent.ACTION_DOWN, 0, 600f)
                touch(MotionEvent.ACTION_MOVE, 30, 500f)
                touch(MotionEvent.ACTION_MOVE, 60, 400f)
                touch(MotionEvent.ACTION_UP, 90, 400f)
                val dragged = stream.y
                assertTrue("Gesture really moved the production transform", dragged < before)
                pan.handleSurfaceChange()
                assertEquals("Surface updates preserve user pan", dragged, stream.y, 0.1f)
                dispatch(true)
                val recomputed = stream.y
                assertEquals("Avoidance must not cancel user pan", dragged, recomputed, 0.1f)
                dispatch(false)
                val hidden = stream.y
                assertTrue("Persistent user pan survives dismissal", hidden < 0f)
                dispatch(true)
                val reopened = stream.y
                assertEquals("Reopening must not reuse the consumed anchor", hidden, reopened, 0.1f)

            } finally {
                controller.dispose()
            }
        }
    }

    @Test fun pinchZoomSurvivesSurfaceUpdates() {
        rule.scenario.onActivity { activity ->
            val root = FrameLayout(activity)
            val stream = StreamView(activity)
            val cursor = View(activity)
            root.addView(stream)
            root.addView(cursor)
            root.layout(0, 0, 1920, 1080)
            stream.layout(0, 0, 1920, 1080)
            cursor.layout(0, 0, 1920, 1080)
            // Scale completion updates PiP state; this detached Game needs real settings.
            val settings = PreferenceConfiguration().apply { enablePip = false }
            val game = Game().apply { prefConfig = settings }
            val pan = PanZoomHandler(activity, stream, cursor) { game.updatePipAutoEnter() }
            pan.handleSurfaceChange()

            val start = SystemClock.uptimeMillis()
            fun event(action: Int, time: Long, vararg xs: Float) {
                val properties = Array(xs.size) { i -> MotionEvent.PointerProperties().apply {
                    id = i
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                } }
                val coordinates = Array(xs.size) { i -> MotionEvent.PointerCoords().apply {
                    x = xs[i]; y = 500f; pressure = 1f; size = 1f
                } }
                val motionEvent = MotionEvent.obtain(
                    start, start + time, action, xs.size, properties, coordinates,
                    0, 0, 1f, 1f, 0, 0, 0, 0,
                )
                pan.handleTouchEvent(motionEvent)
                motionEvent.recycle()
            }

            event(MotionEvent.ACTION_DOWN, 0, 700f)
            event(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 30, 700f, 1100f)
            event(MotionEvent.ACTION_MOVE, 60, 500f, 1300f)
            // The first move crosses scale slop; a subsequent sample performs scaling.
            event(MotionEvent.ACTION_MOVE, 90, 300f, 1500f)
            event(MotionEvent.ACTION_POINTER_UP or (1 shl 8), 120, 300f, 1500f)
            event(MotionEvent.ACTION_UP, 150, 300f)

            val scale = stream.scaleX
            assertTrue("Pinch must enlarge the stream", scale > 1f)
            val previousX = stream.x
            val previousY = stream.y
            val resizeRatio = 1600f / 1920f
            val expectedX = (previousX - 1920f / 2f) * resizeRatio + 1600f / 2f
            val expectedY = (previousY - 1080f / 2f) * resizeRatio + 900f / 2f

            root.layout(0, 0, 1600, 900)
            stream.layout(0, 0, 1600, 900)
            cursor.layout(0, 0, 1600, 900)
            pan.handleSurfaceChange()

            assertEquals("Surface updates preserve user zoom", scale, stream.scaleX, 0.001f)
            assertEquals("Surface resize reprojects user pan on X", expectedX, stream.x, 0.1f)
            assertEquals("Surface resize reprojects user pan on Y", expectedY, stream.y, 0.1f)
            assertEquals(stream.scaleX, cursor.scaleX, 0f)
            assertEquals(stream.x, cursor.x, 0f)
            assertEquals(stream.y, cursor.y, 0f)
        }
    }

    @Test fun manuallyShownEmulatorKeyboardAvoidsAnchorAndHidingRestores() {
        lateinit var stream: StreamView
        lateinit var cursor: View
        lateinit var controller: RemoteImeController
        rule.scenario.onActivity { activity ->
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            val root = FrameLayout(activity)
            stream = StreamView(activity)
            cursor = View(activity)
            root.addView(stream, FrameLayout.LayoutParams(-1, -1))
            root.addView(cursor, FrameLayout.LayoutParams(-1, -1))
            activity.setContentView(root)
            val pan = PanZoomHandler(activity, stream, cursor) {}
            controller = RemoteImeController(activity, stream, pan)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        rule.scenario.onActivity { activity ->
            controller.handle(context())
            assertFalse(ViewCompat.getRootWindowInsets(stream)?.isVisible(WindowInsetsCompat.Type.ime()) == true)
            // Explicit user action equivalent; no host-triggered show in the controller.
            stream.setTextInputEnabled(true)
            stream.isFocusableInTouchMode = true
            stream.requestFocus()
            (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(stream, InputMethodManager.SHOW_IMPLICIT)
        }
        fun awaitKeyboard(visible: Boolean) {
            val deadline = SystemClock.uptimeMillis() + 8000
            var reached = false
            while (!reached && SystemClock.uptimeMillis() < deadline) {
                rule.scenario.onActivity {
                    val insets = ViewCompat.getRootWindowInsets(stream)
                    reached = insets != null && insets.isVisible(WindowInsetsCompat.Type.ime()) == visible &&
                        (if (visible) stream.y < 0f else stream.y == 0f)
                }
                if (!reached) SystemClock.sleep(50)
            }
            assertTrue("Keyboard visible=$visible and matching viewport offset", reached)
        }
        try {
            awaitKeyboard(true)
            rule.scenario.onActivity { activity ->
                val insets = ViewCompat.getRootWindowInsets(stream)!!
                val root = stream.rootView
                val location = IntArray(2)
                root.getLocationOnScreen(location)
                val bottom = location[1] + root.height - insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                stream.getLocationOnScreen(location)
                val anchorOnScreen = location[1] + stream.height * (1000f / 1080f)
                assertTrue("Clicked point must be above keyboard", anchorOnScreen <= bottom + 1f)
                assertEquals(stream.y, cursor.y, 0f)
                (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(stream.windowToken, 0)
            }
            awaitKeyboard(false)
            rule.scenario.onActivity {
                assertFalse("Hidden IME must release the temporary text editor", stream.isTextInputEnabled())
            }
        } finally {
            rule.scenario.onActivity { controller.dispose() }
        }
    }

    private fun deactivationContext(activationId: Long, revision: Int) = RemoteTextContext(
        flags = RemoteTextContext.FLAG_INPUT_MATCHED,
        revision = revision, activationId = activationId, inputToken = 3,
        source = RemoteTextContext.SOURCE_UIA, cause = RemoteTextContext.CAUSE_REMOTE_TOUCH,
        anchorX = 0, anchorY = 0,
        elementLeft = 0, elementTop = 0, elementRight = 0, elementBottom = 0,
        caretLeft = 0, caretTop = 0, caretRight = 0, caretBottom = 0,
        captureWidth = 1920, captureHeight = 1080,
    )

    private fun awaitIme(stream: StreamView, visible: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8000
        var reached = false
        while (!reached && SystemClock.uptimeMillis() < deadline) {
            rule.scenario.onActivity {
                val insets = ViewCompat.getRootWindowInsets(stream)
                reached = insets != null && insets.isVisible(WindowInsetsCompat.Type.ime()) == visible
            }
            if (!reached) SystemClock.sleep(50)
        }
        assertTrue("IME visible=$visible", reached)
    }

    private fun attachController(
        autoShowEnabled: Boolean,
        onPanReady: (PanZoomHandler) -> Unit = {},
    ): Triple<android.app.Activity, StreamView, RemoteImeController> {
        lateinit var activity: android.app.Activity
        lateinit var stream: StreamView
        lateinit var controller: RemoteImeController
        rule.scenario.onActivity {
            activity = it
            it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            val root = FrameLayout(it)
            stream = StreamView(it)
            root.addView(stream, FrameLayout.LayoutParams(-1, -1))
            it.setContentView(root)
            val pan = PanZoomHandler(it, stream, View(it)) {}
            val keyboard by lazy {
                val container = FrameLayout(activity)
                root.addView(container, FrameLayout.LayoutParams(-1, -1))
                KeyboardUIController(container, object : KeyboardUIController.OnKeyboardEventListener {
                    override fun sendKeyEvent(down: Boolean, keyCode: Short) = Unit
                    override fun rumbleSingleVibrator(lowFreq: Short, highFreq: Short, duration: Int) = Unit
                }, activity)
            }
            controller = RemoteImeController(
                it, stream, pan, autoShowEnabled = autoShowEnabled, getVirtualKeyboard = { keyboard },
            )
            onPanReady(pan)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        return Triple(activity, stream, controller)
    }

    @Test
    fun menuSwitchResumesOnlyTheFieldThatWasEditingWhenItOpened() {
        val (activity, stream, controller) = attachController(autoShowEnabled = false)
        val field = context().copy(anchorX = 960)
        try {
            for (deactivate in listOf(false, true)) {
                lateinit var selectVirtualKeyboard: () -> Unit
                rule.scenario.onActivity {
                    controller.handle(field.copy(revision = if (deactivate) 3 else 1))
                    controller.toggleLocalKeyboard()
                }
                awaitIme(stream, visible = true)
                rule.scenario.onActivity {
                    selectVirtualKeyboard = controller.virtualKeyboardMenuAction()
                    // A fresh revision can arrive before the menu hides the IME.
                    controller.handle(field.copy(revision = if (deactivate) 4 else 2))
                    (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                        .hideSoftInputFromWindow(stream.windowToken, 0)
                }
                awaitIme(stream, visible = false)
                rule.scenario.onActivity {
                    if (deactivate) {
                        controller.handle(deactivationContext(activationId = 2, revision = 5))
                    }
                    selectVirtualKeyboard()
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                rule.scenario.onActivity {
                    assertTrue(activity.findViewById<View>(R.id.keyboard_content).isShown)
                    assertEquals(!deactivate, stream.y < 0f)
                    controller.toggleVirtualKeyboard()
                    assertEquals(0f, stream.y, 0.1f)
                }
            }
        } finally {
            rule.scenario.onActivity { controller.dispose() }
        }
    }

    @Test
    fun menuSwitchAfterManualPanRemembersKeyboardWithoutRestoringOffset() {
        lateinit var pan: PanZoomHandler
        val (activity, stream, controller) = attachController(autoShowEnabled = true) { pan = it }
        val field = context().copy(anchorX = 960)
        lateinit var switch: () -> Unit
        try {
            rule.scenario.onActivity { controller.handle(field) }
            awaitIme(stream, visible = true)
            rule.scenario.onActivity {
                val start = SystemClock.uptimeMillis()
                fun drag(action: Int, elapsed: Long, delta: Float) {
                    val event = MotionEvent.obtain(
                        start, start + elapsed, action,
                        stream.width * 0.5f + delta, stream.height * 0.5f - delta, 0,
                    )
                    try {
                        pan.handleTouchEvent(event)
                    } finally {
                        event.recycle()
                    }
                }
                drag(MotionEvent.ACTION_DOWN, 0, 0f)
                drag(MotionEvent.ACTION_MOVE, 30, 60f)
                drag(MotionEvent.ACTION_UP, 60, 60f)
                switch = controller.virtualKeyboardMenuAction()
                (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(stream.windowToken, 0)
            }
            awaitIme(stream, visible = false)
            var pannedX = 0f
            var pannedY = 0f
            rule.scenario.onActivity {
                // The temporary IME offset has gone, leaving just the user's drag.
                pannedX = stream.x
                pannedY = stream.y
                assertTrue(pannedX > 0f && pannedY < 0f)
                switch()
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            rule.scenario.onActivity {
                val dock = activity.findViewById<View>(R.id.keyboard_content)
                assertTrue(dock.isShown)
                assertEquals(pannedX, stream.x, 0.1f)
                assertEquals(pannedY, stream.y, 0.1f)
                controller.handle(field.copy(revision = 2))
                controller.onGlobalLayout()
                assertEquals(pannedX, stream.x, 0.1f)
                assertEquals(pannedY, stream.y, 0.1f)
                controller.toggleVirtualKeyboard()
                assertFalse(dock.isShown)
                assertEquals(pannedX, stream.x, 0.1f)
                assertEquals(pannedY, stream.y, 0.1f)
                controller.handle(field.copy(revision = 3, activationId = 9))
                assertTrue(dock.isShown)
                assertTrue(stream.y < pannedY)
            }
        } finally {
            rule.scenario.onActivity { controller.dispose() }
        }
    }

    @Test
    fun closingTheDockCancelsBothPendingImeOpens() {
        val (activity, stream, controller) = attachController(autoShowEnabled = true)
        try {
            rule.scenario.onActivity {
                controller.handle(context())
                assertTrue(stream.isTextInputEnabled())
                controller.toggleVirtualKeyboard()
                controller.toggleLocalKeyboard()
                activity.findViewById<View>(R.id.btn_keyboard_hide).performClick()
                assertFalse(stream.isTextInputEnabled())
                controller.handle(context().copy(revision = 2))
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            rule.scenario.onActivity {
                assertFalse(activity.findViewById<View>(R.id.keyboard_content).isShown)
                assertFalse(stream.isTextInputEnabled())
                assertFalse(ViewCompat.getRootWindowInsets(stream)?.isVisible(WindowInsetsCompat.Type.ime()) == true)
                assertEquals(0f, stream.y, 0.1f)
            }
        } finally {
            rule.scenario.onActivity { controller.dispose() }
        }
    }

    @Test
    fun localAndVirtualKeyboardShareTheEditorUntilTheDockIsDismissed() {
        val (activity, stream, controller) = attachController(autoShowEnabled = true)
        val field = context().copy(anchorX = 960)
        try {
            rule.scenario.onActivity { controller.handle(field) }
            awaitIme(stream, visible = true)
            rule.scenario.onActivity { controller.toggleVirtualKeyboard() }
            awaitIme(stream, visible = false)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            rule.scenario.onActivity {
                val dock = activity.findViewById<View>(R.id.keyboard_content)
                val dockOrigin = IntArray(2)
                val streamOrigin = IntArray(2)
                dock.getLocationOnScreen(dockOrigin)
                stream.getLocationOnScreen(streamOrigin)
                assertTrue(dock.isShown)
                assertTrue(stream.isTextInputEnabled())
                assertTrue(stream.y < 0f)
                assertTrue(streamOrigin[1] + stream.height * 1000f / 1080f <= dockOrigin[1] + 1f)
                controller.toggleLocalKeyboard()
            }
            awaitIme(stream, visible = true)
            rule.scenario.onActivity {
                assertFalse(activity.findViewById<View>(R.id.keyboard_content).isShown)
                assertTrue(stream.y < 0f)
                controller.toggleVirtualKeyboard()
            }
            awaitIme(stream, visible = false)
            rule.scenario.onActivity {
                activity.findViewById<View>(R.id.btn_keyboard_hide).performClick()
                assertEquals(0f, stream.y, 0.1f)
                assertFalse(stream.isTextInputEnabled())
                controller.handle(field.copy(revision = 2))
                assertFalse(activity.findViewById<View>(R.id.keyboard_content).isShown)
                controller.handle(field.copy(revision = 3, activationId = 9))
                assertTrue(activity.findViewById<View>(R.id.keyboard_content).isShown)
                controller.handle(deactivationContext(activationId = 9, revision = 4))
                assertFalse(activity.findViewById<View>(R.id.keyboard_content).isShown)
                assertEquals(0f, stream.y, 0.1f)
            }
        } finally {
            rule.scenario.onActivity { controller.dispose() }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun autoShowOpensKeyboardAndTrustedDeactivationClosesIt() {
        val (_, stream, controller) = attachController(autoShowEnabled = true)
        try {
            rule.scenario.onActivity { controller.handle(context()) }
            awaitIme(stream, visible = true)
            rule.scenario.onActivity {
                assertTrue("Auto-show must arm the temporary input connection", stream.isTextInputEnabled())
            }
            rule.scenario.onActivity { controller.handle(deactivationContext(activationId = 2, revision = 2)) }
            awaitIme(stream, visible = false)
            rule.scenario.onActivity {
                assertFalse("Dismissed IME must release the temporary text editor", stream.isTextInputEnabled())
            }
        } finally {
            rule.scenario.onActivity { controller.dispose() }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun autoShowDoesNotRepeatForTheSameActivationAfterDismissal() {
        val (_, stream, controller) = attachController(autoShowEnabled = true)
        try {
            rule.scenario.onActivity { controller.handle(context()) }
            awaitIme(stream, visible = true)
            rule.scenario.onActivity { activity ->
                (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(stream.windowToken, 0)
            }
            awaitIme(stream, visible = false)
            // Newer revision of the same activation must not re-open against the user.
            rule.scenario.onActivity { controller.handle(context().copy(revision = 5)) }
            SystemClock.sleep(1000)
            rule.scenario.onActivity {
                val insets = ViewCompat.getRootWindowInsets(stream)
                assertFalse(insets?.isVisible(WindowInsetsCompat.Type.ime()) == true)
            }
        } finally {
            rule.scenario.onActivity { controller.dispose() }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun manualReopenSurvivesTrustedDeactivation() {
        val (_, stream, controller) = attachController(autoShowEnabled = true)
        try {
            rule.scenario.onActivity { controller.handle(context()) }
            awaitIme(stream, visible = true)
            rule.scenario.onActivity { activity ->
                (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(stream.windowToken, 0)
            }
            awaitIme(stream, visible = false)
            // The user reopens the keyboard manually during the same activation.
            rule.scenario.onActivity {
                stream.setTextInputEnabled(true)
                stream.isFocusableInTouchMode = true
                stream.requestFocus()
                (it.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(stream, InputMethodManager.SHOW_IMPLICIT)
            }
            awaitIme(stream, visible = true)
            rule.scenario.onActivity { controller.handle(deactivationContext(activationId = 2, revision = 2)) }
            SystemClock.sleep(1200)
            rule.scenario.onActivity {
                val insets = ViewCompat.getRootWindowInsets(stream)
                assertTrue("Deactivation must not hide a manually reopened keyboard",
                    insets?.isVisible(WindowInsetsCompat.Type.ime()) == true)
            }
        } finally {
            rule.scenario.onActivity { controller.dispose() }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun ownershipTransfersToNextActivationWhileVisible() {
        val (_, stream, controller) = attachController(autoShowEnabled = true)
        try {
            rule.scenario.onActivity { controller.handle(context()) }
            awaitIme(stream, visible = true)
            // Activation 9 arrives while the auto-owned keyboard is still open.
            rule.scenario.onActivity { controller.handle(context().copy(revision = 2, activationId = 9)) }
            rule.scenario.onActivity { controller.handle(deactivationContext(activationId = 9, revision = 3)) }
            awaitIme(stream, visible = false)
            rule.scenario.onActivity {
                assertFalse("Rebound activation deactivation must release the editor", stream.isTextInputEnabled())
            }
        } finally {
            rule.scenario.onActivity { controller.dispose() }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun autoShowDisabledKeepsHostObservationsAdvisoryOnly() {
        val (_, stream, controller) = attachController(autoShowEnabled = false)
        try {
            rule.scenario.onActivity { controller.handle(context()) }
            SystemClock.sleep(1200)
            rule.scenario.onActivity {
                val insets = ViewCompat.getRootWindowInsets(stream)
                assertFalse("No host-triggered show while auto-show is off",
                    insets?.isVisible(WindowInsetsCompat.Type.ime()) == true)
                assertFalse(stream.isTextInputEnabled())
            }
        } finally {
            rule.scenario.onActivity { controller.dispose() }
        }
    }

}
