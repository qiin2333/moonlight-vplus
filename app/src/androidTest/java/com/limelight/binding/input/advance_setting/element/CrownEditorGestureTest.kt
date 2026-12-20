package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.R
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.preferences.CrownEditorActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Real-screen editor gestures driven through UiAutomation on an isolated negative profile. */
@RunWith(AndroidJUnit4::class)
class CrownEditorGestureTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private var profileSeed = -System.currentTimeMillis()
    private val ordinaryExtras =
        """{"refW":1280,"refH":720,"anchorX":0.3,"anchorY":0.5,"relW":0.12,"relH":0.12}"""
    private val secondaryExtras =
        """{"refW":1280,"refH":720,"anchorX":0.65,"anchorY":0.55,"relW":0.12,"relH":0.12}"""

    private fun nextProfileId(): Long {
        profileSeed -= 1
        return profileSeed
    }

    private fun keyInfo(
        profileId: Long,
        elementId: Long,
        value: String,
        text: String,
        extras: String
    ): ContentValues = DigitalCommonButton.getInitialInfo().apply {
        put("config_id", profileId)
        put("element_id", elementId)
        put(Element.COLUMN_STRING_ELEMENT_VALUE, value)
        put(Element.COLUMN_STRING_ELEMENT_TEXT, text)
        put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, extras)
    }

    private fun withEditor(
        buildElements: (Long) -> List<ContentValues>,
        test: (ActivityScenario<CrownEditorActivity>, SuperConfigDatabaseHelper, Long) -> Unit
    ) {
        val context = instrumentation.targetContext
        val profileId = nextProfileId()
        SuperConfigDatabaseHelper(context).use { db ->
            try {
                db.insertConfig(ContentValues().apply {
                    put("config_id", profileId)
                    put("config_name", "Gesture test")
                })
                buildElements(profileId).forEach { db.insertElement(it) }
                ActivityScenario.launch<CrownEditorActivity>(
                    CrownEditorActivity.createIntent(context, profileId)
                ).use { scenario ->
                    scenario.awaitEditorWindow()
                    test(scenario, db, profileId)
                }
            } finally {
                db.deleteConfig(profileId)
            }
        }
    }

    private fun elements(activity: CrownEditorActivity): List<Element> =
        activity.findViewById<FrameLayout>(R.id.layer_2_element).children
            .filterIsInstance<Element>().toList()

    private fun controllerOf(activity: CrownEditorActivity): ElementController =
        Element::class.java.getDeclaredField("elementController").apply { isAccessible = true }
            .get(elements(activity).first()) as ElementController

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) view.children.forEach { addAll(views(it)) }
    }

    private fun findShownTextView(root: View, text: String): TextView =
        views(root).filterIsInstance<TextView>()
            .firstOrNull { it.isShown && it.text.toString() == text }
            ?: throw AssertionError("Missing shown TextView with text: $text")

    private fun findShownByDescription(root: View, description: String): View =
        views(root).firstOrNull {
            it.isShown && it.contentDescription?.toString() == description
        } ?: throw AssertionError("Missing shown view with description: $description")

    private fun clickableAncestor(view: View): View {
        var target = view
        while (!target.isClickable && target.parent is View) target = target.parent as View
        assertTrue("No clickable ancestor for $view", target.isClickable)
        return target
    }

    private fun screenRect(view: View): Rect {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return Rect(
            location[0], location[1],
            location[0] + view.width, location[1] + view.height
        )
    }

    private fun visibleCenterOnScreen(view: View): FloatArray {
        assertTrue("View is not attached: $view", view.isAttachedToWindow)
        assertTrue("View is not shown: $view", view.isShown)
        assertTrue("View has no laid-out size: $view", view.width > 0 && view.height > 0)
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val visible = Rect()
        assertTrue("View has no visible rect: $view", view.getLocalVisibleRect(visible))
        assertTrue("Visible rect is empty: $visible", visible.width() > 0 && visible.height() > 0)
        return floatArrayOf(
            location[0] + visible.exactCenterX(),
            location[1] + visible.exactCenterY()
        )
    }

    private fun chromeShown(activity: CrownEditorActivity): Boolean {
        val collapse = views(activity.window.decorView).firstOrNull {
            it.contentDescription?.toString() ==
                activity.getString(R.string.crown_collapse_toolbar)
        } ?: return false
        return collapse.isShown
    }

    private fun quickBindBar(activity: CrownEditorActivity): ViewGroup {
        val exit = views(activity.window.decorView).filterIsInstance<TextView>()
            .firstOrNull { item ->
                item.text.toString() == activity.getString(R.string.crown_quick_bind_exit) &&
                    (item.parent as? ViewGroup)?.children?.filterIsInstance<TextView>()?.any {
                        it.text.toString() == activity.getString(R.string.crown_quick_bind_group_keyboard)
                    } == true
            }
            ?: throw AssertionError("Quick bind bar is not attached")
        return exit.parent.parent as ViewGroup
    }

    private fun waitFor(
        scenario: ActivityScenario<CrownEditorActivity>,
        message: String,
        timeoutMs: Long = 5000L,
        condition: (CrownEditorActivity) -> Boolean
    ) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            instrumentation.waitForIdleSync()
            var satisfied = false
            scenario.onActivity { activity -> satisfied = condition(activity) }
            if (satisfied) return
            if (SystemClock.uptimeMillis() >= deadline) throw AssertionError(message)
            SystemClock.sleep(16L)
        }
    }

    private fun awaitFrame(scenario: ActivityScenario<CrownEditorActivity>) {
        val latch = CountDownLatch(1)
        scenario.onActivity { activity ->
            val decor = activity.window.decorView
            val observer = decor.viewTreeObserver
            val listener = object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    if (observer.isAlive) observer.removeOnGlobalLayoutListener(this)
                    latch.countDown()
                }
            }
            observer.addOnGlobalLayoutListener(listener)
            decor.requestLayout()
        }
        assertTrue(
            "Timed out waiting for a layout frame",
            latch.await(5, TimeUnit.SECONDS)
        )
        instrumentation.waitForIdleSync()
    }

    private fun injectMotion(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float
    ) {
        val event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            assertTrue(
                "Input injection failed: action=$action at ($x, $y)",
                instrumentation.uiAutomation.injectInputEvent(event, true)
            )
        } finally {
            event.recycle()
        }
    }

    private fun injectTouch(downTime: Long, action: Int, x: Float, y: Float) {
        val eventTime = SystemClock.uptimeMillis().coerceAtLeast(downTime)
        injectMotion(downTime, eventTime, action, x, y)
    }

    private fun injectTap(x: Float, y: Float) {
        val downTime = SystemClock.uptimeMillis()
        injectMotion(downTime, downTime, MotionEvent.ACTION_DOWN, x, y)
        injectMotion(downTime, downTime + 60L, MotionEvent.ACTION_UP, x, y)
        instrumentation.waitForIdleSync()
    }

    private fun screenPoint(
        scenario: ActivityScenario<CrownEditorActivity>,
        climbClickable: Boolean,
        finder: (CrownEditorActivity) -> View
    ): FloatArray {
        var point: FloatArray? = null
        scenario.onActivity { activity ->
            val found = finder(activity)
            val target = if (climbClickable) clickableAncestor(found) else found
            point = visibleCenterOnScreen(target)
        }
        return point ?: throw AssertionError("Tap target was not resolved")
    }

    private fun tapView(
        scenario: ActivityScenario<CrownEditorActivity>,
        climbClickable: Boolean = true,
        finder: (CrownEditorActivity) -> View
    ) {
        val point = screenPoint(scenario, climbClickable, finder)
        injectTap(point[0], point[1])
    }

    private fun inflatedRect(view: View, insetPx: Int): Rect =
        screenRect(view).apply { inset(-insetPx, -insetPx) }

    private fun assertRectWithinScreen(activity: CrownEditorActivity, rect: Rect, message: String) {
        val rootRect = screenRect(activity.window.decorView)
        assertTrue(
            "$message: $rect is outside $rootRect",
            rect.left >= rootRect.left && rect.top >= rootRect.top &&
                rect.right <= rootRect.right && rect.bottom <= rootRect.bottom
        )
    }

    private fun assertQuickBarPlacedBelowTopInset(
        activity: CrownEditorActivity,
        bar: View,
        barRect: Rect
    ) {
        val host = bar.parent as? View ?: throw AssertionError("Quick bind bar has no host")
        val hostRect = screenRect(host)
        val minTop = hostRect.top + (46f * activity.resources.displayMetrics.density).toInt()
        assertTrue(
            "Quick bind bar $barRect was not placed below inset $minTop in host $hostRect",
            barRect.top >= minTop - 1
        )
    }

    @Test
    fun realAddCardDragDropsAtLayoutPointAndUndoesRedoes() = withEditor(
        buildElements = { profile ->
            listOf(keyInfo(profile, 1L, "k51", "W", ordinaryExtras))
        }
    ) { scenario, db, profile ->
        waitFor(scenario, "Editor and initial key did not load") { activity ->
            val canvas = activity.findViewById<View>(R.id.layer_2_element)
            elements(activity).size == 1 && canvas.width > 0 && canvas.height > 0 &&
                chromeShown(activity)
        }
        awaitFrame(scenario)

        tapView(scenario) { activity ->
            findShownTextView(
                activity.window.decorView,
                activity.getString(R.string.crown_toolbar_add)
            )
        }
        waitFor(scenario, "Add panel did not settle open") { activity ->
            val controller = controllerOf(activity)
            val page = controller.superPagesController.pageNow
            val card: View? = activity.findViewById(R.id.page_edit_add_digital_common_button)
            page !== controller.superPagesController.pageNull && page.parent != null &&
                abs(page.x) < 0.5f && card != null && card.isShown &&
                card.width > 0 && card.height > 0
        }
        awaitFrame(scenario)

        scenario.onActivity { activity ->
            val card = activity.findViewById<View>(R.id.page_edit_add_digital_common_button)
            val scroll = activity.findViewById<ScrollView>(R.id.page_edit_scroll)
            val bounds = Rect()
            card.getDrawingRect(bounds)
            scroll.offsetDescendantRectToMyCoords(card, bounds)
            val viewportHeight =
                (scroll.height - scroll.paddingTop - scroll.paddingBottom).coerceAtLeast(1)
            val targetY =
                scroll.scrollY + bounds.centerY() - scroll.paddingTop - viewportHeight / 2
            val content = scroll.getChildAt(0)
            val maxScroll = (content.height - viewportHeight).coerceAtLeast(0)
            scroll.scrollTo(scroll.scrollX, targetY.coerceIn(0, maxScroll))
        }
        awaitFrame(scenario)
        waitFor(scenario, "Add card is not visible after scrolling") { activity ->
            val card = activity.findViewById<View>(R.id.page_edit_add_digital_common_button)
            val visible = Rect()
            card.isShown && card.getLocalVisibleRect(visible) &&
                visible.width() > 0 && visible.height() > 0
        }

        var startX = 0f
        var startY = 0f
        var dropScreenX = 0f
        var dropScreenY = 0f
        var dropLocalX = 0
        var dropLocalY = 0
        var touchSlop = 1
        var density = 1f
        var originalKeyX = 0
        var originalKeyY = 0
        scenario.onActivity { activity ->
            density = activity.resources.displayMetrics.density
            touchSlop = ViewConfiguration.get(activity).scaledTouchSlop.coerceAtLeast(1)
            val card = activity.findViewById<View>(R.id.page_edit_add_digital_common_button)
            val start = visibleCenterOnScreen(card)
            startX = start[0]
            startY = start[1]

            val original = elements(activity).single { it.elementId == 1L }
            originalKeyX = original.getElementCentralX()
            originalKeyY = original.getElementCentralY()

            val canvas = activity.findViewById<View>(R.id.layer_2_element)
            val canvasLocation = IntArray(2)
            canvas.getLocationOnScreen(canvasLocation)
            val panel = controllerOf(activity).superPagesController.pageNow
            val panelLocation = IntArray(2)
            panel.getLocationOnScreen(panelLocation)
            val panelRightLocal = panelLocation[0] + panel.width - canvasLocation[0]
            val margin = maxOf(64f, 48f * density).toInt()
            val existingRects = elements(activity).map { screenRect(it) }
            val candidates = listOf(
                Pair(canvas.width * 7 / 10, canvas.height * 55 / 100),
                Pair(canvas.width * 3 / 4, canvas.height * 3 / 5),
                Pair(canvas.width * 4 / 5, canvas.height * 9 / 20),
                Pair(canvas.width * 13 / 20, canvas.height * 2 / 3)
            )
            val chosen = candidates.firstOrNull { (localX, localY) ->
                val screenX = canvasLocation[0] + localX
                val screenY = canvasLocation[1] + localY
                localX >= panelRightLocal + margin && localX <= canvas.width - margin &&
                    localY >= margin && localY <= canvas.height - margin &&
                    existingRects.none { it.contains(screenX, screenY) }
            } ?: throw AssertionError(
                "No free drop point: panelRight=$panelRightLocal canvas=${canvas.width}x${canvas.height}"
            )
            dropLocalX = chosen.first
            dropLocalY = chosen.second
            dropScreenX = canvasLocation[0] + dropLocalX.toFloat()
            dropScreenY = canvasLocation[1] + dropLocalY.toFloat()
        }

        val firstMoveX = startX + (touchSlop * 2f + 8f * density)
        fun startDrag(): Long {
            val downTime = SystemClock.uptimeMillis()
            injectMotion(downTime, downTime, MotionEvent.ACTION_DOWN, startX, startY)
            SystemClock.sleep(32L)
            injectTouch(downTime, MotionEvent.ACTION_MOVE, firstMoveX, startY)
            waitFor(scenario, "Dragging the add card did not start system drag", 3000L) { activity ->
                !chromeShown(activity)
            }
            return downTime
        }
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            startDrag()
            // Once Android owns the drag, its input receiver can translate a raw
            // touch CANCEL into DROP. Cancel the drag through its originating view.
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.page_edit_add_digital_common_button).cancelDragAndDrop()
            }
            waitFor(scenario, "Cancelled drag did not restore the drawer and toolbar") { activity ->
                chromeShown(activity) && controllerOf(activity).superPagesController.chromeAlpha > 0.99f
            }
            // ACTION_DRAG_ENDED has already removed the receiving input window.
            // A second terminal touch would target a window that no longer exists.
            scenario.onActivity { activity ->
                assertEquals(1, elements(activity).size)
                assertFalse(controllerOf(activity).canUndo())
            }
            assertEquals(setOf(1L), db.queryAllElementIds(profile).toSet())
        }
        val downTime = startDrag()
        val steps = 10
        for (step in 1..steps) {
            val fraction = step.toFloat() / steps
            val x = firstMoveX + (dropScreenX - firstMoveX) * fraction
            val y = startY + (dropScreenY - startY) * fraction
            injectTouch(downTime, MotionEvent.ACTION_MOVE, x, y)
            SystemClock.sleep(16L)
        }
        awaitFrame(scenario)
        injectTouch(downTime, MotionEvent.ACTION_UP, dropScreenX, dropScreenY)
        waitFor(scenario, "Drop did not create a key and restore editor chrome") { activity ->
            elements(activity).size == 2 && chromeShown(activity) &&
                controllerOf(activity).superPagesController.chromeAlpha > 0.99f
        }
        awaitFrame(scenario)

        var createdId = 0L
        var createdX = 0
        var createdY = 0
        scenario.onActivity { activity ->
            val keys = elements(activity)
            assertEquals("Drop must add exactly one key", 2, keys.size)
            val created = keys.singleOrNull { it.elementId != 1L }
                ?: throw AssertionError("Dropped key is missing")
            createdId = created.elementId!!
            createdX = created.getElementCentralX()
            createdY = created.getElementCentralY()
            val original = keys.single { it.elementId == 1L }
            assertEquals("Existing key X must stay untouched", originalKeyX, original.getElementCentralX())
            assertEquals("Existing key Y must stay untouched", originalKeyY, original.getElementCentralY())
            assertTrue("Dropped key must be a normal button", created is DigitalCommonButton)
            assertSame("Dropped key must be selected", created, controllerOf(activity).getSelectedElement())
            assertTrue(
                "Dropped X $createdX must match actual drop point $dropLocalX",
                abs(createdX - dropLocalX) <= 2
            )
            assertTrue(
                "Dropped Y $createdY must match actual drop point $dropLocalY",
                abs(createdY - dropLocalY) <= 2
            )
            assertTrue("Top toolbar must be restored after drop", chromeShown(activity))
        }
        assertEquals(
            "Dropped X must be persisted",
            createdX,
            (db.queryElementAttribute(
                profile, createdId, Element.COLUMN_INT_ELEMENT_CENTRAL_X
            ) as Number).toInt()
        )
        assertEquals(
            "Dropped Y must be persisted",
            createdY,
            (db.queryElementAttribute(
                profile, createdId, Element.COLUMN_INT_ELEMENT_CENTRAL_Y
            ) as Number).toInt()
        )
        assertEquals("Both keys must be persisted after drop", setOf(1L, createdId),
            db.queryAllElementIds(profile).toSet())

        waitFor(scenario, "Undo did not become available after drop") { activity ->
            controllerOf(activity).canUndo() &&
                findShownByDescription(
                    activity.window.decorView,
                    activity.getString(R.string.crown_toolbar_undo)
                ).isEnabled
        }
        tapView(scenario) { activity ->
            findShownByDescription(
                activity.window.decorView,
                activity.getString(R.string.crown_toolbar_undo)
            )
        }
        waitFor(scenario, "Undo did not remove the dropped key") { activity ->
            val keys = elements(activity)
            keys.size == 1 && keys.single().elementId == 1L &&
                !controllerOf(activity).canUndo() && controllerOf(activity).canRedo()
        }
        awaitFrame(scenario)
        assertEquals("DB after undo must only keep the original key", setOf(1L),
            db.queryAllElementIds(profile).toSet())
        scenario.onActivity { activity ->
            val original = elements(activity).single()
            assertEquals("Undo keeps the original key", 1L, original.elementId)
            assertEquals("Undo keeps original key X", originalKeyX, original.getElementCentralX())
            assertEquals("Undo keeps original key Y", originalKeyY, original.getElementCentralY())
            assertTrue("Toolbar must remain visible after undo", chromeShown(activity))
        }

        waitFor(scenario, "Redo did not become available after undo") { activity ->
            controllerOf(activity).canRedo() &&
                findShownByDescription(
                    activity.window.decorView,
                    activity.getString(R.string.crown_toolbar_redo)
                ).isEnabled
        }
        tapView(scenario) { activity ->
            findShownByDescription(
                activity.window.decorView,
                activity.getString(R.string.crown_toolbar_redo)
            )
        }
        waitFor(scenario, "Redo did not restore the dropped key") { activity ->
            val keys = elements(activity)
            keys.size == 2 && keys.any { it.elementId == createdId } &&
                controllerOf(activity).canUndo()
        }
        awaitFrame(scenario)
        scenario.onActivity { activity ->
            val restored = elements(activity).single { it.elementId == createdId }
            assertEquals("Redo restores actual drop X", createdX, restored.getElementCentralX())
            assertEquals("Redo restores actual drop Y", createdY, restored.getElementCentralY())
            assertSame("Redo focuses the restored key", restored,
                controllerOf(activity).getSelectedElement())
            assertTrue("Toolbar must remain visible after redo", chromeShown(activity))
        }
        assertEquals("DB after redo must contain both keys", setOf(1L, createdId),
            db.queryAllElementIds(profile).toSet())
    }

    @Test
    fun quickBindBarAvoidsSelectedBottomKeyAndRepositionsAfterRealBinding() = withEditor(
        buildElements = { profile ->
            listOf(
                keyInfo(profile, 1L, "k51", "W", ordinaryExtras),
                keyInfo(profile, 2L, "k29", "A", secondaryExtras)
            )
        }
    ) { scenario, db, profile ->
        waitFor(scenario, "Editor and both keys did not load") { activity ->
            val canvas = activity.findViewById<View>(R.id.layer_2_element)
            elements(activity).size == 2 && canvas.width > 0 && canvas.height > 0 &&
                chromeShown(activity)
        }
        awaitFrame(scenario)
        scenario.onActivity { activity ->
            val canvas = activity.findViewById<View>(R.id.layer_2_element)
            val first = elements(activity).single { it.elementId == 1L }
            val second = elements(activity).single { it.elementId == 2L }
            first.setElementCentralX(canvas.width / 2)
            first.setElementCentralY(canvas.height - first.getElementHeight() / 2)
            second.setElementCentralX(canvas.width / 8)
            second.setElementCentralY(canvas.height - second.getElementHeight() / 2)
            val controller = controllerOf(activity)
            controller.setDragEditEnabled(false)
            controller.setSelectedElement(null)
        }
        awaitFrame(scenario)
        waitFor(scenario, "Bottom keys did not lay out at computed positions") { activity ->
            val first = elements(activity).single { it.elementId == 1L }
            val second = elements(activity).single { it.elementId == 2L }
            first.width > 0 && second.width > 0 &&
                first.x == (first.getElementCentralX() - first.width / 2).toFloat() &&
                first.y == (first.getElementCentralY() - first.height / 2).toFloat() &&
                second.x == (second.getElementCentralX() - second.width / 2).toFloat() &&
                second.y == (second.getElementCentralY() - second.height / 2).toFloat()
        }

        val firstPoint = screenPoint(scenario, climbClickable = false) { activity ->
            elements(activity).single { it.elementId == 1L }
        }
        injectTap(firstPoint[0], firstPoint[1])
        waitFor(scenario, "Real tap did not select the bottom key") { activity ->
            controllerOf(activity).getSelectedElement()?.elementId == 1L
        }
        awaitFrame(scenario)

        tapView(scenario) { activity ->
            findShownTextView(
                activity.window.decorView,
                activity.getString(R.string.crown_toolbar_tap_bind)
            )
        }
        waitFor(scenario, "Quick Bind mode did not show its bar") { activity ->
            val bar = quickBindBar(activity)
            controllerOf(activity).isTapToBindMode() && bar.isShown &&
                views(bar).filterIsInstance<TextView>().any {
                    it.isShown && it.text == activity.getString(R.string.crown_quick_bind_exit)
                }
        }
        awaitFrame(scenario)
        waitFor(scenario, "Quick bind bar did not position around the selected bottom key") { activity ->
            val key = elements(activity).single { it.elementId == 1L }
            val bar = quickBindBar(activity)
            val inset = (16f * activity.resources.displayMetrics.density).toInt()
            bar.isShown && bar.width > 0 && bar.height > 0 &&
                !Rect.intersects(screenRect(bar), inflatedRect(key, inset))
        }

        var previousBarRect = Rect()
        scenario.onActivity { activity ->
            val key = elements(activity).single { it.elementId == 1L }
            val bar = quickBindBar(activity)
            val barRect = screenRect(bar)
            val keyRect = screenRect(key)
            val inset = (16f * activity.resources.displayMetrics.density).toInt()
            assertTrue("Quick bind bar must be attached and shown",
                bar.isAttachedToWindow && bar.isShown)
            assertTrue("Quick bind bar must have size", bar.width > 0 && bar.height > 0)
            assertRectWithinScreen(activity, barRect, "Quick bind bar")
            assertQuickBarPlacedBelowTopInset(activity, bar, barRect)
            assertFalse("Quick bar $barRect covers bottom key $keyRect",
                Rect.intersects(barRect, keyRect))
            assertFalse("Quick bar $barRect covers bottom key handles",
                Rect.intersects(barRect, inflatedRect(key, inset)))
            previousBarRect = Rect(barRect)
        }

        tapView(scenario) { activity ->
            val bar = quickBindBar(activity)
            views(bar).filterIsInstance<TextView>()
                .first { it.isShown && it.text.toString() == "D" }
        }
        waitFor(scenario, "Quick Bind did not bind D and advance selection") { activity ->
            val first = elements(activity).single { it.elementId == 1L }
            first.getPrimaryKeyValue() == "k32" &&
                controllerOf(activity).getSelectedElement()?.elementId == 2L
        }
        awaitFrame(scenario)
        waitFor(scenario, "Quick bind bar did not reposition for the newly selected key") { activity ->
            val key = elements(activity).single { it.elementId == 2L }
            val bar = quickBindBar(activity)
            val inset = (16f * activity.resources.displayMetrics.density).toInt()
            bar.isShown && bar.width > 0 && bar.height > 0 &&
                !Rect.intersects(screenRect(bar), inflatedRect(key, inset))
        }
        scenario.onActivity { activity ->
            val key = elements(activity).single { it.elementId == 2L }
            val bar = quickBindBar(activity)
            val barRect = screenRect(bar)
            val keyRect = screenRect(key)
            val inset = (16f * activity.resources.displayMetrics.density).toInt()
            assertRectWithinScreen(activity, barRect, "Repositioned quick bind bar")
            assertQuickBarPlacedBelowTopInset(activity, bar, barRect)
            assertFalse("Quick bar $barRect covers newly selected key $keyRect",
                Rect.intersects(barRect, keyRect))
            assertFalse("Quick bar $barRect covers newly selected key handles",
                Rect.intersects(barRect, inflatedRect(key, inset)))
            assertTrue("Quick bind bar must move when the selected key changes",
                barRect != previousBarRect)
        }

        tapView(scenario) { activity ->
            val bar = quickBindBar(activity)
            views(bar).filterIsInstance<TextView>().first {
                it.isShown && it.text == activity.getString(R.string.crown_quick_bind_exit)
            }
        }
        waitFor(scenario, "Exit did not close Quick Bind mode") { activity ->
            !controllerOf(activity).isTapToBindMode() && !quickBindBar(activity).isShown
        }
        assertEquals("k32",
            db.queryElementAttribute(profile, 1L, Element.COLUMN_STRING_ELEMENT_VALUE))
        assertEquals("k29",
            db.queryElementAttribute(profile, 2L, Element.COLUMN_STRING_ELEMENT_VALUE))
    }

    private fun dbCentralInt(
        db: SuperConfigDatabaseHelper,
        profileId: Long,
        elementId: Long,
        column: String
    ): Int = (db.queryElementAttribute(profileId, elementId, column) as Number).toInt()

    @Test
    fun fullScreenMoveSingleSelectDragsDefersDbToggleSpeedAndUndoes() = withEditor(
        buildElements = { profile ->
            listOf(keyInfo(profile, 1L, "k51", "W", ordinaryExtras))
        }
    ) { scenario, db, profile ->
        waitFor(scenario, "Editor and key did not load") { activity ->
            val canvas = activity.findViewById<View>(R.id.layer_2_element)
            elements(activity).size == 1 && canvas.width > 0 && canvas.height > 0 &&
                chromeShown(activity)
        }
        awaitFrame(scenario)

        // Select key 1 by real tap
        val keyPoint = screenPoint(scenario, climbClickable = false) { activity ->
            elements(activity).single { it.elementId == 1L }
        }
        injectTap(keyPoint[0], keyPoint[1])
        waitFor(scenario, "Key 1 was not selected") { activity ->
            controllerOf(activity).getSelectedElement()?.elementId == 1L &&
                views(activity.window.decorView).filterIsInstance<TextView>().any {
                    it.isShown && it.text.toString() == activity.getString(R.string.crown_ctx_nudge)
                }
        }
        awaitFrame(scenario)

        var x0 = 0
        var y0 = 0
        var dragStartX = 0f
        var dragStartY = 0f
        scenario.onActivity { activity ->
            val el = elements(activity).single { it.elementId == 1L }
            x0 = el.getElementCentralX()
            y0 = el.getElementCentralY()
            val canvasRect = screenRect(activity.findViewById(R.id.layer_2_element))
            dragStartX = canvasRect.exactCenterX()
            dragStartY = canvasRect.exactCenterY()
        }
        val dbX0 = dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_X)
        val dbY0 = dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y)

        // Open full-screen Move mode via toolbar Move chip
        tapView(scenario) { activity ->
            findShownTextView(
                activity.window.decorView,
                activity.getString(R.string.crown_ctx_nudge)
            )
        }
        waitFor(scenario, "Move HUD did not appear") { activity ->
            views(activity.window.decorView).filterIsInstance<TextView>().any {
                it.isShown && it.text.toString() == "1x"
            } && views(activity.window.decorView).filterIsInstance<TextView>().any {
                it.isShown && it.text.toString() == activity.getString(R.string.crown_move_done)
            }
        }
        awaitFrame(scenario)

        // Drag at 1x speed: ACTION_DOWN -> ACTION_MOVE (hold before ACTION_UP to verify deferred DB write)
        val downTime1 = SystemClock.uptimeMillis()
        injectMotion(downTime1, downTime1, MotionEvent.ACTION_DOWN, dragStartX, dragStartY)
        injectMotion(downTime1, downTime1 + 25L, MotionEvent.ACTION_MOVE, dragStartX + 60f, dragStartY + 40f)
        waitFor(scenario, "Element did not move at 1x speed during drag") { activity ->
            val el = elements(activity).single { it.elementId == 1L }
            el.getElementCentralX() == x0 + 60 && el.getElementCentralY() == y0 + 40
        }
        assertEquals("DB X must not be written before ACTION_UP", dbX0,
            dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_X))
        assertEquals("DB Y must not be written before ACTION_UP", dbY0,
            dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y))

        // Release finger -> DB must now persist and commit 1 undo step
        injectMotion(downTime1, downTime1 + 60L, MotionEvent.ACTION_UP, dragStartX + 60f, dragStartY + 40f)
        waitFor(scenario, "Undo did not become available after Move ACTION_UP") { activity ->
            controllerOf(activity).canUndo()
        }
        assertEquals("DB X must persist after ACTION_UP", x0 + 60,
            dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_X))
        assertEquals("DB Y must persist after ACTION_UP", y0 + 40,
            dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y))

        // Toggle speed chip 1x -> 0.5x and drag again by raw (60, 40) -> half delta (30, 20)
        tapView(scenario) { activity ->
            findShownTextView(activity.window.decorView, "1x")
        }
        waitFor(scenario, "Speed chip did not switch to 0.5x") { activity ->
            views(activity.window.decorView).filterIsInstance<TextView>().any {
                it.isShown && it.text.toString() == "0.5x"
            }
        }
        val downTime2 = SystemClock.uptimeMillis()
        injectMotion(downTime2, downTime2, MotionEvent.ACTION_DOWN, dragStartX, dragStartY)
        injectMotion(downTime2, downTime2 + 25L, MotionEvent.ACTION_MOVE, dragStartX + 60f, dragStartY + 40f)
        injectMotion(downTime2, downTime2 + 60L, MotionEvent.ACTION_UP, dragStartX + 60f, dragStartY + 40f)
        waitFor(scenario, "Element did not move at 0.5x speed") { activity ->
            val el = elements(activity).single { it.elementId == 1L }
            el.getElementCentralX() == x0 + 90 && el.getElementCentralY() == y0 + 60
        }
        assertEquals("DB X must persist 0.5x drag", x0 + 90,
            dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_X))
        assertEquals("DB Y must persist 0.5x drag", y0 + 60,
            dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y))

        // Exit Move mode via Move HUD Done chip (not top toolbar Done which shares "Done" text)
        tapView(scenario) { activity ->
            val speedChip = findShownTextView(activity.window.decorView, "0.5x")
            findShownTextView(
                speedChip.parent as ViewGroup,
                activity.getString(R.string.crown_move_done)
            )
        }
        waitFor(scenario, "Move HUD did not hide after Done") { activity ->
            views(activity.window.decorView).filterIsInstance<TextView>().none {
                it.isShown && it.text.toString() == "0.5x"
            }
        }

        // Single-step undo restores 0.5x drag first, second undo restores 1x drag
        tapView(scenario) { activity ->
            findShownByDescription(
                activity.window.decorView,
                activity.getString(R.string.crown_toolbar_undo)
            )
        }
        waitFor(scenario, "First undo did not restore post-1x position") { activity ->
            val el = elements(activity).single { it.elementId == 1L }
            el.getElementCentralX() == x0 + 60 && el.getElementCentralY() == y0 + 40
        }
        tapView(scenario) { activity ->
            findShownByDescription(
                activity.window.decorView,
                activity.getString(R.string.crown_toolbar_undo)
            )
        }
        waitFor(scenario, "Second undo did not restore original position") { activity ->
            val el = elements(activity).single { it.elementId == 1L }
            el.getElementCentralX() == x0 && el.getElementCentralY() == y0
        }
        assertEquals("DB X after undo must match original snapshot", dbX0,
            dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_X))
        assertEquals("DB Y after undo must match original snapshot", dbY0,
            dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y))
    }

    @Test
    fun fullScreenMoveMultiSelectDragsBothDefersDbAndUndoesInOneStep() = withEditor(
        buildElements = { profile ->
            listOf(
                keyInfo(profile, 1L, "k51", "W", ordinaryExtras),
                keyInfo(profile, 2L, "k29", "A", secondaryExtras)
            )
        }
    ) { scenario, db, profile ->
        waitFor(scenario, "Editor and both keys did not load") { activity ->
            val canvas = activity.findViewById<View>(R.id.layer_2_element)
            elements(activity).size == 2 && canvas.width > 0 && canvas.height > 0 &&
                chromeShown(activity)
        }
        awaitFrame(scenario)

        var x1 = 0
        var y1 = 0
        var x2 = 0
        var y2 = 0
        var dragStartX = 0f
        var dragStartY = 0f
        scenario.onActivity { activity ->
            val controller = controllerOf(activity)
            val first = elements(activity).single { it.elementId == 1L }
            val second = elements(activity).single { it.elementId == 2L }
            x1 = first.getElementCentralX()
            y1 = first.getElementCentralY()
            x2 = second.getElementCentralX()
            y2 = second.getElementCentralY()
            val canvasRect = screenRect(activity.findViewById(R.id.layer_2_element))
            dragStartX = canvasRect.exactCenterX()
            dragStartY = canvasRect.exactCenterY()
            controller.toggleMultiSelectMode()
            controller.handleElementTapInEditMode(first)
            controller.handleElementTapInEditMode(second)
        }
        val dbX1 = dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_X)
        val dbY1 = dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y)
        val dbX2 = dbCentralInt(db, profile, 2L, Element.COLUMN_INT_ELEMENT_CENTRAL_X)
        val dbY2 = dbCentralInt(db, profile, 2L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y)

        waitFor(scenario, "Multi-select Move chip did not appear") { activity ->
            controllerOf(activity).getMultiSelectionCount() == 2 &&
                views(activity.window.decorView).filterIsInstance<TextView>().any {
                    it.isShown && it.text.toString() == activity.getString(R.string.crown_ctx_nudge)
                }
        }
        awaitFrame(scenario)

        tapView(scenario) { activity ->
            findShownTextView(
                activity.window.decorView,
                activity.getString(R.string.crown_ctx_nudge)
            )
        }
        waitFor(scenario, "Multi-select Move HUD did not appear") { activity ->
            views(activity.window.decorView).filterIsInstance<TextView>().any {
                it.isShown && it.text.toString() == "1x"
            } && views(activity.window.decorView).filterIsInstance<TextView>().any {
                it.isShown && it.text.toString() == activity.getString(R.string.crown_move_done)
            }
        }
        awaitFrame(scenario)

        // Drag both keys: verify deferred DB persistence before ACTION_UP
        val downTime = SystemClock.uptimeMillis()
        injectMotion(downTime, downTime, MotionEvent.ACTION_DOWN, dragStartX, dragStartY)
        injectMotion(downTime, downTime + 25L, MotionEvent.ACTION_MOVE, dragStartX + 50f, dragStartY + 30f)
        waitFor(scenario, "Both keys did not move together during multi-select drag") { activity ->
            val first = elements(activity).single { it.elementId == 1L }
            val second = elements(activity).single { it.elementId == 2L }
            first.getElementCentralX() == x1 + 50 && first.getElementCentralY() == y1 + 30 &&
                second.getElementCentralX() == x2 + 50 && second.getElementCentralY() == y2 + 30
        }
        assertEquals(dbX1, dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_X))
        assertEquals(dbY1, dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y))
        assertEquals(dbX2, dbCentralInt(db, profile, 2L, Element.COLUMN_INT_ELEMENT_CENTRAL_X))
        assertEquals(dbY2, dbCentralInt(db, profile, 2L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y))

        // Release finger -> both DB rows persist
        injectMotion(downTime, downTime + 60L, MotionEvent.ACTION_UP, dragStartX + 50f, dragStartY + 30f)
        waitFor(scenario, "Undo did not become available after multi-select Move ACTION_UP") { activity ->
            controllerOf(activity).canUndo()
        }
        assertEquals(x1 + 50, dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_X))
        assertEquals(y1 + 30, dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y))
        assertEquals(x2 + 50, dbCentralInt(db, profile, 2L, Element.COLUMN_INT_ELEMENT_CENTRAL_X))
        assertEquals(y2 + 30, dbCentralInt(db, profile, 2L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y))

        // Exit Move mode via Move HUD Done chip and undo both keys in a single step
        tapView(scenario) { activity ->
            val speedChip = findShownTextView(activity.window.decorView, "1x")
            findShownTextView(
                speedChip.parent as ViewGroup,
                activity.getString(R.string.crown_move_done)
            )
        }
        waitFor(scenario, "Multi-select Move HUD did not hide") { activity ->
            views(activity.window.decorView).filterIsInstance<TextView>().none {
                it.isShown && it.text.toString() == "1x"
            }
        }
        scenario.onActivity { activity ->
            val controller = controllerOf(activity)
            if (controller.isMultiSelectMode()) controller.toggleMultiSelectMode()
            assertTrue("Undo must be available before restoring", controller.canUndo())
            controller.undo()
        }
        waitFor(scenario, "Single undo did not restore both keys") { activity ->
            val first = elements(activity).single { it.elementId == 1L }
            val second = elements(activity).single { it.elementId == 2L }
            first.getElementCentralX() == x1 && first.getElementCentralY() == y1 &&
                second.getElementCentralX() == x2 && second.getElementCentralY() == y2
        }
        assertEquals(dbX1, dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_X))
        assertEquals(dbY1, dbCentralInt(db, profile, 1L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y))
        assertEquals(dbX2, dbCentralInt(db, profile, 2L, Element.COLUMN_INT_ELEMENT_CENTRAL_X))
        assertEquals(dbY2, dbCentralInt(db, profile, 2L, Element.COLUMN_INT_ELEMENT_CENTRAL_Y))
    }
}
