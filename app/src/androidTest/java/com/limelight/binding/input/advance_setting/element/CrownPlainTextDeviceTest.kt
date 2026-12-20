package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.preference.PreferenceManager
import android.view.View
import android.widget.CompoundButton
import android.widget.FrameLayout
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.R
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.preferences.CrownEditorActivity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Device regressions for section 17.4 plain-text controls and combine-badge preference.
 *
 * Every scenario loads real controls from an isolated SQLite profile and renders the
 * actual inspector preview path into a software bitmap, so pixel assertions cover the
 * same drawing code used by the hold-to-preview surface.
 */
@RunWith(AndroidJUnit4::class)
class CrownPlainTextDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val profileIds = AtomicLong(-System.currentTimeMillis() * 1000L)

    private companion object {
        const val CANVAS_SIZE = 160
        const val THEME_PREFERENCE_KEY = "crown_material_theme_v2"
        val RED = 0xFFFF0000.toInt()
        val GREEN = 0xFF00FF00.toInt()
        val CYAN = 0xFF00FFFF.toInt()
        val SURFACE_BLUE = 0xFF0000FF.toInt()
        val TEXT_COLUMNS = listOf(
            Element.COLUMN_INT_ELEMENT_NORMAL_COLOR,
            Element.COLUMN_INT_ELEMENT_PRESSED_COLOR,
            Element.COLUMN_INT_ELEMENT_BACKGROUND_COLOR,
            Element.COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR,
            Element.COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR
        )
    }

    private fun newProfileId(): Long = profileIds.decrementAndGet()

    private fun withProfile(
        seed: (SuperConfigDatabaseHelper, Long) -> Unit,
        test: (SuperConfigDatabaseHelper, Long) -> Unit
    ) {
        val context = instrumentation.targetContext
        val profileId = newProfileId()
        SuperConfigDatabaseHelper(context).use { db ->
            try {
                db.insertConfig(ContentValues().apply {
                    put("config_id", profileId)
                    put("config_name", "Plain text device test")
                })
                seed(db, profileId)
                test(db, profileId)
            } finally {
                db.deleteConfig(profileId)
            }
        }
    }

    private fun withEditor(profileId: Long, block: (CrownEditorActivity) -> Unit) {
        val intent = CrownEditorActivity.createIntent(instrumentation.targetContext, profileId)
        ActivityScenario.launch<CrownEditorActivity>(intent).use { scenario ->
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity -> block(activity) }
        }
    }

    private fun elements(activity: CrownEditorActivity): List<Element> =
        activity.findViewById<FrameLayout>(R.id.layer_2_element)
            .children.filterIsInstance<Element>().toList()

    private fun controller(element: Element): ElementController =
        Element::class.java.getDeclaredField("elementController").apply { isAccessible = true }
            .get(element) as ElementController

    private fun elementById(activity: CrownEditorActivity, id: Long): Element =
        elements(activity).single { it.elementId == id }

    private fun storedExtras(db: SuperConfigDatabaseHelper, profileId: Long, elementId: Long): JSONObject {
        val raw = db.queryElementAttribute(
            profileId, elementId, Element.COLUMN_STRING_EXTRA_ATTRIBUTES
        ) as String
        return JSONObject(raw)
    }

    private fun anchorExtras(
        theme: CrownMaterialTheme,
        configure: JSONObject.() -> Unit = {}
    ): String = JSONObject().apply {
        put(Element.CROWN_EXTRA_MATERIAL_PRESET, theme.id)
        put(Element.CROWN_EXTRA_REF_WIDTH, 1280)
        put(Element.CROWN_EXTRA_REF_HEIGHT, 720)
        put(Element.CROWN_EXTRA_ANCHOR_X, 0.30)
        put(Element.CROWN_EXTRA_ANCHOR_Y, 0.50)
        put(Element.CROWN_EXTRA_REL_WIDTH, 0.20)
        put(Element.CROWN_EXTRA_REL_HEIGHT, 0.20)
        configure()
    }.toString()

    private fun insertElement(
        db: SuperConfigDatabaseHelper,
        profileId: Long,
        elementId: Long,
        template: ContentValues,
        customize: ContentValues.() -> Unit = {}
    ) {
        val values = ContentValues(template)
        values.put(Element.COLUMN_LONG_CONFIG_ID, profileId)
        values.put(Element.COLUMN_LONG_ELEMENT_ID, elementId)
        values.apply(customize)
        db.insertElement(values)
    }

    private fun insertStyledButton(
        db: SuperConfigDatabaseHelper,
        profileId: Long,
        elementId: Long,
        template: ContentValues,
        label: String,
        theme: CrownMaterialTheme,
        extras: JSONObject.() -> Unit = {},
        customize: ContentValues.() -> Unit = {}
    ) {
        insertElement(db, profileId, elementId, template) {
            put(Element.COLUMN_STRING_ELEMENT_TEXT, label)
            put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, anchorExtras(theme, extras))
            apply(customize)
        }
    }

    private fun buttonTemplates(): List<Pair<Long, ContentValues>> = listOf(
        1L to DigitalCommonButton.getInitialInfo(),
        2L to DigitalSwitchButton.getInitialInfo(),
        3L to DigitalMovableButton.getInitialInfo(),
        4L to DigitalCombineButton.getInitialInfo(),
        5L to GroupButton.getInitialInfo()
    )

    private fun configureColors(
        values: ContentValues,
        normalText: Int,
        pressedText: Int,
        surface: Int = SURFACE_BLUE
    ) {
        values.put(Element.COLUMN_INT_ELEMENT_NORMAL_COLOR, surface)
        values.put(Element.COLUMN_INT_ELEMENT_PRESSED_COLOR, surface)
        values.put(Element.COLUMN_INT_ELEMENT_BACKGROUND_COLOR, surface)
        values.put(Element.COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR, normalText)
        values.put(Element.COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR, pressedText)
    }

    /** Render the real loaded control through the inspector preview path at an exact progress. */
    private fun render(element: Element, progress: Float): IntArray {
        assertTrue("Element ${element.elementId} must be laid out before preview rendering",
            element.width > 0 && element.height > 0)
        val bitmap = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.scale(
                CANVAS_SIZE / element.width.toFloat(),
                CANVAS_SIZE / element.height.toFloat()
            )
            element.drawInspectorPreview(canvas, progress)
            return IntArray(CANVAS_SIZE * CANVAS_SIZE).also {
                bitmap.getPixels(it, 0, CANVAS_SIZE, 0, 0, CANVAS_SIZE, CANVAS_SIZE)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun opaqueBounds(pixels: IntArray): Rect? {
        var left = CANVAS_SIZE
        var top = CANVAS_SIZE
        var right = -1
        var bottom = -1
        for (y in 0 until CANVAS_SIZE) {
            for (x in 0 until CANVAS_SIZE) {
                if (Color.alpha(pixels[y * CANVAS_SIZE + x]) != 0) {
                    if (x < left) left = x
                    if (x > right) right = x
                    if (y < top) top = y
                    if (y > bottom) bottom = y
                }
            }
        }
        return if (right < 0) null else Rect(left, top, right + 1, bottom + 1)
    }

    private fun countPixels(pixels: IntArray, predicate: (Int) -> Boolean): Int =
        pixels.count(predicate)

    private fun isRedPixel(pixel: Int): Boolean =
        Color.alpha(pixel) > 0 &&
            Color.red(pixel) > Color.green(pixel) + 40 &&
            Color.red(pixel) > Color.blue(pixel) + 40

    private fun isGreenPixel(pixel: Int): Boolean =
        Color.alpha(pixel) > 0 &&
            Color.green(pixel) > Color.red(pixel) + 40 &&
            Color.green(pixel) > Color.blue(pixel) + 40

    private fun isCyanPixel(pixel: Int): Boolean =
        Color.alpha(pixel) > 0 &&
            Color.green(pixel) > 180 &&
            Color.blue(pixel) > 180 &&
            Color.red(pixel) < 80

    private fun isSurfaceBluePixel(pixel: Int): Boolean =
        Color.alpha(pixel) > 0 &&
            Color.blue(pixel) > Color.red(pixel) + 40 &&
            Color.blue(pixel) > Color.green(pixel) + 40

    private fun assertPlainGlyphOnly(pixels: IntArray, label: String) {
        val bounds = opaqueBounds(pixels)
            ?: throw AssertionError("$label: expected visible centered text pixels")
        val margins = (CANVAS_SIZE * 0.12f).toInt()
        assertTrue("$label: surface/background leaked to outer area, bounds=$bounds",
            bounds.left >= margins && bounds.top >= margins &&
                bounds.right <= CANVAS_SIZE - margins && bounds.bottom <= CANVAS_SIZE - margins)
        val centerX = (bounds.left + bounds.right) / 2f
        val centerY = (bounds.top + bounds.bottom) / 2f
        assertTrue("$label: text must be horizontally centered, bounds=$bounds",
            abs(centerX - CANVAS_SIZE / 2f) <= CANVAS_SIZE * 0.14f)
        assertTrue("$label: text must be vertically centered, bounds=$bounds",
            abs(centerY - CANVAS_SIZE / 2f) <= CANVAS_SIZE * 0.14f)
    }

    /** Plain text must drop the combine badge and switch indicator even when labels are non-empty. */
    private fun assertNoPlainDecorations(pixels: IntArray, label: String) {
        val badgeLeft = (CANVAS_SIZE * 0.30f).toInt()
        val badgeRight = (CANVAS_SIZE * 0.70f).toInt()
        val badgeTop = (CANVAS_SIZE * 0.70f).toInt()
        val badgeBottom = (CANVAS_SIZE * 0.94f).toInt()
        for (y in badgeTop until badgeBottom) {
            for (x in badgeLeft until badgeRight) {
                assertTrue(
                    "$label: combine badge pixel leaked into plain text at ($x,$y)",
                    Color.alpha(pixels[y * CANVAS_SIZE + x]) == 0
                )
            }
        }
        val dotLeft = (CANVAS_SIZE * 0.68f).toInt()
        val dotRight = (CANVAS_SIZE * 0.97f).toInt()
        val dotTop = (CANVAS_SIZE * 0.02f).toInt()
        val dotBottom = (CANVAS_SIZE * 0.33f).toInt()
        for (y in dotTop until dotBottom) {
            for (x in dotLeft until dotRight) {
                assertTrue(
                    "$label: switch indicator pixel leaked into plain text at ($x,$y)",
                    Color.alpha(pixels[y * CANVAS_SIZE + x]) == 0
                )
            }
        }
    }

    private fun assertFullyTransparent(pixels: IntArray, label: String) {
        assertTrue("$label: expected fully transparent bitmap",
            pixels.all { Color.alpha(it) == 0 })
    }

    private fun diffBounds(first: IntArray, second: IntArray): Rect? {
        var left = CANVAS_SIZE
        var top = CANVAS_SIZE
        var right = -1
        var bottom = -1
        for (y in 0 until CANVAS_SIZE) {
            for (x in 0 until CANVAS_SIZE) {
                val index = y * CANVAS_SIZE + x
                if (first[index] != second[index]) {
                    if (x < left) left = x
                    if (x > right) right = x
                    if (y < top) top = y
                    if (y > bottom) bottom = y
                }
            }
        }
        return if (right < 0) null else Rect(left, top, right + 1, bottom + 1)
    }

    private fun countDiffOutside(
        first: IntArray,
        second: IntArray,
        region: Rect
    ): Int {
        var count = 0
        for (y in 0 until CANVAS_SIZE) {
            for (x in 0 until CANVAS_SIZE) {
                if (region.contains(x, y)) continue
                val index = y * CANVAS_SIZE + x
                if (first[index] != second[index]) count++
            }
        }
        return count
    }

    @Test
    fun plainTextFiveButtonTypesRenderOnlyCenteredGlyphPixels() = withProfile(
        seed = { db, profileId ->
            val labels = listOf("Q", "W", "E", "R", "T")
            buttonTemplates().forEachIndexed { index, (id, template) ->
                insertStyledButton(
                    db, profileId, id, template, labels[index],
                    CrownMaterialTheme.PLAIN_TEXT,
                    customize = { configureColors(this, RED, GREEN) }
                )
            }
        }
    ) { db, profileId ->
        withEditor(profileId) { activity ->
            val loaded = elements(activity)
            assertEquals("All five button types load from the isolated profile", 5, loaded.size)
            assertEquals(
                setOf(
                    Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON,
                    Element.ELEMENT_TYPE_DIGITAL_SWITCH_BUTTON,
                    Element.ELEMENT_TYPE_DIGITAL_MOVABLE_BUTTON,
                    Element.ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON,
                    Element.ELEMENT_TYPE_GROUP_BUTTON
                ),
                loaded.map { it.elementType }.toSet()
            )
            val ctrl = controller(loaded.first())
            for (element in loaded) {
                ctrl.setSelectedElement(element)
                val label = element::class.java.simpleName
                assertEquals("$label uses plain_text", CrownMaterialTheme.PLAIN_TEXT.id,
                    element.crownMaterialPresetId())
                assertEquals("$label keeps plain_text in the database",
                    CrownMaterialTheme.PLAIN_TEXT.id,
                    storedExtras(db, profileId, element.elementId!!)
                        .optString(Element.CROWN_EXTRA_MATERIAL_PRESET))
                if (element is DigitalCombineButton) {
                    assertTrue("Combine badge defaults to enabled for new keys",
                        element.showCombineBadge())
                }

                val idle = render(element, 0f)
                assertPlainGlyphOnly(idle, "$label idle")
                assertNoPlainDecorations(idle, "$label idle")
                assertTrue("$label idle draws the normal text color",
                    countPixels(idle, ::isRedPixel) > 10)
                assertEquals("$label idle must not draw its blue surface",
                    0, countPixels(idle, ::isSurfaceBluePixel))

                val pressed = render(element, 1f)
                assertPlainGlyphOnly(pressed, "$label pressed")
                assertNoPlainDecorations(pressed, "$label pressed")
                assertTrue("$label pressed uses the pressed text color directly",
                    countPixels(pressed, ::isGreenPixel) > 10)
                assertEquals("$label pressed must not draw its blue surface",
                    0, countPixels(pressed, ::isSurfaceBluePixel))
                assertFalse("$label pressed pixels differ when colors differ",
                    idle.contentEquals(pressed))
            }
        }
    }

    @Test
    fun emptyLabelsRemainFullyTransparentInPlainText() = withProfile(
        seed = { db, profileId ->
            buttonTemplates().forEach { (id, template) ->
                insertStyledButton(
                    db, profileId, id, template, "",
                    CrownMaterialTheme.PLAIN_TEXT,
                    extras = {
                        put(Element.CROWN_EXTRA_ICON, CrownSurfaceRenderer.ICON_KEYBOARD)
                        put(Element.CROWN_EXTRA_CONTENT_MODE, Element.CROWN_CONTENT_MODE_ICON)
                    },
                    customize = { configureColors(this, RED, GREEN) }
                )
            }
        }
    ) { _, profileId ->
        withEditor(profileId) { activity ->
            val loaded = elements(activity)
            assertEquals(5, loaded.size)
            val ctrl = controller(loaded.first())
            for (element in loaded) {
                ctrl.setSelectedElement(element)
                val label = element::class.java.simpleName
                assertFullyTransparent(render(element, 0f), "$label empty idle")
                assertFullyTransparent(render(element, 0.5f), "$label empty half-pressed")
                assertFullyTransparent(render(element, 1f), "$label empty pressed")
            }
        }
    }

    @Test
    fun matchingPressColorsStayCompletelyStaticAcrossAllButtonTypes() = withProfile(
        seed = { db, profileId ->
            val labels = listOf("A", "S", "D", "F", "G")
            buttonTemplates().forEachIndexed { index, (id, template) ->
                insertStyledButton(
                    db, profileId, id, template, labels[index],
                    CrownMaterialTheme.PLAIN_TEXT,
                    customize = { configureColors(this, CYAN, CYAN) }
                )
            }
        }
    ) { _, profileId ->
        withEditor(profileId) { activity ->
            val loaded = elements(activity)
            assertEquals(5, loaded.size)
            val ctrl = controller(loaded.first())
            for (element in loaded) {
                ctrl.setSelectedElement(element)
                val label = element::class.java.simpleName
                val idle = render(element, 0f)
                assertPlainGlyphOnly(idle, "$label static idle")
                assertNoPlainDecorations(idle, "$label static idle")
                assertTrue("$label static glyph remains visible",
                    countPixels(idle, ::isCyanPixel) > 10)
                for (progress in listOf(0.25f, 0.5f, 0.75f, 1f)) {
                    val frame = render(element, progress)
                    assertTrue("$label is pixel-identical at press progress $progress",
                        idle.contentEquals(frame))
                }
                assertFalse("Preview rendering never presses the live view", element.isPressed)
            }
        }
    }

    @Test
    fun combineBadgeTogglePersistsAndSurvivesEditorReload() = withProfile(
        seed = { db, profileId ->
            insertStyledButton(
                db, profileId, 1L, DigitalCombineButton.getInitialInfo(), "C",
                CrownMaterialTheme.FROSTED_GLASS,
                customize = {
                    put(Element.COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR, 0xFFFFFFFF.toInt())
                    put(Element.COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR, 0xFFFFFFFF.toInt())
                }
            )
        }
    ) { db, profileId ->
        lateinit var shownPixels: IntArray
        lateinit var hiddenPixels: IntArray
        withEditor(profileId) { activity ->
            val combine = elementById(activity, 1L)
            controller(combine).setSelectedElement(combine)
            assertTrue("Badge defaults to shown when the extra key is absent",
                combine.showCombineBadge())
            assertFalse("Database omits the badge key until toggled",
                storedExtras(db, profileId, 1L)
                    .has(Element.CROWN_EXTRA_SHOW_COMBINE_BADGE))

            shownPixels = render(combine, 0f)
            val page = combine.getInfoPage()
            controller(combine).toggleInfoPage(page)
            page.endAnimator()
            val toggle = requireNotNull(page.findViewWithTag<CompoundButton>("crown_inspector_combine_badge_switch"))
            assertTrue(toggle.isShown && toggle.isEnabled && toggle.isChecked)
            toggle.performClick()
            assertFalse(combine.showCombineBadge())
            val stored = storedExtras(db, profileId, 1L)
            assertTrue("Badge toggle persists into extras",
                stored.has(Element.CROWN_EXTRA_SHOW_COMBINE_BADGE))
            assertFalse(stored.getBoolean(Element.CROWN_EXTRA_SHOW_COMBINE_BADGE))
            hiddenPixels = render(combine, 0f)

            assertFalse("Hiding the badge changes preview pixels",
                shownPixels.contentEquals(hiddenPixels))
            val diff = diffBounds(shownPixels, hiddenPixels)
            assertNotNull("Badge difference has visible bounds", diff)
            assertTrue("Badge pixels sit in the lower center of the key, diff=$diff",
                diff!!.top >= (CANVAS_SIZE * 0.60f).toInt() &&
                    diff.left >= (CANVAS_SIZE * 0.20f).toInt() &&
                    diff.right <= (CANVAS_SIZE * 0.80f).toInt())
            val badgeRegion = Rect(
                (CANVAS_SIZE * 0.20f).toInt(),
                (CANVAS_SIZE * 0.60f).toInt(),
                (CANVAS_SIZE * 0.80f).toInt(),
                CANVAS_SIZE
            )
            assertEquals("Only badge pixels change; text and surface stay identical",
                0, countDiffOutside(shownPixels, hiddenPixels, badgeRegion))
        }

        withEditor(profileId) { activity ->
            val combine = elementById(activity, 1L)
            controller(combine).setSelectedElement(combine)
            assertFalse("Hidden badge preference survives reopening the editor",
                combine.showCombineBadge())
            assertFalse(storedExtras(db, profileId, 1L)
                .getBoolean(Element.CROWN_EXTRA_SHOW_COMBINE_BADGE))
            assertTrue("Reloaded preview matches the hidden-badge bitmap",
                hiddenPixels.contentEquals(render(combine, 0f)))

            combine.setShowCombineBadge(true)
            assertTrue(combine.showCombineBadge())
            assertTrue("Database records the restored shown preference",
                storedExtras(db, profileId, 1L)
                    .getBoolean(Element.CROWN_EXTRA_SHOW_COMBINE_BADGE))
            assertTrue("Restoring the preference restores the original badge pixels",
                shownPixels.contentEquals(render(combine, 0f)))
            val page = combine.getInfoPage()
            controller(combine).toggleInfoPage(page)
            page.endAnimator()
            val toggle = requireNotNull(page.findViewWithTag<CompoundButton>("crown_inspector_combine_badge_switch"))
            fun choose(theme: CrownMaterialTheme) {
                val chip = requireNotNull(page.findViewWithTag<View>("crown_inspector_theme_chip_${theme.id}"))
                assertTrue(chip.isShown && chip.performClick())
                assertTrue(chip.isSelected)
                assertEquals(theme.id, storedExtras(db, profileId, 1L).getString(Element.CROWN_EXTRA_MATERIAL_PRESET))
            }
            choose(CrownMaterialTheme.PLAIN_TEXT)
            assertFalse(toggle.isEnabled || toggle.isChecked)
            assertTrue(combine.showCombineBadge())
            choose(CrownMaterialTheme.FROSTED_GLASS)
            assertTrue(toggle.isEnabled && toggle.isChecked)
        }
    }

    @Test
    fun globalPlainThemeMarksButtonsOnlyAndKeepsNonButtonsUntouched() {
        val context = instrumentation.targetContext
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val hadSavedTheme = preferences.contains(THEME_PREFERENCE_KEY)
        val savedTheme = preferences.getString(THEME_PREFERENCE_KEY, null)

        try {
            withProfile(
                seed = { db, profileId ->
                    val labels = listOf("Q", "W", "E", "R", "T")
                    buttonTemplates().forEachIndexed { index, (id, template) ->
                        insertStyledButton(
                            db, profileId, id, template, labels[index],
                            CrownMaterialTheme.FROSTED_GLASS,
                            extras = {
                                put("historicalMarker", "keep-$id")
                                if (template.getAsInteger(Element.COLUMN_INT_ELEMENT_TYPE) ==
                                    Element.ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON) {
                                    put(Element.CROWN_EXTRA_SHOW_COMBINE_BADGE, false)
                                }
                            },
                            customize = { configureColors(this, RED, GREEN) }
                        )
                    }
                    insertStyledButton(
                        db, profileId, 6L, DigitalPad.getInitialInfo(), "",
                        CrownMaterialTheme.CYBER_GLOW,
                        extras = {
                            put("historicalMarker", "dpd-keep")
                            put(Element.CROWN_EXTRA_REF_WIDTH, 1280)
                        },
                        customize = {
                            put(Element.COLUMN_INT_ELEMENT_NORMAL_COLOR, 0xFFAA4411.toInt())
                            put(Element.COLUMN_INT_ELEMENT_PRESSED_COLOR, 0xFF11CC88.toInt())
                            put(Element.COLUMN_INT_ELEMENT_BACKGROUND_COLOR, 0x66112233)
                            put(Element.COLUMN_INT_ELEMENT_WIDTH, 180)
                            put(Element.COLUMN_INT_ELEMENT_HEIGHT, 180)
                        }
                    )
                }
            ) { db, profileId ->
                withEditor(profileId) { activity ->
                    val all = elements(activity)
                    assertEquals(6, all.size)
                    val buttons = all.filter { it.elementType in 0..4 }.sortedBy { it.elementId }
                    val nonButton = all.single { it.elementType == Element.ELEMENT_TYPE_DIGITAL_PAD }
                    assertEquals(5, buttons.size)
                    val ctrl = controller(buttons.first())

                    val beforeColors = buttons.associate { element ->
                        element.elementId!! to TEXT_COLUMNS.map {
                            db.queryElementAttribute(profileId, element.elementId!!, it)
                        }
                    }
                    val nonButtonBeforeRow =
                        HashMap(db.queryAllElementAttributes(profileId, nonButton.elementId!!))
                    val nonButtonBeforePixels = run {
                        ctrl.setSelectedElement(nonButton)
                        render(nonButton, 0f)
                    }
                    assertTrue("Non-button preview has visible effect pixels",
                        countPixels(nonButtonBeforePixels) { Color.alpha(it) != 0 } > 0)

                    ctrl.setSelectedElement(buttons.first())
                    ctrl.toggleMultiSelectMode()
                    ctrl.handleElementTapInEditMode(nonButton)
                    assertEquals(2, ctrl.getMultiSelectionCount())
                    ctrl.applyMaterialThemeToSelection(CrownMaterialTheme.PLAIN_TEXT)
                    assertEquals("plain_text", buttons.first().crownMaterialPresetId())
                    assertEquals(CrownMaterialTheme.FROSTED_GLASS.id, buttons.last().crownMaterialPresetId())
                    assertEquals(CrownMaterialTheme.CYBER_GLOW.id, nonButton.crownMaterialPresetId())
                    ctrl.toggleMultiSelectMode()
                    ctrl.applyMaterialThemeToAll(CrownMaterialTheme.PLAIN_TEXT)
                    assertEquals(CrownMaterialTheme.PLAIN_TEXT, ctrl.materialTheme)
                    assertEquals(CrownMaterialTheme.PLAIN_TEXT, CrownMaterialTheme.current(context))
                    assertEquals(CrownMaterialTheme.PLAIN_TEXT.id,
                        preferences.getString(THEME_PREFERENCE_KEY, null))

                    for (element in buttons) {
                        ctrl.setSelectedElement(element)
                        val id = element.elementId!!
                        val label = element::class.java.simpleName
                        assertEquals("$label is marked plain_text",
                            CrownMaterialTheme.PLAIN_TEXT.id, element.crownMaterialPresetId())
                        val extras = storedExtras(db, profileId, id)
                        assertEquals(CrownMaterialTheme.PLAIN_TEXT.id,
                            extras.optString(Element.CROWN_EXTRA_MATERIAL_PRESET))
                        assertEquals("Switching to plain preserves historical extras",
                            "keep-$id", extras.optString("historicalMarker"))
                        assertEquals("Switching to plain leaves stored colors untouched",
                            beforeColors.getValue(id),
                            TEXT_COLUMNS.map { db.queryElementAttribute(profileId, id, it) })

                        val idle = render(element, 0f)
                        assertPlainGlyphOnly(idle, "$label global plain idle")
                        assertNoPlainDecorations(idle, "$label global plain idle")
                        assertTrue("$label keeps its existing normal text color",
                            countPixels(idle, ::isRedPixel) > 10)
                        assertTrue("$label global plain pressed uses existing pressed color",
                            countPixels(render(element, 1f), ::isGreenPixel) > 10)
                    }

                    val combine = buttons.single { it is DigitalCombineButton }
                    assertFalse("User's hidden badge preference is retained under plain",
                        combine.showCombineBadge())
                    assertFalse(storedExtras(db, profileId, combine.elementId!!)
                        .getBoolean(Element.CROWN_EXTRA_SHOW_COMBINE_BADGE))

                    assertEquals("Non-button database row is completely untouched",
                        nonButtonBeforeRow,
                        HashMap(db.queryAllElementAttributes(profileId, nonButton.elementId!!)))
                    ctrl.setSelectedElement(nonButton)
                    assertTrue("Non-button preview is pixel-identical after global plain theme",
                        nonButtonBeforePixels.contentEquals(render(nonButton, 0f)))

                    ctrl.toggleAddDrawer()
                    val gamepad = requireNotNull(activity.findViewById<View>(R.id.page_edit_bundle_gamepad))
                    assertTrue(gamepad.performClick())
                    val added = elements(activity).filterNot { it in all }
                    assertEquals(2, added.count { it is AnalogStick })
                    assertEquals(1, added.count { it is DigitalPad })
                    assertTrue(added.any { it is DigitalCommonButton })
                    for (item in added) {
                        val expected = if (item is DigitalCommonButton) CrownMaterialTheme.PLAIN_TEXT
                            else CrownMaterialTheme.FROSTED_GLASS
                        assertEquals(expected.id, item.crownMaterialPresetId())
                        assertEquals(expected.id, storedExtras(db, profileId, item.elementId!!)
                            .getString(Element.CROWN_EXTRA_MATERIAL_PRESET))
                    }

                    // Switch back to a legacy theme. Legacy global themes still apply to every
                    // control, but the user's hidden badge choice must survive the round-trip.
                    ctrl.applyMaterialThemeToAll(CrownMaterialTheme.FROSTED_GLASS)
                    assertEquals(CrownMaterialTheme.FROSTED_GLASS, ctrl.materialTheme)
                    assertEquals(CrownMaterialTheme.FROSTED_GLASS, CrownMaterialTheme.current(context))
                    ctrl.setSelectedElement(combine)
                    assertFalse("Hidden badge preference survives theme round-trip",
                        combine.showCombineBadge())
                    val hiddenAfterRestore = render(combine, 0f)
                    combine.setShowCombineBadge(true)
                    val shownAfterRestore = render(combine, 0f)
                    assertFalse("Restored theme renders the badge when preference is enabled",
                        hiddenAfterRestore.contentEquals(shownAfterRestore))
                    combine.setShowCombineBadge(false)
                    assertTrue("Restored theme hides the badge again",
                        hiddenAfterRestore.contentEquals(render(combine, 0f)))

                }
            }
        } finally {
            val editor = preferences.edit()
            if (hadSavedTheme) editor.putString(THEME_PREFERENCE_KEY, savedTheme)
            else editor.remove(THEME_PREFERENCE_KEY)
            assertTrue("Failed to restore global theme preference", editor.commit())
            assertEquals("Theme preference presence must be restored exactly",
                hadSavedTheme, preferences.contains(THEME_PREFERENCE_KEY))
            assertEquals("Theme preference value must be restored exactly",
                savedTheme, preferences.getString(THEME_PREFERENCE_KEY, null))
        }
    }

    @Test
    fun plainTextThemeSupportsOnlyButtonTypesAndNewNonButtonsKeepFrostedColors() {
        val context = instrumentation.targetContext
        val plain = CrownMaterialTheme.PLAIN_TEXT
        assertEquals("plain_text", plain.id)
        assertEquals(plain, CrownMaterialTheme.fromId("plain_text"))
        assertTrue("Plain text theme has a label",
            context.getString(plain.labelRes).isNotBlank())

        val buttonTypes = 0..4
        val otherTypes = listOf(20, 30, 31, 32, 33, 50, 54)
        for (type in buttonTypes) {
            assertTrue("Plain text supports button type $type", plain.supports(type))
        }
        for (type in otherTypes) {
            assertFalse("Plain text must not claim non-button type $type", plain.supports(type))
        }
        val allTypes = buttonTypes.toList() + otherTypes
        for (theme in CrownMaterialTheme.values()) {
            if (theme == plain) continue
            for (type in allTypes) {
                assertTrue("${theme.id} remains compatible with type $type", theme.supports(type))
            }
        }

        val buttonValues = ContentValues().apply {
            put(Element.COLUMN_INT_ELEMENT_TYPE, Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON)
        }
        plain.applyColorsToContentValues(buttonValues)
        assertEquals(plain.defaultNormalColor,
            buttonValues.getAsInteger(Element.COLUMN_INT_ELEMENT_NORMAL_COLOR))
        assertEquals(plain.defaultPressedColor,
            buttonValues.getAsInteger(Element.COLUMN_INT_ELEMENT_PRESSED_COLOR))
        assertEquals(plain.defaultBackgroundColor,
            buttonValues.getAsInteger(Element.COLUMN_INT_ELEMENT_BACKGROUND_COLOR))
        assertEquals(plain.defaultNormalTextColor,
            buttonValues.getAsInteger(Element.COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR))
        assertEquals(plain.defaultPressedTextColor,
            buttonValues.getAsInteger(Element.COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR))
        val defaultText = plain.defaultNormalTextColor
        assertTrue("New plain keys default to white text",
            Color.red(defaultText) == 255 && Color.green(defaultText) == 255 &&
                Color.blue(defaultText) == 255 && Color.alpha(defaultText) >= 0xE0)

        val nonButtonValues = ContentValues().apply {
            put(Element.COLUMN_INT_ELEMENT_TYPE, Element.ELEMENT_TYPE_ANALOG_STICK)
        }
        plain.applyColorsToContentValues(nonButtonValues)
        val frosted = CrownMaterialTheme.FROSTED_GLASS
        assertEquals("New non-button keys fall back to frosted normal color",
            frosted.defaultNormalColor,
            nonButtonValues.getAsInteger(Element.COLUMN_INT_ELEMENT_NORMAL_COLOR))
        assertEquals(frosted.defaultPressedColor,
            nonButtonValues.getAsInteger(Element.COLUMN_INT_ELEMENT_PRESSED_COLOR))
        assertEquals(frosted.defaultBackgroundColor,
            nonButtonValues.getAsInteger(Element.COLUMN_INT_ELEMENT_BACKGROUND_COLOR))
        assertEquals(frosted.defaultNormalTextColor,
            nonButtonValues.getAsInteger(Element.COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR))
        assertEquals(frosted.defaultPressedTextColor,
            nonButtonValues.getAsInteger(Element.COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR))
    }
}
