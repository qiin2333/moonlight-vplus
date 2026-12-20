package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.res.Configuration
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.allViews
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.R
import com.limelight.binding.input.advance_setting.DirectConfigTransfer
import com.limelight.binding.input.advance_setting.config.PageConfigController
import com.limelight.binding.input.advance_setting.share.CrownCompatibleBindings
import com.limelight.binding.input.advance_setting.share.CrownProfileShareManager
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.preferences.CrownEditorActivity
import com.limelight.utils.MathUtils
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * Full-matrix compatibility & end-to-end scenario tests on the Android emulator:
 * - Legacy .mdat v1..v9 import, schema upgrade, real editor launch, layer upgrade, and re-export.
 * - Previous flat v1 key-layer configs upgrading to nested inheritance (A <- B <- C) + shownLayers
 *   across .crown.json share bundles, legacy compatible .mdat exports, and sync backups.
 * - Corrupt / cyclic / dangling / multi-set legacy crownContextsV1 graceful fallback in real editor.
 * - 3-level nested inheritance (Base <- A <- B <- C) + sibling D: anti-cycle rename filter,
 *   cascade toggle off from parent, sibling stack visibility symmetry, shownLayers restore,
 *   and middle-layer deletion reparenting.
 * - 3-locale (en / zh-CN / zh-TW) crown_ctx_* resource integrity and formatting check.
 */
@RunWith(AndroidJUnit4::class)
class CrownCompatibilityAndFullScenarioTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val slot = Element.COLUMN_STRING_ELEMENT_VALUE
    private val extras = Element.COLUMN_STRING_EXTRA_ATTRIBUTES

    private fun buildSignedMdat(version: Int, settings: JSONObject, elements: JSONArray): String {
        val settingsStr = settings.toString()
        val elementsStr = elements.toString()
        val md5 = MathUtils.computeMD5("$version$settingsStr$elementsStr")
        return JSONObject()
            .put("version", version)
            .put("settings", settingsStr)
            .put("elements", elementsStr)
            .put("md5", md5)
            .toString()
    }

    private fun legacyElementJson(
        elementId: Long,
        elementType: Int,
        text: String,
        value: String,
        centralX: Int,
        centralY: Int,
        includeFlag1: Boolean,
        includeTextStyle: Boolean,
        extraAttributes: String?
    ): JSONObject = JSONObject().apply {
        put("element_id", elementId)
        put("element_type", elementType)
        put("element_text", text)
        put("element_value", value)
        put("element_central_x", centralX)
        put("element_central_y", centralY)
        put("element_width", 120)
        put("element_height", 120)
        put("element_layer", 50)
        put("element_opacity", 80)
        put("element_radius", 24)
        put("element_thick", 4)
        put("element_color", -1)
        put("element_pressed_color", -16711936)
        put("element_background_color", 0x44000000)
        put("element_mode", 0)
        if (includeFlag1) put(Element.COLUMN_INT_ELEMENT_FLAG1, 1)
        if (includeTextStyle) {
            put(Element.COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR, -1)
            put(Element.COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR, -3355444)
            put(Element.COLUMN_INT_ELEMENT_TEXT_SIZE_PERCENT, 25)
        }
        if (extraAttributes != null) put("extra_attributes", extraAttributes)
    }

    private fun exportMetadata() = CrownProfileShareManager.ExportMetadata(
        packageName = context.packageName,
        appVersionCode = 400,
        appVersionName = "test"
    )

    private fun CrownEditorActivity.controller(): ElementController {
        val first = findViewById<FrameLayout>(R.id.layer_2_element)
            .children.filterIsInstance<Element>().first()
        return Element::class.java.getDeclaredField("elementController").apply { isAccessible = true }
            .get(first) as ElementController
    }

    private fun ElementController.router(): CrownActionRouter {
        val delegate = ElementController::class.java.getDeclaredField("actionRouter\$delegate")
            .apply { isAccessible = true }
        return (delegate.get(this) as Lazy<*>).value as CrownActionRouter
    }

    private fun ElementController.assertKeys(vararg keys: Int) {
        assertEquals(keys.map { it.toShort() }.toSet(), router().activeKeys.toSet())
    }

    private fun View.event(action: Int, down: Long = SystemClock.uptimeMillis()): Long {
        val ev = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, width / 2f, height / 2f, 0)
        try {
            assertTrue(onTouchEvent(ev))
        } finally {
            ev.recycle()
        }
        return down
    }

    private fun View.tap() = event(MotionEvent.ACTION_UP, event(MotionEvent.ACTION_DOWN))

    private fun panelWindowWith(predicate: (View) -> Boolean): View =
        WindowInspector.getGlobalWindowViews().lastOrNull { window ->
            window.isShown && window.context.packageName == context.packageName &&
                window.allViews.any(predicate)
        } ?: throw AssertionError("Panel window not found")

    private fun clickPanelAction(label: String) {
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            val root = panelWindowWith { it.contentDescription?.toString() == label || it.tag == label }
            val target = root.allViews.firstOrNull {
                it.isShown && (it.contentDescription?.toString() == label || it.tag == label)
            }
            assertTrue("Missing panel action: $label", target?.performClick() == true)
        }
        instrumentation.waitForIdleSync()
    }

    private fun clickDialogAction(label: String, name: String? = null) {
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            val root = WindowInspector.getGlobalWindowViews().last {
                it.isShown && it.context.packageName == context.packageName
            }
            if (name != null) root.allViews.filterIsInstance<EditText>().single().setText(name)
            val target = root.allViews.firstOrNull {
                it.isShown && (it.contentDescription?.toString() == label || it.tag == label)
            }
            assertTrue("Missing dialog action: $label", target?.performClick() == true)
        }
        instrumentation.waitForIdleSync()
    }

    private fun clickHiddenRestoreChip() {
        val restorePrefix = context.getString(R.string.crown_ctx_panel_restore_desc_fmt, "")
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            val root = panelWindowWith {
                it.contentDescription?.toString()?.startsWith(restorePrefix) == true
            }
            val target = root.allViews.firstOrNull {
                it.isShown && it.contentDescription?.toString()?.startsWith(restorePrefix) == true
            }
            assertTrue("Missing restore chip", target?.performClick() == true)
        }
        instrumentation.waitForIdleSync()
    }

    private fun withIsolatedDb(block: (SuperConfigDatabaseHelper, MutableList<Long>) -> Unit) {
        val created = ArrayList<Long>()
        SuperConfigDatabaseHelper(context).use { db ->
            try {
                block(db, created)
            } finally {
                created.forEach { runCatching { db.deleteConfig(it) } }
            }
        }
    }

    private fun importTracked(
        db: SuperConfigDatabaseHelper,
        created: MutableList<Long>,
        payload: String,
        backup: Boolean = false
    ): Long {
        val before = db.queryAllConfigIds().toSet()
        val code = if (backup) db.importConfigForBackup(payload) else db.importConfig(payload)
        assertEquals("Import must succeed", 0, code)
        val importedId = db.queryAllConfigIds().single { it !in before }
        created.add(importedId)
        return importedId
    }

    @Test
    fun legacyMdatVersions1To9ImportUpgradeAndEditInRealEditor() = withIsolatedDb { db, created ->
        data class LegacyCase(val version: Int, val rawType: Int, val expectedIsCombine: Boolean)

        val cases = listOf(
            // v1 historical element_type 51 must migrate to DigitalCombineButton (3)
            LegacyCase(version = 1, rawType = 51, expectedIsCombine = true),
            LegacyCase(version = 5, rawType = Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON, expectedIsCombine = false),
            LegacyCase(version = 7, rawType = Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON, expectedIsCombine = false),
            LegacyCase(version = 9, rawType = Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON, expectedIsCombine = false)
        )

        for (case in cases) {
            val settings = JSONObject().apply {
                put("config_name", "Legacy v${case.version}")
                put("touch_enable", "true")
                put("touch_mode", "false")
                put("touch_sense", 65)
                if (case.version >= 3) {
                    put("game_vibrator", "true")
                    put("button_vibrator", "false")
                }
                if (case.version >= 4) put("mouse_wheel_speed", 33)
                if (case.version >= 5) put(PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, "true")
                if (case.version >= 9) put(PageConfigController.COLUMN_STRING_QUICK_ACTION_IDS, "menu")
            }
            val elementJson = legacyElementJson(
                elementId = 10L,
                elementType = case.rawType,
                text = "OLD_${case.version}",
                value = "k51",
                centralX = 480,
                centralY = 360,
                includeFlag1 = case.version >= 6,
                includeTextStyle = case.version >= 7,
                extraAttributes = if (case.version >= 8) """{"legacyCustomFlag":"kept_v${case.version}"}""" else null
            )
            if (case.expectedIsCombine) {
                elementJson.put("element_up_value", "k29")
                elementJson.put("element_down_value", "null")
                elementJson.put("element_left_value", "null")
                elementJson.put("element_right_value", "null")
            }

            val mdat = buildSignedMdat(case.version, settings, JSONArray().put(elementJson))

            // Must validate and parse through CrownProfileShareManager legacy path.
            val parsed = CrownProfileShareManager.parseImportText(mdat)
            assertEquals("Legacy .mdat", parsed.sourceLabel)
            assertEquals(case.version, parsed.payloadInfo.version)
            assertEquals(1, parsed.payloadInfo.elementCount)

            val importedId = importTracked(db, created, parsed.payload)
            // Verify migrated config defaults for older schema versions.
            assertEquals(1L, db.queryConfigAttribute(importedId, PageConfigController.COLUMN_APPLY_TOUCHPAD_SENSITIVITY, -1L))
            assertEquals(1L, db.queryConfigAttribute(importedId, PageConfigController.COLUMN_APPLY_MOUSE_WHEEL_SPEED, -1L))
            if (case.version <= 2) {
                assertEquals("false", db.queryConfigAttribute(importedId, "game_vibrator", ""))
            }
            if (case.version <= 3) {
                assertEquals(20L, db.queryConfigAttribute(importedId, "mouse_wheel_speed", -1L))
            }

            // Launch real CrownEditorActivity on the upgraded legacy profile and upgrade it with a key layer.
            ActivityScenario.launch<CrownEditorActivity>(
                CrownEditorActivity.createIntent(context, importedId)
            ).use { scenario ->
                scenario.awaitEditorWindow()
                scenario.onActivity { activity ->
                    val ctrl = activity.controller()
                    assertEquals(1, ctrl.elements.size)
                    val loaded = ctrl.elements.single()
                    if (case.expectedIsCombine) {
                        assertTrue("v1 type 51 must load as DigitalCombineButton", loaded is DigitalCombineButton)
                    } else {
                        assertTrue(loaded is DigitalCommonButton)
                    }

                    // Verify legacy binding still fires in playtest.
                    ctrl.enterPlaytest()
                    val down = loaded.event(MotionEvent.ACTION_DOWN)
                    if (case.expectedIsCombine) ctrl.assertKeys(51, 29) else ctrl.assertKeys(51)
                    loaded.event(MotionEvent.ACTION_UP, down)
                    ctrl.assertKeys()
                    ctrl.exitPlaytest()

                    // Upgrade the legacy config by adding a key layer + override and saving.
                    val base = ctrl.contexts.setId
                    val added = ctrl.contexts.model.addLayer(base, "Upgraded")
                    val layerId = added.sets.first().layers.single().id
                    val withOverride = added.bind(
                        loaded.elementId!!, base, layerId, slot, CrownOverride("k48", "新键")
                    )
                    assertTrue(ctrl.contexts.save(withOverride))
                }
            }

            // Re-export upgraded legacy profile and re-import to verify lossless round-trip.
            val upgradedPayload = db.exportConfig(importedId)
            val reimportedId = importTracked(db, created, upgradedPayload)
            val reimportedElemId = db.queryAllElementIds(reimportedId).single()
            val extraRaw = db.queryElementAttribute(reimportedId, reimportedElemId, extras) as String
            val extraObj = JSONObject(extraRaw)
            if (case.version >= 8) {
                assertEquals("kept_v${case.version}", extraObj.getString("legacyCustomFlag"))
            }
            val decodedCtx = CrownContexts.decode(mapOf(reimportedElemId to extraObj.getString(CrownContexts.EXTRA)))
            val layer = decodedCtx.sets.first().layers.single()
            assertEquals("Upgraded", layer.name)
            assertEquals("k48", decodedCtx.get(reimportedElemId, "base", layer.id, slot)?.tag)
        }
    }

    @Test
    fun flatV1KeyLayerProfileUpgradesToNestedInheritanceWithoutDataLoss() = withIsolatedDb { db, created ->
        val sourceId = -System.currentTimeMillis()
        created.add(sourceId)
        db.insertConfig(ContentValues().apply {
            put("config_id", sourceId)
            put("config_name", "Flat V1 Layers")
            put("touch_enable", "true")
        })

        // Hand-craft a legacy flat crownContextsV1 payload (NO parentLayerId, NO shownLayers).
        val flatCatalog = """"version":1,"sets":[{"id":"base","name":"默认","layers":[{"id":"layer-1","name":"战斗"}]}]"""
        val flatCtx1 = """{$flatCatalog,"overrides":[{"setId":"base","layerId":"layer-1","slot":"element_value","tag":"k51","label":"战斗W"}]}"""
        val flatCtx2 = """{$flatCatalog,"overrides":[],"hiddenLayers":["layer-1"]}"""
        val flatCtx3 = """{$flatCatalog,"overrides":[],"ownerLayer":"layer-1"}"""
        val flatCtx4 = """{$flatCatalog,"overrides":[]}"""

        fun wrapExtra(ctxJson: String, customTag: String): String =
            JSONObject()
                .put(CrownContexts.EXTRA, ctxJson)
                .put("customKeep", customTag)
                .toString()

        db.insertElement(DigitalCommonButton.getInitialInfo().apply {
            put("config_id", sourceId); put("element_id", 1L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, "攻击")
            put(slot, "k29")
            put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 400); put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 320)
            put(extras, wrapExtra(flatCtx1, "e1"))
        })
        db.insertElement(DigitalCommonButton.getInitialInfo().apply {
            put("config_id", sourceId); put("element_id", 2L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, "跳跃")
            put(slot, "k62")
            put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600); put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 320)
            put(extras, wrapExtra(flatCtx2, "e2"))
        })
        db.insertElement(DigitalCommonButton.getInitialInfo().apply {
            put("config_id", sourceId); put("element_id", 3L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, "战斗专属")
            put(slot, "k30")
            put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 800); put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 320)
            put(extras, wrapExtra(flatCtx3, "e3"))
        })
        // Include a retired legacy CLYR action on an unrelated button to ensure coexistence without crashes.
        db.insertElement(DigitalCommonButton.getInitialInfo().apply {
            put("config_id", sourceId); put("element_id", 4L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, "历史切层")
            put(slot, "CLYR:0")
            put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 1000); put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 320)
            put(extras, wrapExtra(flatCtx4, "e4"))
        })

        var layerBId = ""
        var layerCId = ""
        var ownedBId = 0L
        var ownedCId = 0L

        // Load flat v1 config in real editor, verify flat behavior, then upgrade to 3-level nested inheritance.
        ActivityScenario.launch<CrownEditorActivity>(
            CrownEditorActivity.createIntent(context, sourceId)
        ).use { scenario ->
            scenario.awaitEditorWindow()
            scenario.onActivity { activity ->
                val ctrl = activity.controller()
                assertEquals(4, ctrl.elements.size)
                assertEquals(1, ctrl.contexts.model.sets.first().layers.size)
                assertEquals("", ctrl.contexts.model.sets.first().layers.single().parentLayerId)

                // Flat layer-1 works before upgrade.
                ctrl.contexts.setEditingLayer("layer-1")
                assertEquals("k51", ctrl.contexts.resolve(ctrl.findElementById(1L)!!, slot)?.tag)
                assertEquals(View.INVISIBLE, ctrl.findElementById(2L)!!.visibility)
                assertEquals(View.VISIBLE, ctrl.findElementById(3L)!!.visibility)

                // Upgrade to nested hierarchy: Base <- layer-1 (战斗) <- B (狙击) <- C (屏息)
                var model = ctrl.contexts.model.addLayer("base", "狙击", "layer-1")
                layerBId = model.sets.first().layers.single { it.name == "狙击" }.id
                model = model.addLayer("base", "屏息", layerBId)
                layerCId = model.sets.first().layers.single { it.name == "屏息" }.id
                // C explicitly restores element 2 (shownLayers) and overrides element 1.
                model = model
                    .setHiddenInLayer(2L, "base", layerCId, false)
                    .bind(1L, "base", layerCId, slot, CrownOverride("k47", "屏息G"))
                    .bind(4L, "base", "", slot, CrownOverride("@switch:$layerCId|k48", "切屏息"))
                assertTrue(ctrl.contexts.save(model))

                // Add layer-owned buttons on B and C as well.
                ctrl.contexts.setEditingLayer(layerBId)
                ownedBId = ctrl.addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "狙击专属")
                    put(slot, "k31")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 820)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 480)
                }).elementId!!

                ctrl.contexts.setEditingLayer(layerCId)
                ownedCId = ctrl.addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "屏息专属")
                    put(slot, "@toggle:$layerCId")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 960)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 480)
                }).elementId!!
            }
        }

        val upgradedPayload = db.exportConfig(sourceId)

        // 1) Old-client compatibility projection (.crown.json bundle & .mdat compatible export):
        val bundle = CrownProfileShareManager.createBundle("三层继承分享", upgradedPayload, exportMetadata())
        val safeBundlePayload = JSONObject(bundle).getJSONObject("profile").getString("payload")
        assertTrue(
            "Safe bundle payload for old clients must project all unsupported actions",
            CrownCompatibleBindings.affectedLabels(safeBundlePayload).isEmpty()
        )
        val safeElementsArray = JSONArray(JSONObject(safeBundlePayload).getString("elements"))
        for (i in 0 until safeElementsArray.length()) {
            val row = safeElementsArray.getJSONObject(i)
            val valStr = row.optString("element_value", "")
            assertFalse("Old-client element_value must not expose @toggle: ($valStr)", valStr.contains("@toggle:"))
            assertFalse("Old-client element_value must not expose @switch: ($valStr)", valStr.contains("@switch:"))
            assertFalse("Old-client element_value must not expose CLYR: ($valStr)", valStr.contains("CLYR:"))
        }
        assertTrue(JSONObject(safeBundlePayload).has(CrownCompatibleBindings.EXTENSION_KEY))
        CrownProfileShareManager.validatePayload(safeBundlePayload)

        // Preview thumbnail must hide owned elements from ALL nested custom layers (A, B, and C).
        val preview = CrownProfileShareManager.parsePreview(safeBundlePayload)
        val previewTexts = preview.elements.map { it.text }.toSet()
        assertFalse("Preview must hide A-owned control", "战斗专属" in previewTexts)
        assertFalse("Preview must hide B-owned control", "狙击专属" in previewTexts)
        assertFalse("Preview must hide C-owned control", "屏息专属" in previewTexts)
        assertTrue("Preview must keep base controls", "攻击" in previewTexts)

        // 2) New-client import via .crown.json bundle AND via DirectConfigTransfer backup:
        val importedBundle = CrownProfileShareManager.parseImportText(bundle)
        val installedId = importTracked(db, created, CrownProfileShareManager.payloadForInstallAsNew(importedBundle))
        val backupPayload = DirectConfigTransfer.forBackup(upgradedPayload, emptyMap())
        val backupRestoredId = importTracked(db, created, backupPayload, backup = true)

        for (targetId in listOf(installedId, backupRestoredId)) {
            ActivityScenario.launch<CrownEditorActivity>(
                CrownEditorActivity.createIntent(context, targetId)
            ).use { scenario ->
                scenario.awaitEditorWindow()
                scenario.onActivity { activity ->
                    val ctrl = activity.controller()
                    assertEquals(6, ctrl.elements.size)
                    val byText = ctrl.elements.associateBy { el ->
                        (db.queryElementAttribute(targetId, el.elementId!!, Element.COLUMN_STRING_ELEMENT_TEXT) as? String).orEmpty()
                    }
                    val attack = byText.getValue("攻击")
                    val jump = byText.getValue("跳跃")
                    val aOwned = byText.getValue("战斗专属")
                    val bOwned = byText.getValue("狙击专属")
                    val cOwned = byText.getValue("屏息专属")
                    val legacyTrigger = byText.getValue("历史切层")

                    // Verify 3-level parent chain survived intact.
                    assertEquals(listOf("layer-1", layerBId, layerCId), ctrl.contexts.model.ancestryChain("base", layerCId))
                    assertTrue(layerCId in ctrl.contexts.model.elementMeta[jump.elementId!!]?.shownLayers.orEmpty())
                    assertEquals("layer-1", ctrl.contexts.model.ownerLayer(aOwned.elementId!!))
                    assertEquals(layerBId, ctrl.contexts.model.ownerLayer(bOwned.elementId!!))
                    assertEquals(layerCId, ctrl.contexts.model.ownerLayer(cOwned.elementId!!))

                    // Verify unknown extra_attributes survived intact.
                    val attackExtra = db.queryElementAttribute(targetId, attack.elementId!!, extras) as String
                    assertEquals("e1", JSONObject(attackExtra).getString("customKeep"))

                    // Verify runtime behavior in playtest on the restored profile.
                    ctrl.enterPlaytest()
                    // Base: attack=k29, jump visible, owned controls invisible.
                    assertEquals(View.VISIBLE, jump.visibility)
                    assertEquals(View.INVISIBLE, aOwned.visibility)
                    assertEquals(View.INVISIBLE, bOwned.visibility)
                    assertEquals(View.INVISIBLE, cOwned.visibility)

                    // Trigger @switch:C|k48 on base button 4 -> activates C and sends k48.
                    val swDown = legacyTrigger.event(MotionEvent.ACTION_DOWN)
                    ctrl.assertKeys(48)
                    assertEquals(listOf(layerCId), ctrl.contexts.activeLayers)
                    legacyTrigger.event(MotionEvent.ACTION_UP, swDown)
                    ctrl.assertKeys()

                    // In C: jump is restored via shownLayers, A/B/C owned controls are all visible, attack fires C override k47.
                    assertEquals(View.VISIBLE, jump.visibility)
                    assertEquals(View.VISIBLE, aOwned.visibility)
                    assertEquals(View.VISIBLE, bOwned.visibility)
                    assertEquals(View.VISIBLE, cOwned.visibility)
                    val atkDown = attack.event(MotionEvent.ACTION_DOWN)
                    ctrl.assertKeys(47)
                    attack.event(MotionEvent.ACTION_UP, atkDown)
                    ctrl.assertKeys()

                    // Switch to B: jump hidden (inherited from A), C-owned invisible, A/B owned visible, attack inherits A's k51.
                    ctrl.contexts.switchLayerExclusive(layerBId)
                    assertEquals(View.INVISIBLE, jump.visibility)
                    assertEquals(View.VISIBLE, aOwned.visibility)
                    assertEquals(View.VISIBLE, bOwned.visibility)
                    assertEquals(View.INVISIBLE, cOwned.visibility)
                    val atkBDown = attack.event(MotionEvent.ACTION_DOWN)
                    ctrl.assertKeys(51)
                    attack.event(MotionEvent.ACTION_UP, atkBDown)
                    ctrl.assertKeys()

                    ctrl.exitPlaytest()
                }
            }
        }
    }

    @Test
    fun corruptAndUnsupportedLegacyCrownContextsFallbackSafelyInEditor() = withIsolatedDb { db, created ->
        val cyclicCtx = """{"version":1,"sets":[{"id":"base","name":"默认","layers":[""" +
            """{"id":"l1","name":"环A","parentLayerId":"l2"},""" +
            """{"id":"l2","name":"环B","parentLayerId":"l1"},""" +
            """{"id":"l3","name":"悬空","parentLayerId":"missing-parent"}]}],""" +
            """"overrides":[],"ownerLayer":"missing-owner","hiddenLayers":["missing-hidden"],"shownLayers":["missing-shown"]}"""

        val multiSetLegacyCtx = """{"version":1,"sets":[""" +
            """{"id":"base","name":"默认","layers":[]},""" +
            """{"id":"set2","name":"旧集","layers":[]}],""" +
            """"overrides":[]}"""

        for ((idx, badCtx) in listOf(cyclicCtx, multiSetLegacyCtx).withIndex()) {
            val profileId = -System.currentTimeMillis() - idx * 100L
            created.add(profileId)
            db.insertConfig(ContentValues().apply {
                put("config_id", profileId)
                put("config_name", "Corrupt Fallback $idx")
                put("touch_enable", "true")
            })
            db.insertElement(DigitalCommonButton.getInitialInfo().apply {
                put("config_id", profileId); put("element_id", 1L)
                put(Element.COLUMN_STRING_ELEMENT_TEXT, "保底键")
                put(slot, "k62")
                put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 500); put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 360)
                put(extras, JSONObject().put(CrownContexts.EXTRA, badCtx).toString())
            })

            ActivityScenario.launch<CrownEditorActivity>(
                CrownEditorActivity.createIntent(context, profileId)
            ).use { scenario ->
                scenario.awaitEditorWindow()
                scenario.onActivity { activity ->
                    val ctrl = activity.controller()
                    assertEquals(1, ctrl.elements.size)
                    val btn = ctrl.elements.single()
                    assertEquals(View.VISIBLE, btn.visibility)
                    // Cyclic/dangling parents must be sanitized to ""; multi-set falls back cleanly to default model.
                    for (layer in ctrl.contexts.model.sets.first().layers) {
                        assertEquals("", layer.parentLayerId)
                    }
                    assertEquals("", ctrl.contexts.model.ownerLayer(1L))
                    // Base button remains playable.
                    ctrl.enterPlaytest()
                    val down = btn.event(MotionEvent.ACTION_DOWN)
                    ctrl.assertKeys(62)
                    btn.event(MotionEvent.ACTION_UP, down)
                    ctrl.assertKeys()
                    ctrl.exitPlaytest()
                    // Editor can still create and save a valid new layer on top.
                    val next = ctrl.contexts.model.addLayer(ctrl.contexts.setId, "恢复新建")
                    assertTrue(ctrl.contexts.save(next))
                }
            }
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test
    fun threeLevelInheritanceCascadeToggleSiblingStackAndReparentEndToEnd() = withIsolatedDb { db, created ->
        val profileId = -System.currentTimeMillis()
        created.add(profileId)
        db.insertConfig(ContentValues().apply {
            put("config_id", profileId)
            put("config_name", "3-Level Full Scenario")
            put("touch_enable", "true")
        })
        val defs = listOf(
            Triple(1L, "主键", "k62"),
            Triple(2L, "显隐键", "k31"),
            Triple(3L, "切A", "null"),
            Triple(4L, "切B", "null"),
            Triple(5L, "切C", "null"),
            Triple(6L, "切D", "null")
        )
        defs.forEachIndexed { i, (id, text, value) ->
            db.insertElement(DigitalCommonButton.getInitialInfo().apply {
                put("config_id", profileId); put("element_id", id)
                put(Element.COLUMN_STRING_ELEMENT_TEXT, text)
                put(slot, value)
                put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 260 + i * 180)
                put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 420)
                put(Element.COLUMN_INT_ELEMENT_WIDTH, 110)
                put(Element.COLUMN_INT_ELEMENT_HEIGHT, 110)
            })
        }

        ActivityScenario.launch<CrownEditorActivity>(
            CrownEditorActivity.createIntent(context, profileId)
        ).use { scenario ->
            scenario.awaitEditorWindow()
            val layerKindDesc = context.getString(R.string.crown_ctx_layer_kind)

            // Open Layers panel and create A -> B(<-A) -> C(<-B) and sibling D(<-Base).
            scenario.onActivity { activity ->
                val chips = arrayListOf<View>()
                activity.window.decorView.findViewsWithText(chips, layerKindDesc, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                assertTrue(chips.first { it.isShown }.performClick())
            }
            instrumentation.waitForIdleSync()

            clickPanelAction(context.getString(R.string.crown_ctx_panel_new_layer_desc))
            clickDialogAction(context.getString(R.string.crown_ctx_dialog_create), "A")

            clickPanelAction(context.getString(R.string.crown_ctx_panel_new_layer_desc))
            clickDialogAction(context.getString(R.string.crown_ctx_dialog_parent_desc_fmt, "A"))
            clickDialogAction(context.getString(R.string.crown_ctx_dialog_create), "B")

            clickPanelAction(context.getString(R.string.crown_ctx_panel_new_layer_desc))
            clickDialogAction(context.getString(R.string.crown_ctx_dialog_parent_desc_fmt, "B"))
            clickDialogAction(context.getString(R.string.crown_ctx_dialog_create), "C")

            clickPanelAction(context.getString(R.string.crown_ctx_panel_new_layer_desc))
            clickDialogAction(context.getString(R.string.crown_ctx_dialog_create), "D")

            var aId = ""
            var bId = ""
            var cId = ""
            var dId = ""
            var ownedAId = 0L

            scenario.onActivity { activity ->
                val layers = activity.controller().contexts.model.sets.first().layers
                aId = layers.single { it.name == "A" }.id
                bId = layers.single { it.name == "B" }.id
                cId = layers.single { it.name == "C" }.id
                dId = layers.single { it.name == "D" }.id
                assertEquals(listOf(aId, bId, cId), activity.controller().contexts.model.ancestryChain("base", cId))
            }

            // Anti-cycle UI check: open rename dialog for A and verify A/B/C are excluded, while Base & D are present.
            clickPanelAction(context.getString(R.string.crown_ctx_panel_edit_layer_desc_fmt, "A"))
            clickPanelAction(context.getString(R.string.crown_ctx_panel_rename_desc))
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val root = WindowInspector.getGlobalWindowViews().last {
                    it.isShown && it.context.packageName == context.packageName
                }
                val descs = root.allViews.mapNotNull { it.contentDescription?.toString() }.toSet()
                assertTrue(context.getString(R.string.crown_ctx_dialog_parent_desc_fmt, context.getString(R.string.crown_ctx_base_layer)) in descs)
                assertTrue(context.getString(R.string.crown_ctx_dialog_parent_desc_fmt, "D") in descs)
                assertFalse("Self A must be excluded from parent picker", context.getString(R.string.crown_ctx_dialog_parent_desc_fmt, "A") in descs)
                assertFalse("Child B must be excluded from parent picker", context.getString(R.string.crown_ctx_dialog_parent_desc_fmt, "B") in descs)
                assertFalse("Grandchild C must be excluded from parent picker", context.getString(R.string.crown_ctx_dialog_parent_desc_fmt, "C") in descs)
            }
            clickDialogAction(context.getString(R.string.crown_ctx_dialog_cancel))

            // Populate A/B/C/D rules and toggle buttons.
            scenario.onActivity { activity ->
                with(activity.controller()) {
                    assertEquals(aId, contexts.editingLayerId)
                    ownedAId = addElement(DigitalCommonButton.getInitialInfo().apply {
                        put(Element.COLUMN_STRING_ELEMENT_TEXT, "A专属")
                        put(slot, "k45")
                        put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 500)
                        put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 240)
                    }).elementId!!

                    var m = contexts.model
                        .setHiddenInLayer(2L, "base", aId, true)
                        .bind(1L, "base", aId, slot, CrownOverride("k51", "A键"))
                        .bind(1L, "base", bId, slot, CrownOverride("k47", "B键"))
                        .bind(1L, "base", cId, slot, CrownOverride("k48", "C键"))
                        .bind(3L, "base", "", slot, CrownOverride("@toggle:$aId", "A"))
                        .bind(4L, "base", "", slot, CrownOverride("@toggle:$bId", "B"))
                        .bind(5L, "base", "", slot, CrownOverride("@toggle:$cId", "C"))
                        .bind(6L, "base", "", slot, CrownOverride("@toggle:$dId", "D"))
                    assertTrue(contexts.save(m))
                }
            }

            // Switch to C and restore element 2 (hidden in ancestor A) via the real panel restore chip.
            clickPanelAction(context.getString(R.string.crown_ctx_panel_edit_layer_desc_fmt, "C"))
            scenario.onActivity { activity ->
                assertEquals(View.INVISIBLE, activity.controller().findElementById(2L)!!.visibility)
                assertEquals(View.VISIBLE, activity.controller().findElementById(ownedAId)!!.visibility)
            }
            clickHiddenRestoreChip()
            scenario.onActivity { activity ->
                with(activity.controller()) {
                    assertEquals(View.VISIBLE, findElementById(2L)!!.visibility)
                    assertTrue(cId in contexts.model.elementMeta[2L]?.shownLayers.orEmpty())
                }
            }
            clickPanelAction(context.getString(R.string.crown_ctx_panel_close_desc))

            // Enter playtest and exercise real touch flows.
            scenario.onActivity { activity ->
                with(activity.controller()) {
                    val key1 = findElementById(1L)!!
                    val key2 = findElementById(2L)!!
                    val btnA = findElementById(3L)!!
                    val btnB = findElementById(4L)!!
                    val btnC = findElementById(5L)!!
                    val btnD = findElementById(6L)!!
                    val ownedA = findElementById(ownedAId)!!

                    enterPlaytest()

                    // 1) User scenario: Base -> toggle A -> toggle B -> toggle C -> toggle A cascades all off back to Base!
                    btnA.tap()
                    assertEquals(listOf(aId), contexts.activeLayers)
                    assertEquals(View.INVISIBLE, key2.visibility)
                    assertEquals(View.VISIBLE, ownedA.visibility)

                    btnB.tap()
                    assertEquals(listOf(aId, bId), contexts.activeLayers)
                    assertEquals(View.INVISIBLE, key2.visibility)
                    val downB = key1.event(MotionEvent.ACTION_DOWN)
                    assertKeys(47)
                    key1.event(MotionEvent.ACTION_UP, downB)
                    assertKeys()

                    btnC.tap()
                    assertEquals(listOf(aId, bId, cId), contexts.activeLayers)
                    assertEquals(View.VISIBLE, key2.visibility) // C shownLayers restores visibility
                    assertEquals(View.VISIBLE, ownedA.visibility) // Inherited 2 levels down from A
                    val downC = key1.event(MotionEvent.ACTION_DOWN)
                    assertKeys(48)
                    key1.event(MotionEvent.ACTION_UP, downC)
                    assertKeys()

                    // Press toggle A again -> must close A, B, and C cleanly back to Base!
                    btnA.tap()
                    assertTrue("Toggling parent A must cascade off B and C", contexts.activeLayers.isEmpty())
                    assertEquals(View.VISIBLE, key2.visibility)
                    assertEquals(View.INVISIBLE, ownedA.visibility)
                    val downBase = key1.event(MotionEvent.ACTION_DOWN)
                    assertKeys(62)
                    key1.event(MotionEvent.ACTION_UP, downBase)
                    assertKeys()

                    // 2) Sibling stack visibility symmetry & sibling preservation on parent cascade toggle:
                    btnD.tap()
                    assertEquals(listOf(dId), contexts.activeLayers)
                    assertEquals(View.VISIBLE, key2.visibility)

                    btnA.tap()
                    assertEquals(listOf(dId, aId), contexts.activeLayers)
                    assertEquals(View.INVISIBLE, key2.visibility)

                    // Stack D on top of A ([A, D]): key2 hidden in A must NOT pop back up!
                    btnD.tap() // off D -> [aId]
                    btnD.tap() // on D -> [aId, dId]
                    assertEquals(listOf(aId, dId), contexts.activeLayers)
                    assertEquals(
                        "Stacking unrelated sibling D on top of A must not unhide A's hidden control",
                        View.INVISIBLE,
                        key2.visibility
                    )

                    // Add B on top ([aId, dId, bId]), then toggle A -> closes A & B while keeping sibling D!
                    btnB.tap()
                    assertEquals(listOf(aId, dId, bId), contexts.activeLayers)
                    btnA.tap()
                    assertEquals(listOf(dId), contexts.activeLayers)
                    assertEquals(View.VISIBLE, key2.visibility)

                    exitPlaytest()
                }
            }

            // 3) Delete middle layer B via panel -> C must reparent directly to A and keep inheriting from A.
            scenario.onActivity { activity ->
                val chips = arrayListOf<View>()
                activity.window.decorView.findViewsWithText(chips, layerKindDesc, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                assertTrue(chips.first { it.isShown }.performClick())
            }
            instrumentation.waitForIdleSync()
            clickPanelAction(context.getString(R.string.crown_ctx_panel_edit_layer_desc_fmt, "B"))
            clickPanelAction(context.getString(R.string.crown_ctx_panel_delete_desc))
            clickDialogAction(context.getString(R.string.crown_ctx_dialog_delete_confirm))

            scenario.onActivity { activity ->
                with(activity.controller()) {
                    val layers = contexts.model.sets.first().layers
                    assertNull(layers.firstOrNull { it.id == bId })
                    val layerC = layers.single { it.id == cId }
                    assertEquals("Deleting B must reparent C to A", aId, layerC.parentLayerId)
                    assertEquals(listOf(aId, cId), contexts.model.ancestryChain("base", cId))

                    // Clear C's override on key 1 -> now resolves directly to A's k51!
                    val cleared = contexts.model.bind(1L, "base", cId, slot, null)
                    assertTrue(contexts.save(cleared))
                    contexts.setEditingLayer(cId)
                    assertEquals("k51", contexts.resolveForEditingLayer(findElementById(1L)!!, slot)?.tag)
                    assertEquals(View.VISIBLE, findElementById(ownedAId)!!.visibility)
                }
            }
            clickPanelAction(context.getString(R.string.crown_ctx_panel_close_desc))
        }
    }

    @Test
    fun allThreeLocalesStringResourcesHaveConsistentPlaceholdersAndValidFormatting() {
        val locales = listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.TRADITIONAL_CHINESE)
        val fields = R.string::class.java.fields.filter { it.name.startsWith("crown_ctx_") }
        assertTrue("Expected at least 155 crown_ctx_* keys", fields.size >= 155)

        val placeholderRegex = Regex("%(\\d+)\\$([sd])")
        val basePlaceholders = HashMap<String, Set<String>>()

        for (locale in locales) {
            val cfg = Configuration(context.resources.configuration)
            cfg.setLocale(locale)
            val localized = context.createConfigurationContext(cfg)
            for (field in fields) {
                val resId = field.getInt(null)
                val raw = localized.getString(resId)
                assertTrue("Empty string for ${field.name} in $locale", raw.isNotBlank())
                assertFalse(
                    "Corrupted '?' placeholder/separator in ${field.name} ($locale): $raw",
                    raw.contains(" ? ") || raw.contains("1?16")
                )
                val matches = placeholderRegex.findAll(raw).toList()
                val placeholders = matches.map { it.value }.toSet()
                if (locale == Locale.ENGLISH) {
                    basePlaceholders[field.name] = placeholders
                } else {
                    assertEquals(
                        "Placeholder set mismatch for ${field.name} between en and $locale",
                        basePlaceholders[field.name],
                        placeholders
                    )
                }
                if (matches.isNotEmpty()) {
                    val maxIndex = matches.maxOf { it.groupValues[1].toInt() }
                    val argTypes = HashMap<Int, String>()
                    for (m in matches) argTypes[m.groupValues[1].toInt()] = m.groupValues[2]
                    val args = Array<Any>(maxIndex) { idx ->
                        if (argTypes[idx + 1] == "d") 3 else "Sample"
                    }
                    val formatted = localized.getString(resId, *args)
                    assertNotNull(formatted)
                    assertTrue(formatted.isNotBlank())
                }
            }
        }
    }
}
