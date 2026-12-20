package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.allViews
import androidx.core.view.children
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.R
import com.limelight.binding.input.advance_setting.PageDeviceController
import com.limelight.binding.input.advance_setting.share.CrownProfileShareManager
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.preferences.CrownEditorActivity
import com.limelight.preferences.PreferenceConfiguration
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CrownContextsDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val slot = Element.COLUMN_STRING_ELEMENT_VALUE
    private val extras = Element.COLUMN_STRING_EXTRA_ATTRIBUTES
    private val sample = "按键层体验 · 瞄准技能与载具"

    private fun editor(combination: Boolean = false, switch: Boolean = false, joystick: Boolean = false, test: (ActivityScenario<CrownEditorActivity>, SuperConfigDatabaseHelper, Long) -> Unit) {
        val profile = -System.currentTimeMillis()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val language = PreferenceConfiguration.LANGUAGE_PREF_STRING
        val previous = prefs.getString(language, null)
        SuperConfigDatabaseHelper(context).use { db ->
            try {
                if (captureEnabled()) prefs.edit().putString(language, "zh-CN").apply()
                db.insertConfig(ContentValues().apply {
                    put("config_id", profile)
                    put("config_name", sample)
                    put("touch_enable", "true")
                })
                val keys = listOf("跳跃" to "k62", "瞄准" to "null", "技能" to "null", "载具" to "null", "锁定" to "null")
                val positions = listOf(.79 to .61, .16 to .61, .16 to .34, .82 to .29, .32 to .61)
                keys.forEachIndexed { i, (name, key) ->
                    val (x, y) = positions[i]
                    val template = if (combination && i == 0) DigitalCombineButton.getInitialInfo().apply {
                        put(Element.COLUMN_STRING_ELEMENT_UP_VALUE, "k45")
                    } else if (joystick && i == 0) DigitalMovableButton.getInitialInfo().apply {
                        put(Element.COLUMN_INT_ELEMENT_MODE, 1)
                    } else if (switch && i == 4) DigitalSwitchButton.getInitialInfo() else DigitalCommonButton.getInitialInfo()
                    db.insertElement(template.apply {
                        put("config_id", profile)
                        put("element_id", i + 1L)
                        put(Element.COLUMN_STRING_ELEMENT_TEXT, name)
                        put(slot, key)
                        put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, (1600 * x).toInt())
                        put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, (720 * y).toInt())
                        put(Element.COLUMN_INT_ELEMENT_WIDTH, 136)
                        put(Element.COLUMN_INT_ELEMENT_HEIGHT, 136)
                        put(extras, """{"refW":1600,"refH":720,"anchorX":$x,"anchorY":$y,"relW":0.19,"relH":0.19,"unknown":"keep"}""")
                    })
                }
                ActivityScenario.launch<CrownEditorActivity>(CrownEditorActivity.createIntent(context, profile)).use {
                    it.awaitEditorWindow()
                    test(it, db, profile)
                }
            } finally {
                if (captureEnabled()) prefs.edit().putString(language, previous).apply()
                db.deleteConfig(profile)
            }
        }
    }

    private fun CrownEditorActivity.controller(): ElementController {
        val first = findViewById<FrameLayout>(R.id.layer_2_element).children.filterIsInstance<Element>().first()
        return Element::class.java.getDeclaredField("elementController").apply { isAccessible = true }
            .get(first) as ElementController
    }

    private fun ElementController.sampleBindings(): CrownContexts {
        val base = contexts.setId
        val model = contexts.model.addLayer(base, "瞄准").addLayer(base, "技能").addLayer(base, "载具")
        val (aim, skill, car) = model.sets.first().layers
        return model.bind(1, base, aim.id, slot, CrownOverride("k59", "屏息"))
            .bind(1, base, skill.id, slot, CrownOverride("k31", "滑铲"))
            .bind(1, base, car.id, slot, CrownOverride("k51", "加速"))
            .bind(2, base, "", slot, CrownOverride("@hold:${aim.id}", "瞄准"))
            .bind(2, base, car.id, slot, CrownOverride("k47", "刹车"))
            .bind(3, base, "", slot, CrownOverride("@hold:${skill.id}", "技能"))
            .bind(3, base, car.id, slot, CrownOverride("k29", "左转"))
            .bind(5, base, "", slot, CrownOverride("@toggle:${aim.id}", "锁定"))
            .bind(5, base, car.id, slot, CrownOverride("k32", "右转"))
            .bind(4, base, "", slot, CrownOverride("@switch:${car.id}", "载具"))
            .bind(4, base, car.id, slot, CrownOverride("@switch:", "基础层"))
    }

    private fun ElementController.button(id: Long) = elements.single { it.elementId == id }

    private fun View.event(action: Int, down: Long = SystemClock.uptimeMillis()): Long {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, width / 2f, height / 2f, 0)
        try {
            assertTrue(onTouchEvent(event))
        } finally {
            event.recycle()
        }
        return down
    }

    private fun View.tap() = event(MotionEvent.ACTION_UP, event(MotionEvent.ACTION_DOWN))

    private fun ElementController.router(): CrownActionRouter {
        val delegate = ElementController::class.java.getDeclaredField("actionRouter\$delegate").apply { isAccessible = true }
        return (delegate.get(this) as Lazy<*>).value as CrownActionRouter
    }

    private fun ElementController.assertKeys(vararg keys: Int) {
        assertEquals(keys.map { it.toShort() }.toSet(), router().activeKeys.toSet())
    }

    private fun ElementController.invokeRectAction(name: String) {
        val method = ElementController::class.java.getDeclaredMethod(
            name,
            Float::class.javaPrimitiveType!!,
            Float::class.javaPrimitiveType!!,
            Float::class.javaPrimitiveType!!,
            Float::class.javaPrimitiveType!!
        ).apply { isAccessible = true }
        method.invoke(this, 0f, 0f, 3000f, 2000f)
    }

    private fun ElementController.pageDevice(): PageDeviceController =
        ElementController::class.java.getDeclaredField("pageDeviceController").apply { isAccessible = true }
            .get(this) as PageDeviceController

    private fun panelWindowWith(predicate: (View) -> Boolean): View =
        WindowInspector.getGlobalWindowViews().lastOrNull { window ->
            window.isShown && window.context.packageName == context.packageName &&
                window.allViews.any(predicate)
        } ?: throw AssertionError("Panel window was not found")

    private fun clickPanelAction(label: String) {
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            val root = panelWindowWith { it.contentDescription?.toString() == label || it.tag == label }
            val target = root.allViews.firstOrNull {
                it.isShown && (it.contentDescription?.toString() == label || it.tag == label)
            }
            assertTrue("Missing panel action $label", target?.performClick() == true)
        }
        instrumentation.waitForIdleSync()
    }

    private fun clickHiddenBaseRestoreChip() {
        val restorePrefix = context.getString(R.string.crown_ctx_panel_restore_desc_fmt, "")
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            val root = panelWindowWith {
                it.contentDescription?.toString()?.startsWith(restorePrefix) == true
            }
            val target = root.allViews.firstOrNull {
                it.isShown && it.contentDescription?.toString()?.startsWith(restorePrefix) == true
            }
            assertTrue("Missing hidden base restore chip", target?.performClick() == true)
        }
        instrumentation.waitForIdleSync()
    }

    @Test fun latchedToggleRespondsToEachTapAndClearsOnSetChange() = editor(switch = true) { scenario, _, _ ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertTrue(contexts.save(sampleBindings()))
                enterPlaytest()
                button(5).tap()
                assertEquals(1, contexts.activeLayers.size)
                button(5).tap()
                assertTrue(contexts.activeLayers.isEmpty())
                button(5).tap()
                button(4).tap()
                assertFalse(button(5).isPressed)
                assertEquals(listOf(contexts.model.sets.first().layers.last().id), contexts.activeLayers)
                button(5).tap()
                assertKeys(32)
                button(4).tap()
                assertKeys()
                assertTrue(contexts.activeLayers.isEmpty())
                assertFalse(button(5).isPressed)
            }
        }
    }

    @Test fun switchCancellationDoesNotInvertFutureTaps() = editor(switch = true) { scenario, _, _ ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertTrue(contexts.save(sampleBindings()))
                enterPlaytest()
                val key = button(5)
                val down = key.event(MotionEvent.ACTION_DOWN)
                assertEquals(1, contexts.activeLayers.size)
                key.event(MotionEvent.ACTION_CANCEL, down)
                assertFalse(key.isPressed)
                assertTrue("Cancelled switch left a locked layer", contexts.activeLayers.isEmpty())
                key.tap()
                assertTrue(key.isPressed)
                assertEquals(1, contexts.activeLayers.size)
                key.tap()
                assertTrue(contexts.activeLayers.isEmpty())
            }
        }
    }

    @Test fun setChangeCancelsForwardedJoystickTouchExactlyOnce() = editor(joystick = true) { scenario, _, _ ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertTrue(contexts.save(sampleBindings()))
                enterPlaytest()
                val key = button(1) as DigitalMovableButton
                val actions = mutableListOf<Int>()
                val times = mutableListOf<Long>()
                val positions = mutableListOf<Pair<Float, Float>>()
                var accept = true
                val target = DigitalMovableButton.JoystickTarget(activity.window.decorView) {
                    actions.add(it.actionMasked)
                    times.add(it.downTime)
                    positions.add(it.x to it.y)
                    accept
                }
                key.joystickTarget = { target }
                val first = key.event(MotionEvent.ACTION_DOWN)
                fun move(time: Long, delta: Float) {
                    val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE,
                        key.width / 2f + delta, key.height / 2f, 0)
                    try { key.onTouchEvent(event) } finally { event.recycle() }
                }
                move(first, 20f)
                assertKeys(62)
                button(4).tap()
                assertKeys()
                key.event(MotionEvent.ACTION_UP, first)
                cancelActiveInput()
                assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL), actions)
                assertEquals(listOf(first, first, first), times)
                assertEquals(positions[1], positions[2])
                assertEquals(20f, positions[1].first - positions[0].first, 0.01f)
                actions.clear()
                key.tap()
                cancelActiveInput()
                assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), actions)
                actions.clear()
                key.event(MotionEvent.ACTION_CANCEL, key.event(MotionEvent.ACTION_DOWN))
                cancelActiveInput()
                assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), actions)
                actions.clear()
                val outside = key.event(MotionEvent.ACTION_DOWN)
                move(outside, target.view.width.toFloat())
                move(outside, 10f)
                key.event(MotionEvent.ACTION_UP, outside)
                cancelActiveInput()
                assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), actions)
                actions.clear()
                accept = false
                key.event(MotionEvent.ACTION_DOWN)
                cancelActiveInput()
                assertEquals(listOf(MotionEvent.ACTION_DOWN), actions)
            }
        }
    }

    @Test fun exclusiveLayerSwitchInsideCombinationStopsRemainingSlots() = editor(combination = true) { scenario, _, _ ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val model = sampleBindings()
                val car = model.sets.first().layers.last().id
                val second = Element.COLUMN_STRING_ELEMENT_UP_VALUE
                assertTrue(contexts.save(model.bind(1, contexts.setId, "", slot, CrownOverride("@switch:$car", "切换"))
                    .bind(1, contexts.setId, car, second, CrownOverride("k33", "E"))))
                enterPlaytest()
                button(1).tap()
                assertEquals(listOf(car), contexts.activeLayers)
                assertKeys()
                val next = button(1).event(MotionEvent.ACTION_DOWN)
                assertKeys(51, 33)
                button(1).event(MotionEvent.ACTION_UP, next)
                assertKeys()
            }
        }
    }

    @Test fun disabledLayerBlocksFallbackAndExclusiveSwitchCancelsHeldMacro() = editor { scenario, _, _ ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val model = sampleBindings()
                val base = model.sets.first()
                val aim = base.layers[0].id
                val skill = base.layers[1].id
                val car = base.layers[2].id
                val macro = CrownBindingActions.encodeMacro(listOf(
                    CrownBindingActions.Step.Input("k45", true), CrownBindingActions.Step.Wait(5000),
                    CrownBindingActions.Step.Input("k46", true)
                ), hold = true)
                assertTrue(contexts.save(model
                    .bind(1, base.id, aim, slot, CrownOverride(macro, "持续宏"))
                    .bind(1, base.id, skill, slot, CrownOverride("null", "禁用"))))
                enterPlaytest()
                button(2).event(MotionEvent.ACTION_DOWN)
                val skillDown = button(3).event(MotionEvent.ACTION_DOWN)
                button(1).tap()
                assertKeys()
                assertTrue(router().macroExecutors.isEmpty())
                button(3).event(MotionEvent.ACTION_UP, skillDown)
                val held = button(1).event(MotionEvent.ACTION_DOWN)
                assertKeys(45)
                assertEquals(1, router().macroExecutors.size)
                button(4).tap()
                button(1).event(MotionEvent.ACTION_UP, held)
                assertKeys()
                assertTrue(router().macroExecutors.isEmpty())
                assertEquals(listOf(car), contexts.activeLayers)
                assertFalse(button(1).isPressed)
            }
        }
    }

    @Test fun threeFingerWindowDispatchDoesNotRearmOldKeysAfterSetChange() = editor { scenario, _, _ ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertTrue(contexts.save(sampleBindings()))
                enterPlaytest()
                val down = SystemClock.uptimeMillis()
                var frame = 0L
                fun send(action: Int, vararg ids: Long) {
                    val props = Array(ids.size) { i -> MotionEvent.PointerProperties().apply {
                        id = ids[i].toInt()
                        toolType = MotionEvent.TOOL_TYPE_FINGER
                    } }
                    val coords = Array(ids.size) { i -> MotionEvent.PointerCoords().apply {
                        val target = button(ids[i])
                        val origin = IntArray(2).also { target.getLocationInWindow(it) }
                        x = origin[0] + target.width / 2f
                        y = origin[1] + target.height / 2f
                        pressure = 1f
                        size = 1f
                    } }
                    val event = MotionEvent.obtain(down, down + frame++, action, ids.size, props, coords,
                        0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
                    try { activity.window.decorView.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                val shift = MotionEvent.ACTION_POINTER_INDEX_SHIFT
                send(MotionEvent.ACTION_DOWN, 2)
                send(MotionEvent.ACTION_POINTER_DOWN or (1 shl shift), 2, 1)
                assertKeys(59)
                send(MotionEvent.ACTION_POINTER_DOWN or (2 shl shift), 2, 1, 4)
                assertEquals(listOf(contexts.model.sets.first().layers.last().id), contexts.activeLayers)
                assertKeys()
                send(MotionEvent.ACTION_POINTER_UP or (2 shl shift), 2, 1, 4)
                send(MotionEvent.ACTION_MOVE, 2, 1)
                send(MotionEvent.ACTION_POINTER_UP, 2, 1)
                send(MotionEvent.ACTION_UP, 1)
                assertKeys()
                send(MotionEvent.ACTION_DOWN, 1)
                assertKeys(51)
                send(MotionEvent.ACTION_UP, 1)
                assertKeys()
            }
        }
    }

    @Test fun heldTargetsSurviveLayerReorderingAndSetSwitchClearsOldTouches() = editor { scenario, db, profile ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertTrue(contexts.save(sampleBindings()))
                val persisted = db.exportConfig(profile)
                enterPlaytest()
                val aim = button(2).event(MotionEvent.ACTION_DOWN)
                val jump = button(1).event(MotionEvent.ACTION_DOWN)
                assertKeys(59)
                val skill = button(3).event(MotionEvent.ACTION_DOWN)
                button(2).event(MotionEvent.ACTION_UP, aim)
                assertKeys(59)
                button(1).event(MotionEvent.ACTION_UP, jump)
                assertKeys()
                val slide = button(1).event(MotionEvent.ACTION_DOWN)
                assertKeys(31)
                button(3).event(MotionEvent.ACTION_CANCEL, skill)
                assertTrue(contexts.activeLayers.isEmpty())
                button(1).event(MotionEvent.ACTION_UP, slide)
                assertKeys()
                button(5).tap()
                val held = button(2).event(MotionEvent.ACTION_DOWN)
                button(2).event(MotionEvent.ACTION_UP, held)
                assertEquals(1, contexts.activeLayers.size)
                val old = button(1).event(MotionEvent.ACTION_DOWN)
                assertKeys(59)
                button(4).tap()
                assertKeys()
                assertEquals(listOf(contexts.model.sets.first().layers.last().id), contexts.activeLayers)
                val fresh = button(1).event(MotionEvent.ACTION_DOWN, old + 10)
                button(1).event(MotionEvent.ACTION_UP, old)
                assertKeys(51)
                button(1).event(MotionEvent.ACTION_UP, fresh)
                assertKeys()
                button(4).tap()
                button(5).tap()
                cancelActiveInput()
                assertTrue(contexts.activeLayers.isEmpty())
                exitPlaytest()
                assertEquals(persisted, db.exportConfig(profile))
            }
        }
    }

    @Test fun historyCopyReloadAndNewProfilePreserveLocalSlots() = editor { scenario, db, profile ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val model = sampleBindings()
                assertTrue(contexts.save(model))
                assertEquals(model.encode(1), button(1).crownExtraString(CrownContexts.EXTRA))
                undo()
                assertTrue(contexts.model.sets.first().layers.isEmpty())
                redo()
                assertEquals(model, contexts.model)
                val car = model.sets.first().layers.last().id
                contexts.setEditingLayer(car)
                setSelectedElement(button(1))
                applyQuickKeyToSelected("k32", "D")
                assertEquals("k32", contexts.resolve(button(1), slot)?.tag)
                assertEquals("k62", db.queryElementAttribute(profile, 1, slot))
                undo()
                assertEquals("k51", contexts.resolve(button(1), slot)?.tag)
                setSelectedElement(button(1))
                toggleMultiSelectMode()
                handleElementTapInEditMode(button(2))
                applyQuickFillToSelection(listOf("k33" to "E"))
                assertEquals("k33", contexts.resolve(button(1), slot)?.tag)
                assertEquals("k33", contexts.resolve(button(2), slot)?.tag)
                toggleMultiSelectMode()
                undo()
                assertEquals(model, contexts.model)
                contexts.resetEditingLayer()
                duplicateElement(button(1))
                val copy = elements.single { it.elementId!! > 5L }
                assertEquals("k51", contexts.model.resolve(copy.elementId!!, contexts.setId, listOf(car), slot)?.tag)
                undo()
                assertEquals(5, elements.size)
                button(1).persistCrownLayoutExtras()
                loadAllElement(profile)
                assertEquals(model, contexts.model)
            }
        }
        val bundle = CrownProfileShareManager.createBundle(sample, db.exportConfig(profile),
            CrownProfileShareManager.ExportMetadata("com.limelight.crown", 121531022L, "12.18.11",
                CrownProfileShareManager.LayoutBasis(1600, 720, 270, 1.6875f, "landscape")))
        val payload = CrownProfileShareManager.payloadForInstallAsNew(CrownProfileShareManager.parseImportText(bundle))
        val before = db.queryAllConfigIds().toSet()
        assertEquals(0, db.importConfig(payload))
        val imported = (db.queryAllConfigIds().toSet() - before).single()
        try {
            val ids = db.queryAllElementIds(imported)
            val rows = ids.associateWith { id ->
                val data = JSONObject(db.queryElementAttribute(imported, id, extras) as String)
                assertEquals("keep", data.getString("unknown"))
                data.getString(CrownContexts.EXTRA)
            }
            val model = CrownContexts.decode(rows)
            val jump = ids.single { db.queryElementAttribute(imported, it, slot) == "k62" }
            val car = model.sets.first().layers.last().id
            assertEquals("k51", model.resolve(jump, model.sets.first().id, listOf(car), slot)?.tag)
            if (captureEnabled()) context.filesDir.resolve("contexts.crown.json").writeText(bundle)
        } finally {
            db.deleteConfig(imported)
        }
    }

    private fun captureEnabled() = InstrumentationRegistry.getArguments().getString("crownPreview") == "1"

    private fun capture(name: String) {
        if (!captureEnabled()) return
        instrumentation.waitForIdleSync()
        SystemClock.sleep(300)
        val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            context.filesDir.resolve("$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            image.recycle()
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun manageAndBindThroughPanelDialogs() = editor { scenario, _, _ ->
        val layerKindDesc = context.getString(R.string.crown_ctx_layer_kind)
        scenario.onActivity { activity ->
            val controller = activity.controller()
            controller.setSelectedElement(controller.button(1))
            assertTrue(activity.window.decorView.allViews.single { it.contentDescription == layerKindDesc }.performClick())
        }
        fun click(label: String, name: String? = null) {
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val root = WindowInspector.getGlobalWindowViews().last { it.isShown && it.context.packageName == context.packageName }
                if (name != null) root.allViews.filterIsInstance<EditText>().single().setText(name)
                val target = root.allViews.firstOrNull { it.isShown && (it.contentDescription == label || it.tag == label) }
                assertTrue("Missing dialog action $label", target?.performClick() == true)
            }
        }
        click(context.getString(R.string.crown_ctx_panel_new_layer_desc))
        click(context.getString(R.string.crown_ctx_dialog_create), "临时")
        click(context.getString(R.string.crown_ctx_panel_rename_desc))
        click(context.getString(R.string.crown_ctx_dialog_save), "瞄准")
        scenario.onActivity { activity ->
            val session = activity.controller().contexts
            val layer = session.model.sets.first().layers.single()
            assertEquals("瞄准", layer.name)
            assertEquals(layer.id, session.editingLayerId)
        }
        click(context.getString(R.string.crown_ctx_panel_edit_base_desc))
        scenario.onActivity { activity ->
            assertEquals("", activity.controller().contexts.editingLayerId)
        }
        click(context.getString(R.string.crown_ctx_panel_edit_layer_desc_fmt, "瞄准"))
        click(context.getString(R.string.crown_ctx_panel_delete_desc))
        click(context.getString(R.string.crown_ctx_dialog_delete_confirm))
        scenario.onActivity { activity ->
            val session = activity.controller().contexts
            assertTrue(session.model.sets.first().layers.isEmpty())
            assertTrue(session.activeLayers.isEmpty())
            assertEquals("", session.editingLayerId)
        }
        click(context.getString(R.string.crown_ctx_panel_close_desc))
        scenario.awaitEditorWindow()
        scenario.onActivity { assertEquals(CrownContexts(), it.controller().contexts.model) }
    }

    @Test fun keyLayerOwnedElementsVisibilityHideAndExclusiveSwitchWithKey() = editor { scenario, _, _ ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val base = contexts.setId
                val withBag = contexts.model.addLayer(base, "背包")
                val bagId = withBag.sets.first().layers.single().id
                assertTrue(contexts.save(withBag))

                // Switch editor to "背包" layer: add a layer-owned button and hide a base button via delete protection.
                contexts.setEditingLayer(bagId)
                assertEquals(bagId, contexts.editingLayerId)
                val owned = addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "关闭背包")
                    put(slot, "k1")
                })
                assertEquals(bagId, contexts.model.ownerLayer(owned.elementId!!))
                assertEquals(View.VISIBLE, owned.visibility)

                // Deleting a base-layer button in a non-base layer hides it in that layer instead of deleting it.
                deleteElementWithHistory(button(1))
                assertTrue("Base element should not be deleted", elements.any { it.elementId == 1L })
                assertTrue(contexts.model.isHiddenInLayer(1L, bagId))
                assertEquals(View.INVISIBLE, button(1).visibility)

                // Switching back to base layer restores base button and hides layer-owned button.
                contexts.setEditingLayer("")
                assertEquals(View.VISIBLE, button(1).visibility)
                assertEquals(View.INVISIBLE, owned.visibility)

                // Bind @switch:<bagId>|k48 on button(4) and @switch: on owned button.
                val wired = contexts.model
                    .bind(4L, base, "", slot, CrownOverride(CrownContexts.encodeLayerAction("@switch:", bagId, "k48"), "背包 + B"))
                    .bind(owned.elementId!!, base, bagId, slot, CrownOverride("@switch:", "基础层"))
                assertTrue(contexts.save(wired))

                // Playtest: press button(4) -> switches to bagId and sends k48; release -> releases k48, stays in bagId.
                enterPlaytest()
                assertEquals(View.VISIBLE, button(1).visibility)
                assertEquals(View.INVISIBLE, owned.visibility)
                val down4 = button(4).event(MotionEvent.ACTION_DOWN)
                assertEquals(listOf(bagId), contexts.activeLayers)
                assertEquals(View.INVISIBLE, button(1).visibility)
                assertEquals(View.VISIBLE, owned.visibility)
                assertKeys(48)
                button(4).event(MotionEvent.ACTION_UP, down4)
                assertKeys()
                assertEquals(listOf(bagId), contexts.activeLayers)

                // Tap owned button -> exclusively switches back to base layer.
                owned.tap()
                assertTrue(contexts.activeLayers.isEmpty())
                assertEquals(View.VISIBLE, button(1).visibility)
                assertEquals(View.INVISIBLE, owned.visibility)

                // Exit playtest and delete the layer -> removes owned element in one undoable transaction.
                exitPlaytest()
                assertTrue(deleteActionLayer(bagId))
                assertFalse(elements.any { it.elementId == owned.elementId })
                assertTrue(contexts.model.sets.first().layers.isEmpty())
                undo()
                assertTrue(elements.any { it.elementId == owned.elementId })
                assertEquals(1, contexts.model.sets.first().layers.size)
            }
        }
    }

    @Test fun actionSetOpensFromToolbarAndPlaytestShowsLiveLayer() = editor { scenario, _, _ ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertTrue(contexts.save(sampleBindings()))
                setSelectedElement(button(1))
            }
        }
        capture("contexts-toolbar")
        val layerKindDesc = context.getString(R.string.crown_ctx_layer_kind)
        val baseLayerName = context.getString(R.string.crown_ctx_base_layer)
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val chips = arrayListOf<View>()
                activity.window.decorView.findViewsWithText(chips, layerKindDesc, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                assertTrue(chips.single { it.isShown }.performClick())
            }
        }
        capture("contexts-editor")
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            val root = WindowInspector.getGlobalWindowViews().last { it.isShown && it.context.packageName == context.packageName }
            assertTrue(root.allViews.filterIsInstance<TextView>().any { it.isShown && it.text.toString().contains(baseLayerName) })
        }
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        scenario.awaitEditorWindow()
        scenario.onActivity { activity ->
            with(activity.controller()) {
                enterPlaytest()
                button(2).event(MotionEvent.ACTION_DOWN)
                assertEquals("k59", contexts.resolve(button(1), slot)?.tag)
            }
        }
        capture("contexts-aim")
        scenario.onActivity { activity ->
            assertTrue(activity.window.decorView.allViews.filterIsInstance<TextView>().any {
                it.isShown && it.text.toString() == "瞄准"
            })
            with(activity.controller()) {
                button(4).tap()
                assertEquals("k51", contexts.resolve(button(1), slot)?.tag)
            }
        }
        capture("contexts-car")
    }

    @Test fun marqueeSelectAllDeleteAndStyleBrushIsolateOtherLayers() = editor { scenario, _, _ ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val base = contexts.setId
                assertTrue(contexts.save(contexts.model.addLayer(base, "A").addLayer(base, "B")))
                val layers = contexts.model.sets.first().layers
                val layerA = layers.single { it.name == "A" }.id
                val layerB = layers.single { it.name == "B" }.id
                contexts.setEditingLayer(layerA)
                val ownedA = addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "A键")
                    put(slot, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 500)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 500)
                })
                contexts.setEditingLayer(layerB)
                val ownedB = addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "B键")
                    put(slot, "k46")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 500)
                })
                val ownedAId = ownedA.elementId!!
                val ownedBId = ownedB.elementId!!
                contexts.setEditingLayer(layerA)
                assertEquals(layerA, contexts.model.ownerLayer(ownedAId))
                assertEquals(layerB, contexts.model.ownerLayer(ownedBId))
                assertEquals(View.INVISIBLE, ownedB.visibility)

                invokeRectAction("selectElementsInRect")
                val selected = elements.filter { isInMultiSelection(it) }
                assertTrue(selected.isNotEmpty())
                assertTrue(selected.all { it.visibility == View.VISIBLE })
                assertTrue(selected.any { it.elementId == ownedAId })
                assertTrue(selected.none { it.elementId == ownedBId })
                assertEquals(selected.size, getMultiSelectionCount())

                deleteMultiSelection()
                assertNull(findElementById(ownedAId))
                assertFalse(elements.any { it.elementId == ownedAId })
                assertNotNull(findElementById(1L))
                assertEquals(View.INVISIBLE, button(1).visibility)
                assertTrue(contexts.model.isHiddenInLayer(1L, layerA))
                assertNotNull(findElementById(ownedBId))

                contexts.setEditingLayer(layerB)
                assertEquals(View.VISIBLE, findElementById(ownedBId)!!.visibility)
                contexts.setEditingLayer(layerA)
                assertEquals(View.INVISIBLE, button(1).visibility)

                undo()
                val restoredA = findElementById(ownedAId)
                assertNotNull(restoredA)
                assertEquals(View.VISIBLE, restoredA!!.visibility)
                assertEquals(View.VISIBLE, button(1).visibility)

                val baseIds = listOf(1L, 2L, 3L, 4L, 5L)
                val baseStyles = baseIds.associateWith { findElementById(it)!!.getCrownStyle() }
                val otherStyle = findElementById(ownedBId)!!.getCrownStyle()
                val brush = CrownElementStyle(
                    normalColor = 0xFFFF0000.toInt(),
                    pressedColor = 0xFF00FF00.toInt(),
                    backgroundColor = 0xFF0000FF.toInt(),
                    normalTextColor = 0xFFFFFFFF.toInt(),
                    pressedTextColor = 0xFFFFFF00.toInt(),
                    radius = 33,
                    thick = 9,
                    textSizePercent = 77
                )
                restoredA.applyCrownStyle(brush)
                restoredA.updatePage()
                restoredA.save()
                toggleStyleBrushFrom(restoredA)
                assertTrue(isStyleBrushArmed())

                invokeRectAction("applyArmedStyleInRect")
                for ((id, expected) in baseStyles) {
                    assertEquals("Base $id style must not be brushed", expected, findElementById(id)!!.getCrownStyle())
                }
                assertEquals("B layer key style must not be brushed",
                    otherStyle, findElementById(ownedBId)!!.getCrownStyle())

                handleElementTapInEditMode(button(1))
                for ((id, expected) in baseStyles) {
                    assertEquals("Base $id style must ignore brush tap", expected, findElementById(id)!!.getCrownStyle())
                }
                assertEquals("B layer key style must ignore brush tap",
                    otherStyle, findElementById(ownedBId)!!.getCrownStyle())
            }
        }
    }

    @Test fun originalColumnLayerActionsAndSelfHidingTriggerDoNotStickOrCancel() = editor { scenario, _, _ ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val base = contexts.setId
                assertTrue(contexts.save(contexts.model.addLayer(base, "战斗").addLayer(base, "背包")))
                val layers = contexts.model.sets.first().layers
                val layerA = layers.single { it.name == "战斗" }.id
                val layerB = layers.single { it.name == "背包" }.id

                button(1).bindPrimaryKey("@hold:$layerA", "")
                button(2).bindPrimaryKey("@toggle:$layerB", "")
                button(3).bindPrimaryKey("@switch:$layerA", "")
                button(4).bindPrimaryKey("@switch:", "")
                assertTrue(contexts.model.overrides.isEmpty())

                enterPlaytest()
                val holdDown = button(1).event(MotionEvent.ACTION_DOWN)
                assertEquals(listOf(layerA), contexts.activeLayers)
                button(1).event(MotionEvent.ACTION_UP, holdDown)
                assertTrue(contexts.activeLayers.isEmpty())

                button(2).tap()
                assertEquals(listOf(layerB), contexts.activeLayers)
                button(3).tap()
                assertEquals(listOf(layerA), contexts.activeLayers)
                button(4).tap()
                assertTrue(contexts.activeLayers.isEmpty())
                exitPlaytest()

                button(2).bindPrimaryKey(CrownContexts.encodeLayerAction("@switch:", layerA, "k48"), "")
                button(3).bindPrimaryKey(CrownContexts.encodeLayerAction("@hold:", layerA, "k51"), "")
                button(5).bindPrimaryKey(CrownContexts.encodeLayerAction("@toggle:", layerA, "k52"), "")
                var hidden = contexts.model
                for (id in listOf(2L, 3L, 5L)) {
                    hidden = hidden.setHiddenInLayer(id, base, layerA, true)
                }
                assertTrue(contexts.save(hidden))

                enterPlaytest()

                val down2 = button(2).event(MotionEvent.ACTION_DOWN)
                assertEquals(listOf(layerA), contexts.activeLayers)
                assertEquals(View.INVISIBLE, button(2).visibility)
                assertKeys(48)
                button(2).event(MotionEvent.ACTION_UP, down2)
                assertKeys()
                assertEquals(listOf(layerA), contexts.activeLayers)

                button(4).tap()
                assertTrue(contexts.activeLayers.isEmpty())
                assertEquals(View.VISIBLE, button(2).visibility)

                val again2 = button(2).event(MotionEvent.ACTION_DOWN)
                assertEquals(listOf(layerA), contexts.activeLayers)
                assertEquals(View.INVISIBLE, button(2).visibility)
                assertKeys(48)
                button(2).event(MotionEvent.ACTION_UP, again2)
                assertKeys()
                assertEquals(listOf(layerA), contexts.activeLayers)

                button(4).tap()
                assertTrue(contexts.activeLayers.isEmpty())
                assertEquals(View.VISIBLE, button(3).visibility)

                val down3 = button(3).event(MotionEvent.ACTION_DOWN)
                assertEquals(listOf(layerA), contexts.activeLayers)
                assertEquals(View.INVISIBLE, button(3).visibility)
                assertKeys(51)
                button(3).event(MotionEvent.ACTION_UP, down3)
                assertKeys()
                assertTrue(contexts.activeLayers.isEmpty())
                assertEquals(View.VISIBLE, button(3).visibility)

                val down5 = button(5).event(MotionEvent.ACTION_DOWN)
                assertEquals(listOf(layerA), contexts.activeLayers)
                assertEquals(View.INVISIBLE, button(5).visibility)
                assertKeys(52)
                button(5).event(MotionEvent.ACTION_UP, down5)
                assertKeys()
                assertEquals(listOf(layerA), contexts.activeLayers)
                assertEquals(View.INVISIBLE, button(5).visibility)
            }
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun panelPreviewButtonsSwitchCanvasAndCloseRestoresEditingLayer() = editor { scenario, _, _ ->
        var layerA = ""
        var layerB = ""
        var ownedAId = 0L
        var ownedBId = 0L
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val base = contexts.setId
                assertTrue(contexts.save(contexts.model.addLayer(base, "A").addLayer(base, "B")))
                val layers = contexts.model.sets.first().layers
                layerA = layers.single { it.name == "A" }.id
                layerB = layers.single { it.name == "B" }.id
                contexts.setEditingLayer(layerA)
                ownedAId = addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "A键")
                    put(slot, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 500)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 500)
                }).elementId!!
                contexts.setEditingLayer(layerB)
                ownedBId = addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "B键")
                    put(slot, "k46")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 500)
                }).elementId!!
                contexts.setEditingLayer(layerA)
                deleteElementWithHistory(button(1))
                assertEquals(View.INVISIBLE, button(1).visibility)
                setSelectedElement(button(2))
            }
        }
        val layerKindDesc = context.getString(R.string.crown_ctx_layer_kind)
        scenario.onActivity { activity ->
            val chips = arrayListOf<View>()
            activity.window.decorView.findViewsWithText(chips, layerKindDesc, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            assertTrue(chips.first { it.isShown }.performClick())
        }
        instrumentation.waitForIdleSync()

        clickPanelAction(context.getString(R.string.crown_ctx_panel_exclusive_base_desc))
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertTrue(contexts.isPreviewing)
                assertTrue(contexts.activeLayers.isEmpty())
                assertEquals(View.VISIBLE, button(1).visibility)
                assertEquals(View.INVISIBLE, findElementById(ownedAId)!!.visibility)
            }
        }

        clickPanelAction(context.getString(R.string.crown_ctx_panel_toggle_desc_fmt, "B"))
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertEquals(listOf(layerB), contexts.activeLayers)
                assertEquals(View.VISIBLE, findElementById(ownedBId)!!.visibility)
                assertEquals(View.INVISIBLE, findElementById(ownedAId)!!.visibility)
            }
        }

        val holdLayerADesc = context.getString(R.string.crown_ctx_panel_hold_desc_fmt, "A")
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val root = panelWindowWith { it.contentDescription?.toString() == holdLayerADesc }
                val hold = root.allViews.first { it.contentDescription?.toString() == holdLayerADesc }
                val down = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(),
                    MotionEvent.ACTION_DOWN, hold.width / 2f, hold.height / 2f, 0)
                try {
                    assertTrue(hold.dispatchTouchEvent(down))
                } finally {
                    down.recycle()
                }
                assertTrue(layerA in contexts.activeLayers)
                assertEquals(View.VISIBLE, findElementById(ownedAId)!!.visibility)
                val up = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(),
                    MotionEvent.ACTION_UP, hold.width / 2f, hold.height / 2f, 0)
                try {
                    assertTrue(hold.dispatchTouchEvent(up))
                } finally {
                    up.recycle()
                }
                assertEquals(listOf(layerB), contexts.activeLayers)
                assertEquals(View.VISIBLE, findElementById(ownedBId)!!.visibility)
                assertEquals(View.INVISIBLE, findElementById(ownedAId)!!.visibility)
            }
        }

        clickPanelAction(context.getString(R.string.crown_ctx_panel_exclusive_layer_desc_fmt, "A"))
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertTrue(contexts.isPreviewing)
                assertEquals(listOf(layerA), contexts.activeLayers)
                assertEquals(View.VISIBLE, findElementById(ownedAId)!!.visibility)
                assertEquals(View.INVISIBLE, findElementById(ownedBId)!!.visibility)
            }
        }

        clickPanelAction(context.getString(R.string.crown_ctx_panel_close_desc))
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertFalse(contexts.isPreviewing)
                assertTrue(contexts.activeLayers.isEmpty())
                assertEquals(layerA, contexts.editingLayerId)
                assertEquals(View.VISIBLE, findElementById(ownedAId)!!.visibility)
                assertEquals(View.INVISIBLE, button(1).visibility)
            }
        }
    }

    @Test fun inheritedInspectorMultiSlotOverrideFooterLockAndTrackpadDisabledState() = editor(combination = true) { scenario, _, _ ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val base = contexts.setId
                assertTrue(contexts.save(contexts.model.addLayer(base, "A")))
                val layerA = contexts.model.sets.first().layers.single().id
                contexts.setEditingLayer(layerA)
                val combine = button(1)
                setSelectedElement(combine)
                val page = combine.getInfoPage()
                toggleInfoPage(page)
                page.endAnimator()

                val card = page.findViewWithTag<View>("crown_inspector_layer_override")
                assertNotNull("Inherited inspector must show the layer override card", card)
                val rebindSuffix = context.getString(R.string.crown_ctx_action_rebind_slot_fmt, "")
                val key2RebindDesc = context.getString(
                    R.string.crown_ctx_action_rebind_slot_fmt,
                    context.getString(R.string.crown_ctx_slot_key_2)
                )
                val keyButtons = card!!.allViews.filterIsInstance<TextView>()
                    .filter { it.contentDescription?.toString()?.endsWith(rebindSuffix) == true }
                assertEquals("Combine override card must expose all five slots", 5, keyButtons.count())
                assertTrue(card.allViews.filterIsInstance<TextView>()
                    .any { it.contentDescription?.toString() == key2RebindDesc })

                val actionBar = page.findViewWithTag<View>("crown_detail_action_bar") as ViewGroup
                val autoColor = actionBar.findViewWithTag<View>("crown_action_auto_color")
                assertNotNull("Auto color footer action must exist", autoColor)
                assertEquals(View.GONE, autoColor!!.visibility)
                assertFalse(autoColor.isEnabled)
                val copy = actionBar.findViewWithTag<View>("crown_action_copy")
                assertNotNull("Copy footer action must exist", copy)
                assertEquals(View.GONE, copy!!.visibility)
                assertFalse(copy.isEnabled)
                val delete = actionBar.findViewWithTag<View>("crown_action_delete") as ViewGroup
                assertEquals(context.getString(R.string.crown_ctx_hide_in_layer), (delete.getChildAt(0) as TextView).text.toString())

                val overrideButton = card.allViews.filterIsInstance<TextView>()
                    .single { it.contentDescription?.toString() == key2RebindDesc }
                assertTrue(overrideButton.performClick())
                assertTrue(CrownUnifiedActionPicker.isShowing())
                val host = activity.findViewById<FrameLayout>(R.id.advance_setting_view)
                val modal = host.getChildAt(host.childCount - 1)
                assertTrue(modal.findViewWithTag<View>("k33").performClick())
                assertFalse(CrownUnifiedActionPicker.isShowing())
                assertEquals("k33", contexts.model.get(1L, base, layerA,
                    Element.COLUMN_STRING_ELEMENT_UP_VALUE)?.tag)
                assertNull(contexts.model.get(1L, base, layerA, slot))
                assertEquals("k33", contexts.resolveForEditingLayer(combine,
                    Element.COLUMN_STRING_ELEMENT_UP_VALUE)?.tag)
                assertNull(contexts.resolveForEditingLayer(combine, slot))

                contexts.setEditingLayer("")
                val trackpad = addElement(DigitalMovableButton.getInitialInfo().apply {
                    put(Element.COLUMN_INT_ELEMENT_MODE, 2)
                    val extrasJson = JSONObject(getAsString(Element.COLUMN_STRING_EXTRA_ATTRIBUTES)!!)
                        .put("isTrackpadMode", true)
                    put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, extrasJson.toString())
                    put(slot, "m1")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 800)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 360)
                })
                setSelectedElement(trackpad)
                val trackpadPage = trackpad.getInfoPage()
                toggleInfoPage(trackpadPage)
                trackpadPage.endAnimator()
                val valueView = trackpadPage.findViewById<TextView>(R.id.page_digital_movable_button_value)
                assertFalse("Trackpad key value must stay disabled", valueView.isEnabled)
            }
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun groupButtonLayerHideSurvivesModeSwitchAndRestoresInPanel() = editor { scenario, _, _ ->
        var groupId = 0L
        var layerA = ""
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val group = addElement(GroupButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "分组")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "-1")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 800)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 360)
                }) as GroupButton
                groupId = group.elementId!!
                val base = contexts.setId
                assertTrue(contexts.save(contexts.model.addLayer(base, "A")))
                layerA = contexts.model.sets.first().layers.single().id
                contexts.setEditingLayer(layerA)
                deleteElementWithHistory(group)
                val live = findElementById(groupId)
                assertNotNull("Deleting a base GroupButton in a layer must hide it", live)
                assertTrue(contexts.model.isHiddenInLayer(groupId, layerA))
                assertEquals(View.INVISIBLE, live!!.visibility)

                enterPlaytest()
                exitPlaytest()
                contexts.setEditingLayer(layerA)
                assertEquals(View.INVISIBLE, findElementById(groupId)!!.visibility)

                enterPlaytest()
                contexts.setEditingLayer(layerA)
                exitPlaytest()
                contexts.setEditingLayer(layerA)
                assertEquals(View.INVISIBLE, findElementById(groupId)!!.visibility)

                setSelectedElement(button(2))
            }
        }
        val layerKindDesc = context.getString(R.string.crown_ctx_layer_kind)
        scenario.onActivity { activity ->
            val chips = arrayListOf<View>()
            activity.window.decorView.findViewsWithText(chips, layerKindDesc, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            assertTrue(chips.first { it.isShown }.performClick())
        }
        instrumentation.waitForIdleSync()
        clickHiddenBaseRestoreChip()
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val restored = findElementById(groupId)
                assertNotNull(restored)
                assertFalse(contexts.model.isHiddenInLayer(groupId, layerA))
                assertEquals(View.VISIBLE, restored!!.visibility)
            }
        }
        clickPanelAction(context.getString(R.string.crown_ctx_panel_close_desc))
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun unifiedPickerLayerTabVisibilityAndWheelOptOut() = editor { scenario, _, _ ->
        val layerTabTitle = context.getString(R.string.crown_ctx_layer_kind)
        scenario.onActivity { activity ->
            val controller = activity.controller()
            val base = controller.contexts.setId
            assertTrue(controller.contexts.save(controller.contexts.model.addLayer(base, "A")))
            val host = activity.findViewById<FrameLayout>(R.id.advance_setting_view)
            val callback = PageDeviceController.DeviceCallBack { _ -> }

            controller.pageDevice().open(callback, View.VISIBLE, View.VISIBLE, View.VISIBLE,
                allowLayerActions = true)
            assertTrue(CrownUnifiedActionPicker.isShowing())
            val withLayers = host.getChildAt(host.childCount - 1)
            assertTrue("Layer tab must appear when layer actions are allowed",
                withLayers.allViews.filterIsInstance<TextView>().any { it.text.toString() == layerTabTitle })
            CrownUnifiedActionPicker.dismiss()
            assertFalse(CrownUnifiedActionPicker.isShowing())

            controller.pageDevice().open(callback, View.VISIBLE, View.VISIBLE, View.VISIBLE,
                allowLayerActions = false)
            assertTrue(CrownUnifiedActionPicker.isShowing())
            val withoutLayers = host.getChildAt(host.childCount - 1)
            assertFalse("Layer tab must be hidden when layer actions are not allowed",
                withoutLayers.allViews.filterIsInstance<TextView>().any { it.text.toString() == layerTabTitle })
            CrownUnifiedActionPicker.dismiss()
            assertFalse(CrownUnifiedActionPicker.isShowing())
        }
    }

    @Test fun nonBaseLayerGroupButtonSelectModePreservesEditingLayer() = editor { scenario, _, _ ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val base = contexts.setId
                assertTrue(contexts.save(contexts.model.addLayer(base, "LayerA")))
                val layerA = contexts.model.sets.first().layers.single().id
                contexts.setEditingLayer(layerA)

                val layerGroup = addElement(GroupButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "LayerGroup")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "-1")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 760)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 340)
                }) as GroupButton
                val layerBtn = addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "LayerBtn")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 920)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 340)
                })

                assertEquals(layerA, contexts.editingLayerId)
                assertEquals(View.VISIBLE, layerGroup.visibility)
                assertEquals(View.VISIBLE, layerBtn.visibility)

                // Enter GroupButton child-selection mode: must NOT reset to Base Layer
                changeMode(ElementController.Mode.Select)
                assertEquals(layerA, contexts.editingLayerId)
                assertTrue(isContextEditing())
                assertEquals(View.VISIBLE, layerGroup.visibility)
                assertEquals(View.VISIBLE, layerBtn.visibility)

                // Return to Edit mode: must keep editingLayerId intact
                changeMode(ElementController.Mode.Edit)
                assertEquals(layerA, contexts.editingLayerId)
                assertEquals(View.VISIBLE, layerGroup.visibility)
                assertEquals(View.VISIBLE, layerBtn.visibility)

                // Leaving to Normal mode must reset editingLayerId
                changeMode(ElementController.Mode.Normal)
                assertEquals("", contexts.editingLayerId)
            }
        }
    }

    @Test fun nonBaseLayerGroupButtonChildSelectionFullLoop() = editor { scenario, db, profile ->
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val base = contexts.setId
                assertTrue(contexts.save(contexts.model.addLayer(base, "LayerA")))
                val layerA = contexts.model.sets.first().layers.single().id
                contexts.setEditingLayer(layerA)

                val baseBtn = elements.first { it.elementId == 1L }
                val layerGroup = addElement(GroupButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "LayerGroup")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "-1")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 760)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 340)
                }) as GroupButton
                val layerBtn = addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "LayerBtn")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 920)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 340)
                })
                val groupId = layerGroup.elementId!!
                val layerBtnId = layerBtn.elementId!!
                val baseBtnId = baseBtn.elementId!!

                // Open the group's inspector page and click the real child-selection button
                val page = layerGroup.getInfoPage()
                superPagesController.openNewPage(page)
                val selectBtn = page.findViewById<View>(R.id.page_group_button_select_child_button)
                assertNotNull(selectBtn)
                assertTrue(selectBtn.performClick())

                // Must be in Mode.Select with editingLayerId preserved and both controls visible
                assertEquals(ElementController.Mode.Select, getMode())
                assertEquals(layerA, contexts.editingLayerId)
                assertTrue(isContextEditing())
                assertEquals(View.VISIBLE, layerGroup.visibility)
                assertEquals(View.VISIBLE, layerBtn.visibility)
                assertEquals(View.VISIBLE, baseBtn.visibility)

                // Actually tap both the layer-owned button and inherited base button in Mode.Select
                fun tapElementInSelectMode(target: Element) {
                    val t = SystemClock.uptimeMillis()
                    val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
                    val up = MotionEvent.obtain(t, t + 40L, MotionEvent.ACTION_UP, 10f, 10f, 0)
                    try {
                        assertTrue(target.onTouchEvent(down))
                        assertTrue(target.onTouchEvent(up))
                    } finally {
                        down.recycle()
                        up.recycle()
                    }
                }
                tapElementInSelectMode(layerBtn)
                tapElementInSelectMode(baseBtn)

                // Return from pageNull to finish child selection and persist
                superPagesController.pageNull.pageReturn()

                assertEquals(ElementController.Mode.Edit, getMode())
                assertEquals(layerA, contexts.editingLayerId)
                assertEquals(listOf(layerBtnId, baseBtnId), layerGroup.getChildIds())

                val persistedValue = db.queryElementAttribute(
                    profile, groupId, Element.COLUMN_STRING_ELEMENT_VALUE
                ) as? String
                assertEquals("-1,$layerBtnId,$baseBtnId", persistedValue)

                // Toggle group child visibility in runtime with layerA active
                changeMode(ElementController.Mode.Normal)
                contexts.toggle(layerA)
                assertEquals(View.VISIBLE, layerGroup.visibility)
                assertEquals(View.VISIBLE, layerBtn.visibility)
                assertEquals(View.VISIBLE, baseBtn.visibility)

                layerGroup.triggerAction()
                assertTrue(layerGroup.areChildrenHidden())
                assertTrue(layerBtn.groupHidden)
                assertTrue(baseBtn.groupHidden)
                assertEquals(View.INVISIBLE, layerBtn.visibility)
                assertEquals(View.INVISIBLE, baseBtn.visibility)

                layerGroup.triggerAction()
                assertFalse(layerGroup.areChildrenHidden())
                assertFalse(layerBtn.groupHidden)
                assertFalse(baseBtn.groupHidden)
                assertEquals(View.VISIBLE, layerBtn.visibility)
                assertEquals(View.VISIBLE, baseBtn.visibility)
            }
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun customLayerInheritanceEndToEnd() = editor { scenario, _, profile ->
        var layerAId = ""
        var layerBId = ""
        var ownedAId = 0L
        val layerKindDesc = context.getString(R.string.crown_ctx_layer_kind)

        fun clickDialogAction(label: String, name: String? = null) {
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val root = WindowInspector.getGlobalWindowViews().last {
                    it.isShown && it.context.packageName == context.packageName
                }
                if (name != null) root.allViews.filterIsInstance<EditText>().single().setText(name)
                val target = root.allViews.firstOrNull {
                    it.isShown && (it.contentDescription?.toString() == label || it.tag == label)
                }
                assertTrue("Missing dialog action $label", target?.performClick() == true)
            }
            instrumentation.waitForIdleSync()
        }

        scenario.onActivity { activity ->
            val controller = activity.controller()
            controller.setSelectedElement(controller.button(1))
            val chips = arrayListOf<View>()
            activity.window.decorView.findViewsWithText(chips, layerKindDesc, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            assertTrue(chips.first { it.isShown }.performClick())
        }
        instrumentation.waitForIdleSync()

        // Create parent layer A through the panel dialog, then child layer B inheriting from A.
        clickPanelAction(context.getString(R.string.crown_ctx_panel_new_layer_desc))
        clickDialogAction(context.getString(R.string.crown_ctx_dialog_create), "A")
        clickPanelAction(context.getString(R.string.crown_ctx_panel_new_layer_desc))
        clickDialogAction(context.getString(R.string.crown_ctx_dialog_parent_desc_fmt, "A"))
        clickDialogAction(context.getString(R.string.crown_ctx_dialog_create), "B")
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val layers = contexts.model.sets.first().layers
                val layerA = layers.single { it.name == "A" }
                val layerB = layers.single { it.name == "B" }
                layerAId = layerA.id
                layerBId = layerB.id
                assertEquals("", layerA.parentLayerId)
                assertEquals(layerAId, layerB.parentLayerId)
                assertEquals(layerBId, contexts.editingLayerId)
            }
        }

        // In A add a layer-owned control and override base key 1.
        clickPanelAction(context.getString(R.string.crown_ctx_panel_edit_layer_desc_fmt, "A"))
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertEquals(layerAId, contexts.editingLayerId)
                ownedAId = addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "A专属")
                    put(slot, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 500)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 500)
                }).elementId!!
                setSelectedElement(button(1))
                applyQuickKeyToSelected("k51", "A技能")
                assertEquals(layerAId, contexts.model.ownerLayer(ownedAId))
                assertEquals("k51", contexts.model.get(1L, contexts.setId, layerAId, slot)?.tag)
            }
        }

        // In B, A's owned control is visible and locked as inherited; base key 1 inherits A's override.
        clickPanelAction(context.getString(R.string.crown_ctx_panel_edit_layer_desc_fmt, "B"))
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertEquals(layerBId, contexts.editingLayerId)
                val ownedA = findElementById(ownedAId)!!
                assertEquals(View.VISIBLE, ownedA.visibility)
                assertTrue(layerEditPolicy.isInherited(ownedA))
                assertFalse(layerEditPolicy.canEditGeometry(ownedA))
                assertFalse(layerEditPolicy.canEditAppearance(ownedA))
                assertEquals(CrownLayerEditPolicy.DeleteAction.HIDE_IN_LAYER, layerEditPolicy.deleteAction(ownedA))
                assertEquals("k51", contexts.resolve(button(1), slot)?.tag)
                assertEquals("k51", contexts.resolveForEditingLayer(button(1), slot)?.tag)
            }
        }

        // Hide A's owned control in B: B hides it while A still shows it.
        scenario.onActivity { activity ->
            with(activity.controller()) {
                deleteElementWithHistory(findElementById(ownedAId)!!)
                assertTrue(contexts.model.isHiddenInLayer(ownedAId, layerBId))
                assertEquals(View.INVISIBLE, findElementById(ownedAId)!!.visibility)
            }
        }
        clickPanelAction(context.getString(R.string.crown_ctx_panel_edit_layer_desc_fmt, "A"))
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertEquals(layerAId, contexts.editingLayerId)
                assertEquals(View.VISIBLE, findElementById(ownedAId)!!.visibility)
            }
        }
        // Back to B and restore the inherited control through the panel restore chip.
        clickPanelAction(context.getString(R.string.crown_ctx_panel_edit_layer_desc_fmt, "B"))
        clickHiddenBaseRestoreChip()
        scenario.onActivity { activity ->
            with(activity.controller()) {
                assertEquals(View.VISIBLE, findElementById(ownedAId)!!.visibility)
                assertFalse(contexts.model.isHiddenInLayer(ownedAId, layerBId))
            }
        }

        // Override base key 1 in B as well, keeping A's override intact.
        scenario.onActivity { activity ->
            with(activity.controller()) {
                setSelectedElement(button(1))
                applyQuickKeyToSelected("k46", "B技能")
                assertEquals("k51", contexts.model.get(1L, contexts.setId, layerAId, slot)?.tag)
                assertEquals("k46", contexts.model.get(1L, contexts.setId, layerBId, slot)?.tag)
                assertEquals("k46", contexts.resolveForEditingLayer(button(1), slot)?.tag)
            }
        }

        // Runtime: with only B active, B's override is used.
        clickPanelAction(context.getString(R.string.crown_ctx_panel_close_desc))
        scenario.onActivity { activity ->
            with(activity.controller()) {
                enterPlaytest()
                contexts.switchLayerExclusive(layerBId)
                assertEquals(listOf(layerBId), contexts.activeLayers)
                val down = button(1).event(MotionEvent.ACTION_DOWN)
                assertKeys(46)
                button(1).event(MotionEvent.ACTION_UP, down)
                assertKeys()
                exitPlaytest()
            }
        }

        // Rename dialog reparents B back to Base Layer; verify persisted after reload.
        scenario.onActivity { activity ->
            val chips = arrayListOf<View>()
            activity.window.decorView.findViewsWithText(chips, layerKindDesc, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            assertTrue(chips.first { it.isShown }.performClick())
        }
        instrumentation.waitForIdleSync()
        clickPanelAction(context.getString(R.string.crown_ctx_panel_edit_layer_desc_fmt, "B"))
        clickPanelAction(context.getString(R.string.crown_ctx_panel_rename_desc))
        clickDialogAction(context.getString(
            R.string.crown_ctx_dialog_parent_desc_fmt,
            context.getString(R.string.crown_ctx_base_layer)
        ))
        clickDialogAction(context.getString(R.string.crown_ctx_dialog_save))
        scenario.onActivity { activity ->
            with(activity.controller()) {
                val layerB = contexts.model.sets.first().layers.single { it.id == layerBId }
                assertEquals("", layerB.parentLayerId)
                loadAllElement(profile)
                val reloaded = contexts.model.sets.first().layers.single { it.id == layerBId }
                assertEquals("", reloaded.parentLayerId)
                assertEquals("B", reloaded.name)
            }
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun unifiedPickerLayerTabAttachesKeyAndClearsOnReopen() = editor { scenario, _, _ ->
        val layerTabTitle = context.getString(R.string.crown_ctx_layer_kind)
        scenario.onActivity { activity ->
            val controller = activity.controller()
            val base = controller.contexts.setId
            assertTrue(controller.contexts.save(controller.contexts.model.addLayer(base, "A")))
            val layerA = controller.contexts.model.sets.first().layers.single().id
            val host = activity.findViewById<FrameLayout>(R.id.advance_setting_view)
            var deliveredTag: String? = null
            var deliveredLabel: String? = null
            val callback = PageDeviceController.DeviceCallBack { view ->
                deliveredTag = view.tag as? String
                deliveredLabel = view.text?.toString()
            }
            fun modal(): View = host.getChildAt(host.childCount - 1)
            fun layerTabView(root: View): TextView = root.allViews.filterIsInstance<TextView>()
                .first { it.text?.toString() == layerTabTitle }
            fun clickTag(root: View, tag: String) {
                val target = root.findViewWithTag<View>(tag)
                assertNotNull("Missing view $tag", target)
                assertTrue("Unable to click $tag", target!!.performClick())
            }
            fun clickText(root: View, text: String) {
                val target = root.allViews.filterIsInstance<TextView>()
                    .firstOrNull { it.isClickable && it.text?.toString() == text }
                assertNotNull("Missing clickable text $text", target)
                assertTrue("Unable to click $text", target!!.performClick())
            }
            val attachPrefix = context.getString(R.string.crown_ctx_layer_attach_fmt, "")

            // Open the picker, switch to Layers, and enter the inline attached-key picking state.
            controller.pageDevice().open(callback, View.VISIBLE, View.VISIBLE, View.VISIBLE,
                allowLayerActions = true)
            assertTrue(CrownUnifiedActionPicker.isShowing())
            clickText(modal(), layerTabTitle)
            val m1 = modal()
            clickTag(m1, "crown_layer_attach_pick")
            assertEquals(View.GONE, layerTabView(m1).visibility)
            val back = m1.findViewWithTag<View>("crown_layer_attach_back")
            assertNotNull("Picking attached key must show the back action", back)
            assertEquals(View.VISIBLE, back!!.visibility)
            val key = m1.findViewWithTag<View>("k48")
            assertNotNull("Keyboard page must show k48 while picking", key)
            assertTrue(key!!.performClick())
            assertTrue("Picker must stay open after choosing an attached key",
                CrownUnifiedActionPicker.isShowing())

            // Back on Layers with the attached key echoed and Clear available.
            val m2 = modal()
            assertEquals(View.VISIBLE, layerTabView(m2).visibility)
            val bannerBack = m2.findViewWithTag<View>("crown_layer_attach_back")
            assertNotNull(bannerBack)
            assertEquals(View.GONE, (bannerBack!!.parent as View).visibility)
            assertTrue("Layers page must echo the attached key",
                m2.allViews.filterIsInstance<TextView>().any {
                    it.text?.toString()?.startsWith(attachPrefix) == true
                })
            val change = m2.findViewWithTag<View>("crown_layer_attach_pick") as? TextView
            assertEquals(context.getString(R.string.crown_ctx_layer_attach_change), change?.text?.toString())
            assertNotNull("Clear must appear for an attached key",
                m2.findViewWithTag<View>("crown_layer_attach_clear"))

            // Pick layer A: callback emits @hold:<layerA>|k48.
            clickText(m2, "A")
            assertFalse(CrownUnifiedActionPicker.isShowing())
            val holdTag = requireNotNull(deliveredTag) { "No action delivered for layer A" }
            assertEquals(CrownContexts.encodeLayerAction("@hold:", layerA, "k48"), holdTag)
            assertTrue("Hold action must carry the attached key", holdTag.startsWith("@hold:$layerA|"))
            assertTrue("Callback label must include the attached key",
                deliveredLabel?.contains(" + ") == true)

            // Apply to button 1 and verify Playtest activates the layer, sends k48, then releases all.
            controller.button(1).bindPrimaryKey(holdTag, "")
            controller.enterPlaytest()
            val down = controller.button(1).event(MotionEvent.ACTION_DOWN)
            assertEquals(listOf(layerA), controller.contexts.activeLayers)
            controller.assertKeys(48)
            controller.button(1).event(MotionEvent.ACTION_UP, down)
            controller.assertKeys()
            assertTrue(controller.contexts.activeLayers.isEmpty())
            controller.exitPlaytest()

            // Reopen with the persisted tag: echo attached key, clear it, then bind @switch:|k48.
            deliveredTag = null
            deliveredLabel = null
            controller.pageDevice().open(callback, View.VISIBLE, View.VISIBLE, View.VISIBLE,
                initialTag = holdTag, allowLayerActions = true)
            assertTrue(CrownUnifiedActionPicker.isShowing())
            val m3 = modal()
            assertEquals(View.VISIBLE, layerTabView(m3).visibility)
            assertTrue("Reopened picker must echo the attached key",
                m3.allViews.filterIsInstance<TextView>().any {
                    it.text?.toString()?.startsWith(attachPrefix) == true
                })
            val clear = m3.findViewWithTag<View>("crown_layer_attach_clear")
            assertNotNull("Reopened picker must offer Clear", clear)
            assertTrue(clear!!.performClick())
            val m4 = modal()
            assertNull("Clear must remove the Clear action",
                m4.findViewWithTag<View>("crown_layer_attach_clear"))
            assertTrue("Clear must restore the empty attached-key label",
                m4.allViews.filterIsInstance<TextView>().any {
                    it.text?.toString() == context.getString(R.string.crown_ctx_layer_attach_none)
                })

            // Switch to @switch:, pick a key again, and select the base-layer row.
            clickText(m4, context.getString(R.string.crown_ctx_action_switch_exclusive))
            val m5 = modal()
            clickTag(m5, "crown_layer_attach_pick")
            val key2 = modal().findViewWithTag<View>("k48")
            assertNotNull("Keyboard page must show k48 while picking", key2)
            assertTrue(key2!!.performClick())
            val m6 = modal()
            clickText(m6, context.getString(R.string.crown_ctx_action_switch_base_row))
            assertFalse(CrownUnifiedActionPicker.isShowing())
            val switchTag = requireNotNull(deliveredTag) { "No action delivered for switch base row" }
            assertEquals(CrownContexts.encodeLayerAction("@switch:", "", "k48"), switchTag)
            assertTrue("Switch action must carry the attached key", switchTag.startsWith("@switch:|"))

            // Reopen an existing layer-only binding, attach a key, and tap Save without re-clicking the layer row.
            deliveredTag = null
            deliveredLabel = null
            controller.pageDevice().open(
                callback,
                View.VISIBLE,
                View.VISIBLE,
                View.VISIBLE,
                initialTag = "@toggle:$layerA",
                allowLayerActions = true
            )
            assertTrue(CrownUnifiedActionPicker.isShowing())
            clickTag(modal(), "crown_layer_attach_pick")
            val key3 = modal().findViewWithTag<View>("k48")
            assertNotNull("Keyboard page must show k48 while picking", key3)
            assertTrue(key3!!.performClick())
            assertTrue(CrownUnifiedActionPicker.isShowing())
            clickTag(modal(), "crown_layer_confirm")
            assertFalse(CrownUnifiedActionPicker.isShowing())
            assertEquals(CrownContexts.encodeLayerAction("@toggle:", layerA, "k48"), deliveredTag)
        }
    }
}
