package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.binding.input.advance_setting.share.CrownCompatibleBindings
import com.limelight.binding.input.advance_setting.share.CrownProfileShareManager
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.utils.MathUtils
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-level SQLite -> share -> install/merge regression using only temporary negative
 * config IDs and precisely deleting any config created by test imports in finally.
 */
@RunWith(AndroidJUnit4::class)
class CrownSharingDeviceTest {
    private val testContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val comboMacro: String by lazy {
        CrownBindingActions.encodeMacro(listOf(
            CrownBindingActions.Step.Input("k51", true),
            CrownBindingActions.Step.Input("k32", true),
            CrownBindingActions.Step.Wait(40),
            CrownBindingActions.Step.Input("k32", false),
            CrownBindingActions.Step.Input("k51", false)
        ))
    }

    private val wheelMacro: String by lazy {
        CrownBindingActions.encodeMacro(listOf(
            CrownBindingActions.Step.Input("k32", true),
            CrownBindingActions.Step.Wait(80),
            CrownBindingActions.Step.Input("k32", false)
        ))
    }

    private val wheelMacroStored: String get() = wheelMacro.replace(",", "%2C")

    private val wheelStoredValue: String
        get() = listOf("k51", wheelMacroStored, "k29", WHEEL_RETIRED_SEGMENT).joinToString(",")

    private val wheelExtrasJson: String by lazy {
        val initial = WheelPad.getInitialInfo().getAsString(Element.COLUMN_STRING_EXTRA_ATTRIBUTES)
        JSONObject(initial)
            .put("segmentNames", JSONArray().put("普攻").put(WHEEL_LABEL_MACRO).put("治疗").put(WHEEL_LABEL_RETIRED))
            .put("crownUnknownField", JSONObject().put("keep", true).put("note", "未知字段"))
            .toString()
    }

    @Test
    fun shareBundleInstallsAndMergesWithSafeBindingsAndLosslessRestore() = withIsolatedDatabase { db, scope ->
        val sourceId = insertSourceProfile(db, scope)
        val sourceRows = rawRows(db, sourceId)
        val sourcePayload = db.exportConfig(sourceId)
        val sourceIds = db.queryAllElementIds(sourceId)
        val sourceNormalized = normalizedByType(db, sourceId, sourceIds)

        assertEquals(4, sourceNormalized.size)
        val labels = CrownCompatibleBindings.affectedLabels(sourcePayload)
        assertEquals(EXPECTED_LABELS.size, labels.size)
        assertEquals(EXPECTED_LABELS, labels.toSet())

        val encodedPayload = CrownCompatibleBindings.encode(sourcePayload)
        assertFalse("Original payload must not gain compatibility extension",
            JSONObject(sourcePayload).has(EXTENSION_KEY))
        assertTrue("Compatibility payload must carry original bindings",
            JSONObject(encodedPayload).has(EXTENSION_KEY))
        CrownProfileShareManager.validatePayload(encodedPayload)
        assertSafeProjection(sourcePayload, encodedPayload)
        assertTrue("Safe projection must not expose unsupported actions",
            CrownCompatibleBindings.affectedLabels(encodedPayload).isEmpty())
        assertSourceUnchanged(db, sourceId, sourceRows, sourcePayload)

        val bundle = CrownProfileShareManager.createBundle(
            profileName = SHARE_NAME,
            payload = sourcePayload,
            metadata = exportMetadata(),
            displayMetadata = CrownProfileShareManager.BundleDisplayMetadata(
                summary = "真实配置分享",
                authorName = "Crown Tester",
                gameName = "Test Game",
                tags = listOf("regression", "macro")
            )
        )
        val bundleRoot = JSONObject(bundle)
        assertEquals(CrownProfileShareManager.BUNDLE_KIND, bundleRoot.getString("kind"))
        assertEquals(1, bundleRoot.getInt("schemaVersion"))
        assertEquals(SHARE_NAME, bundleRoot.getString("name"))
        assertEquals(testContext.packageName, bundleRoot.getString("packageName"))
        val bundleProfile = bundleRoot.getJSONObject("profile")
        assertEquals(SHARE_NAME, bundleProfile.getString("name"))
        assertEquals(encodedPayload, bundleProfile.getString("payload"))
        assertBundleHasNoSensitiveFields(bundle, bundleRoot)
        assertSourceUnchanged(db, sourceId, sourceRows, sourcePayload)

        val tamperedSha = JSONObject(bundle).apply {
            getJSONObject("profile").put("payloadSha256", "0".repeat(64))
        }.toString()
        assertShareRejected("Tampered bundle sha256 must be rejected") {
            CrownProfileShareManager.parseImportText(tamperedSha)
        }
        val maliciousExtension = JSONObject(encodedPayload).apply {
            getJSONArray(EXTENSION_KEY).getJSONObject(0).put("field", "element_text")
        }.toString()
        assertShareRejected("Extension must not overwrite non-binding fields") {
            CrownCompatibleBindings.decode(maliciousExtension)
        }

        val imported = CrownProfileShareManager.parseImportText(bundle)
        assertEquals(SHARE_NAME, imported.name)
        assertEquals(SHARE_NAME, imported.installName)
        assertEquals(10, imported.payloadInfo.version)
        assertEquals(4, imported.payloadInfo.elementCount)
        assertPayloadEquivalent(sourcePayload, imported.payload)
        assertSourceUnchanged(db, sourceId, sourceRows, sourcePayload)

        val v2Imported = CrownProfileShareManager.parseImportText(
            JSONObject(bundle).put("schemaVersion", 2).toString()
        )
        assertPayloadEquivalent(sourcePayload, v2Imported.payload)
        assertShareRejected("Future bundle schema versions must be rejected") {
            CrownProfileShareManager.parseImportText(
                JSONObject(bundle).put("schemaVersion", 3).toString()
            )
        }

        // Same install path as CrownStoreActivity.installCrownShareAsNew.
        val installPayload = CrownProfileShareManager.payloadForInstallAsNew(imported)
        val installRoot = JSONObject(installPayload)
        assertFalse(installRoot.has(EXTENSION_KEY))
        CrownProfileShareManager.validatePayload(installPayload)
        assertEquals(SHARE_NAME,
            JSONObject(installRoot.getString("settings")).getString("config_name"))
        val beforeInstall = db.queryAllConfigIds().toSet()
        assertEquals(0, db.importConfig(installPayload))
        val installedId = scope.trackCreatedConfig(beforeInstall)
        assertTrue("Installed profile must receive a fresh ID", installedId != sourceId)
        assertEquals(SHARE_NAME, db.queryConfigAttribute(installedId, "config_name", null))
        assertEquals(
            configAttributes(db, sourceId).filterKeys { it != "config_name" },
            configAttributes(db, installedId).filterKeys { it != "config_name" }
        )
        val installedIds = db.queryAllElementIds(installedId)
        assertEquals(4, installedIds.size)
        assertElementsMatch(db, sourceNormalized, installedId, installedIds, "installed share")
        assertRestoredBindings(db, installedId, installedIds)
        assertSourceUnchanged(db, sourceId, sourceRows, sourcePayload)

        // Same merge path as CrownStoreActivity.showCrownShareMergeTargetDialog.
        val mergeTargetId = createTargetProfile(db, scope)
        val targetRowsBefore = rawRows(db, mergeTargetId)
        val targetIdsBefore = db.queryAllElementIds(mergeTargetId).toSet()
        val targetConfigBefore = configAttributes(db, mergeTargetId)
        assertEquals(0, db.mergeConfig(imported.payload, mergeTargetId))
        val targetIdsAfter = db.queryAllElementIds(mergeTargetId).toSet()
        assertTrue(targetIdsAfter.containsAll(targetIdsBefore))
        val mergedIds = targetIdsAfter - targetIdsBefore
        assertEquals(4, mergedIds.size)
        assertRowsByIdUnchanged(db, mergeTargetId, targetIdsBefore, targetRowsBefore)
        assertEquals(targetConfigBefore, configAttributes(db, mergeTargetId))
        assertElementsMatch(db, sourceNormalized, mergeTargetId, mergedIds, "merged share")
        assertRestoredBindings(db, mergeTargetId, mergedIds)
        assertSourceUnchanged(db, sourceId, sourceRows, sourcePayload)
    }

    @Test
    fun legacyCompatibleExportImportsAndMergesWithoutTouchingOriginal() = withIsolatedDatabase { db, scope ->
        val sourceId = insertSourceProfile(db, scope)
        val sourceRows = rawRows(db, sourceId)
        val sourcePayload = db.exportConfig(sourceId)
        val sourceNormalized = normalizedByType(db, sourceId, db.queryAllElementIds(sourceId))

        val legacyExport = CrownCompatibleBindings.encode(sourcePayload)
        assertEquals(EXPECTED_LABELS, CrownCompatibleBindings.affectedLabels(sourcePayload).toSet())
        assertSafeProjection(sourcePayload, legacyExport)
        assertFalse(JSONObject(sourcePayload).has(EXTENSION_KEY))
        assertSourceUnchanged(db, sourceId, sourceRows, sourcePayload)

        // A pre-extension legacy file is accepted byte-for-byte.
        assertEquals(sourcePayload, CrownCompatibleBindings.decode(sourcePayload))

        // Matches readValidatedLegacyConfig: validate compatible payload, then decode before import.
        CrownProfileShareManager.validatePayload(legacyExport)
        val decodedExport = CrownCompatibleBindings.decode(legacyExport)
        assertPayloadEquivalent(sourcePayload, decodedExport)
        assertSourceUnchanged(db, sourceId, sourceRows, sourcePayload)

        val beforeImport = db.queryAllConfigIds().toSet()
        assertEquals(0, db.importConfig(decodedExport))
        val importedId = scope.trackCreatedConfig(beforeImport)
        val importedIds = db.queryAllElementIds(importedId)
        assertEquals(4, importedIds.size)
        assertElementsMatch(db, sourceNormalized, importedId, importedIds, "legacy import")
        assertRestoredBindings(db, importedId, importedIds)
        assertSourceUnchanged(db, sourceId, sourceRows, sourcePayload)

        // Matches readValidatedLegacyConfig followed by mergeConfig.
        val legacyTargetId = createTargetProfile(db, scope)
        val legacyTargetRowsBefore = rawRows(db, legacyTargetId)
        val legacyTargetIdsBefore = db.queryAllElementIds(legacyTargetId).toSet()
        val legacyTargetConfigBefore = configAttributes(db, legacyTargetId)
        val validatedLegacyMerge = CrownCompatibleBindings.decode(legacyExport)
        assertEquals(0, db.mergeConfig(validatedLegacyMerge, legacyTargetId))
        val legacyTargetIdsAfter = db.queryAllElementIds(legacyTargetId).toSet()
        assertTrue(legacyTargetIdsAfter.containsAll(legacyTargetIdsBefore))
        val legacyMergedIds = legacyTargetIdsAfter - legacyTargetIdsBefore
        assertEquals(4, legacyMergedIds.size)
        assertRowsByIdUnchanged(db, legacyTargetId, legacyTargetIdsBefore, legacyTargetRowsBefore)
        assertEquals(legacyTargetConfigBefore, configAttributes(db, legacyTargetId))
        assertElementsMatch(db, sourceNormalized, legacyTargetId, legacyMergedIds, "legacy merge")
        assertRestoredBindings(db, legacyTargetId, legacyMergedIds)
        assertSourceUnchanged(db, sourceId, sourceRows, sourcePayload)

        // Old raw files without crownBindingsV1 still import directly with all actions intact.
        val beforeRawImport = db.queryAllConfigIds().toSet()
        assertEquals(0, db.importConfig(sourcePayload))
        val rawImportedId = scope.trackCreatedConfig(beforeRawImport)
        val rawImportedIds = db.queryAllElementIds(rawImportedId)
        assertEquals(4, rawImportedIds.size)
        assertElementsMatch(db, sourceNormalized, rawImportedId, rawImportedIds, "raw old import")
        assertRestoredBindings(db, rawImportedId, rawImportedIds)
        assertSourceUnchanged(db, sourceId, sourceRows, sourcePayload)
    }

    @Test
    fun syncBackupProjectsBindingsAndRestoresPortableSwitchesBeforeRemapping() = withIsolatedDatabase { db, scope ->
        val source = insertSourceProfile(db, scope)
        db.updateElement(source, 102L, ContentValues().apply {
            put(Element.COLUMN_STRING_ELEMENT_UP_VALUE, "DCS:42")
        })
        val backup = com.limelight.binding.input.advance_setting.DirectConfigTransfer.forBackup(
            db.exportConfig(source), mapOf(42L to "other-profile"))
        val safe = JSONObject(backup)
        val rows = safe.getString("elements")
        assertFalse(rows.contains("CMAC:"))
        assertFalse(rows.contains("DCS:"))
        val before = db.queryAllConfigIds().toSet()
        assertEquals(0, db.importConfigForBackup(backup))
        val restored = scope.trackCreatedConfig(before)
        val combo = db.queryAllElementIds(restored).single {
            db.queryElementAttribute(restored, it, Element.COLUMN_STRING_ELEMENT_TEXT) == COMBO_TEXT
        }
        assertEquals(comboMacro, db.queryElementAttribute(restored, combo, Element.COLUMN_STRING_ELEMENT_VALUE))
        assertEquals("DCS:p:other-profile", db.queryElementAttribute(restored, combo, Element.COLUMN_STRING_ELEMENT_UP_VALUE))
        safe.getJSONArray(EXTENSION_KEY).getJSONObject(0).put("field", "element_text")
        CrownProfileShareManager.validatePayload(safe.toString())
        assertTrue(db.importConfigForBackup(safe.toString()) != 0)
        assertEquals(before + restored, db.queryAllConfigIds().toSet())
    }

    @Test
    fun ordinaryProfilePayloadStaysByteIdenticalThroughShareAndLegacyPaths() = withIsolatedDatabase { db, scope ->
        val profileId = scope.newNegativeId()
        db.insertConfig(ContentValues().apply {
            put("config_id", profileId)
            put("config_name", "普通配置")
        })
        db.insertElement(DigitalCommonButton.getInitialInfo().apply {
            put("config_id", profileId)
            put("element_id", 1L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, ORDINARY_TEXT)
            put(Element.COLUMN_STRING_ELEMENT_VALUE, ORDINARY_KEY)
        })
        val rowsBefore = rawRows(db, profileId)
        val payload = db.exportConfig(profileId)

        assertTrue(CrownCompatibleBindings.affectedLabels(payload).isEmpty())
        assertEquals(payload, CrownCompatibleBindings.encode(payload))
        assertEquals(payload, CrownCompatibleBindings.decode(payload))
        CrownProfileShareManager.validatePayload(payload)

        val bundle = CrownProfileShareManager.createBundle("普通分享", payload, exportMetadata())
        val root = JSONObject(bundle)
        assertEquals(1, root.getInt("schemaVersion"))
        assertEquals(payload, root.getJSONObject("profile").getString("payload"))
        assertBundleHasNoSensitiveFields(bundle, root)

        val importedBundle = CrownProfileShareManager.parseImportText(bundle)
        assertEquals("普通分享", importedBundle.name)
        assertEquals(payload, importedBundle.payload)
        val legacyImported = CrownProfileShareManager.parseImportText(payload)
        assertEquals("Legacy .mdat", legacyImported.sourceLabel)
        assertEquals(payload, legacyImported.payload)
        assertEquals(payload, CrownProfileShareManager.payloadForInstallAsNew(legacyImported))
        assertSourceUnchanged(db, profileId, rowsBefore, payload)
    }

    @Test
    fun keyLayerProfileSurvivesCrownStoreBundleAndLegacyExportLosslessly() = withIsolatedDatabase { db, scope ->
        val profileId = scope.newNegativeId()
        db.insertConfig(ContentValues().apply {
            put("config_id", profileId)
            put("config_name", "按键层分享源")
        })
        var model = CrownContexts().addLayer("base", "瞄准")
        val layerId = model.sets.first().layers.first().id
        model = model
            .bind(1L, "base", layerId, "element_value", CrownOverride("k35", "改键"))
            .setHiddenInLayer(2L, "base", layerId, true)
            .setOwnerLayer(3L, "base", layerId)

        fun extrasWithContexts(elementId: Long, baseExtras: String? = null): String {
            val root = if (baseExtras.isNullOrBlank()) JSONObject() else JSONObject(baseExtras)
            root.put(CrownContexts.EXTRA, model.encode(elementId))
            return root.toString()
        }

        db.insertElement(DigitalCommonButton.getInitialInfo().apply {
            put("config_id", profileId)
            put("element_id", 1L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, "基础键")
            put(Element.COLUMN_STRING_ELEMENT_VALUE, "k29")
            put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, extrasWithContexts(1L))
        })
        db.insertElement(DigitalCommonButton.getInitialInfo().apply {
            put("config_id", profileId)
            put("element_id", 2L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, "切层触发")
            put(Element.COLUMN_STRING_ELEMENT_VALUE, "@hold:$layerId|k48")
            put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, extrasWithContexts(2L))
        })
        db.insertElement(DigitalCommonButton.getInitialInfo().apply {
            put("config_id", profileId)
            put("element_id", 3L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, "瞄准专属")
            put(Element.COLUMN_STRING_ELEMENT_VALUE, "k30")
            put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, extrasWithContexts(3L))
        })
        val wheelInit = WheelPad.getInitialInfo()
        db.insertElement(wheelInit.apply {
            put("config_id", profileId)
            put("element_id", 4L)
            put(Element.COLUMN_INT_ELEMENT_MODE, 2)
            put(Element.COLUMN_STRING_ELEMENT_VALUE, "k51|普攻,@switch:$layerId|切瞄准")
            put(
                Element.COLUMN_STRING_EXTRA_ATTRIBUTES,
                extrasWithContexts(4L, wheelInit.getAsString(Element.COLUMN_STRING_EXTRA_ATTRIBUTES))
            )
        })

        val sourcePayload = db.exportConfig(profileId)
        assertEquals(setOf("切层触发", "切瞄准"), CrownCompatibleBindings.affectedLabels(sourcePayload).toSet())

        val bundle = CrownProfileShareManager.createBundle(
            profileName = "王冠商店按键层",
            payload = sourcePayload,
            metadata = exportMetadata()
        )
        val bundleRoot = JSONObject(bundle)
        assertBundleHasNoSensitiveFields(bundle, bundleRoot)
        val safeBundlePayload = bundleRoot.getJSONObject("profile").getString("payload")
        assertTrue(CrownCompatibleBindings.affectedLabels(safeBundlePayload).isEmpty())
        val preview = CrownProfileShareManager.parsePreview(safeBundlePayload)
        assertTrue(preview.elements.none { it.text == "瞄准专属" })

        val imported = CrownProfileShareManager.parseImportText(bundle)
        val installPayload = CrownProfileShareManager.payloadForInstallAsNew(imported)
        val beforeInstall = db.queryAllConfigIds().toSet()
        assertEquals(0, db.importConfig(installPayload))
        val installedId = scope.trackCreatedConfig(beforeInstall)

        val installedIds = db.queryAllElementIds(installedId)
        assertEquals(4, installedIds.size)
        val idByText = installedIds.associateBy {
            db.queryElementAttribute(installedId, it, Element.COLUMN_STRING_ELEMENT_TEXT) as? String ?: ""
        }
        val triggerId = idByText.getValue("切层触发")
        val baseId = idByText.getValue("基础键")
        val layerOnlyId = idByText.getValue("瞄准专属")
        val wheelId = installedIds.single {
            (db.queryElementAttribute(installedId, it, Element.COLUMN_INT_ELEMENT_TYPE) as Number).toInt() ==
                Element.ELEMENT_TYPE_WHEEL_PAD
        }

        assertEquals("@hold:$layerId|k48", db.queryElementAttribute(installedId, triggerId, Element.COLUMN_STRING_ELEMENT_VALUE))
        assertEquals("k51|普攻,@switch:$layerId|切瞄准", db.queryElementAttribute(installedId, wheelId, Element.COLUMN_STRING_ELEMENT_VALUE))

        val decodedRows = installedIds.mapNotNull { id ->
            val extra = db.queryElementAttribute(installedId, id, Element.COLUMN_STRING_EXTRA_ATTRIBUTES) as? String
            val encodedCtx = extra?.let { runCatching { JSONObject(it).optString(CrownContexts.EXTRA, "") }.getOrNull() }
            if (encodedCtx.isNullOrEmpty()) null else id to encodedCtx
        }.toMap()
        val restoredContexts = CrownContexts.decode(decodedRows)
        assertEquals(1, restoredContexts.sets.first().layers.size)
        assertEquals("瞄准", restoredContexts.sets.first().layers.first().name)
        assertEquals("k35", restoredContexts.get(baseId, "base", layerId, "element_value")?.tag)
        assertTrue(restoredContexts.isHiddenInLayer(triggerId, layerId))
        assertEquals(layerId, restoredContexts.ownerLayer(layerOnlyId))
        assertEquals("", restoredContexts.ownerLayer(baseId))
    }

    private fun insertSourceProfile(db: SuperConfigDatabaseHelper, scope: ProfileScope): Long {
        val configId = scope.newNegativeId()
        db.insertConfig(ContentValues().apply {
            put("config_id", configId)
            put("config_name", SOURCE_NAME)
            put("touch_enable", "true")
            put("touch_mode", "false")
            put("touch_sense", 73)
            put("game_vibrator", "true")
            put("button_vibrator", "false")
            put("mouse_wheel_speed", 37)
            put("apply_touchpad_sensitivity", 1)
            put("apply_mouse_wheel_speed", 0)
            put("enhanced_touch", "true")
            put("quick_action_ids", "menu,back")
        })
        db.insertElement(DigitalCommonButton.getInitialInfo().apply {
            put("config_id", configId)
            put("element_id", 100L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, ORDINARY_TEXT)
            put(Element.COLUMN_STRING_ELEMENT_VALUE, ORDINARY_KEY)
            put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES,
                """{"materialPreset":"frosted_glass","refW":1600,"refH":720,"crownUnknown":"kept"}""")
        })
        db.insertElement(DigitalStick.getInitialInfo().apply {
            put("config_id", configId)
            put("element_id", 101L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, STICK_TEXT)
            put(Element.COLUMN_STRING_ELEMENT_UP_VALUE, STICK_UP)
            put(Element.COLUMN_STRING_ELEMENT_DOWN_VALUE, "k47")
            put(Element.COLUMN_STRING_ELEMENT_LEFT_VALUE, "k29")
            put(Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE, "k32")
            put(Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE, STICK_MIDDLE)
        })
        db.insertElement(DigitalCombineButton.getInitialInfo().apply {
            put("config_id", configId)
            put("element_id", 102L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, COMBO_TEXT)
            put(Element.COLUMN_STRING_ELEMENT_VALUE, comboMacro)
            put(Element.COLUMN_STRING_ELEMENT_UP_VALUE, COMBO_UP)
            put(Element.COLUMN_STRING_ELEMENT_DOWN_VALUE, "k47")
            put(Element.COLUMN_STRING_ELEMENT_LEFT_VALUE, "k29")
            put(Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE, "null")
        })
        db.insertElement(WheelPad.getInitialInfo().apply {
            put("config_id", configId)
            put("element_id", 103L)
            put(Element.COLUMN_INT_ELEMENT_MODE, 4)
            put(Element.COLUMN_STRING_ELEMENT_VALUE, wheelStoredValue)
            put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, wheelExtrasJson)
        })
        return configId
    }

    private fun createTargetProfile(db: SuperConfigDatabaseHelper, scope: ProfileScope): Long {
        val targetId = scope.newNegativeId()
        db.insertConfig(ContentValues().apply {
            put("config_id", targetId)
            put("config_name", TARGET_NAME)
            put("touch_sense", 55)
        })
        db.insertElement(DigitalCommonButton.getInitialInfo().apply {
            put("config_id", targetId)
            put("element_id", 1L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, "目标原有键")
            put(Element.COLUMN_STRING_ELEMENT_VALUE, "k30")
        })
        return targetId
    }

    private fun exportMetadata(): CrownProfileShareManager.ExportMetadata =
        CrownProfileShareManager.ExportMetadata(
            packageName = testContext.packageName,
            appVersionCode = 1L,
            appVersionName = "device-test",
            layoutBasis = CrownProfileShareManager.LayoutBasis(
                widthPx = 1600,
                heightPx = 720,
                densityDpi = 270,
                density = 1.6875f,
                orientation = "landscape"
            ),
            exportedAtMillis = 1781712000000L
        )

    private fun assertSafeProjection(originalPayload: String, encodedPayload: String) {
        CrownProfileShareManager.validatePayload(encodedPayload)
        val root = JSONObject(encodedPayload)
        assertEquals(
            MathUtils.computeMD5("${root.getInt("version")}${root.getString("settings")}${root.getString("elements")}"),
            root.getString("md5")
        )
        val originalElements = JSONArray(JSONObject(originalPayload).getString("elements"))
        val safeElements = JSONArray(root.getString("elements"))
        assertEquals(originalElements.length(), safeElements.length())

        val originalByType = (0 until originalElements.length()).associate { index ->
            val element = originalElements.getJSONObject(index)
            element.getInt("element_type") to element
        }
        val originalRowsByType = (0 until originalElements.length()).associate { index ->
            originalElements.getJSONObject(index).getInt("element_type") to index
        }
        val safeRowsByType = (0 until safeElements.length()).associate { index ->
            safeElements.getJSONObject(index).getInt("element_type") to index
        }
        assertEquals(originalRowsByType, safeRowsByType)

        val ordinary = safeElements.getJSONObject(safeRowsByType.getValue(Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON))
        assertEquals(ORDINARY_KEY, ordinary.getString(Element.COLUMN_STRING_ELEMENT_VALUE))
        assertEquals(
            originalByType.getValue(Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON)
                .getString(Element.COLUMN_STRING_EXTRA_ATTRIBUTES),
            ordinary.getString(Element.COLUMN_STRING_EXTRA_ATTRIBUTES)
        )

        val stick = safeElements.getJSONObject(safeRowsByType.getValue(Element.ELEMENT_TYPE_DIGITAL_STICK))
        assertEquals("null", stick.getString(Element.COLUMN_STRING_ELEMENT_UP_VALUE))
        assertEquals("null", stick.getString(Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE))
        assertEquals("k47", stick.getString(Element.COLUMN_STRING_ELEMENT_DOWN_VALUE))
        assertEquals("k29", stick.getString(Element.COLUMN_STRING_ELEMENT_LEFT_VALUE))
        assertEquals("k32", stick.getString(Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE))

        val combine = safeElements.getJSONObject(
            safeRowsByType.getValue(Element.ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON)
        )
        for (field in COMBINE_BINDING_FIELDS) {
            assertEquals("Combine binding $field must be null", "null", combine.getString(field))
        }

        val wheel = safeElements.getJSONObject(safeRowsByType.getValue(Element.ELEMENT_TYPE_WHEEL_PAD))
        assertEquals("k51,null,k29,null", wheel.getString(Element.COLUMN_STRING_ELEMENT_VALUE))
        assertEquals(
            originalByType.getValue(Element.ELEMENT_TYPE_WHEEL_PAD)
                .getString(Element.COLUMN_STRING_EXTRA_ATTRIBUTES),
            wheel.getString(Element.COLUMN_STRING_EXTRA_ATTRIBUTES)
        )
        assertTrue(wheelExtrasJson.contains("crownUnknownField"))

        for (index in 0 until safeElements.length()) {
            val element = safeElements.getJSONObject(index)
            for (field in BINDING_FIELDS) {
                val value = element.optString(field, "")
                for (prefix in UNSUPPORTED_PREFIXES) {
                    assertFalse("Safe binding $field must not expose $prefix", value.contains(prefix))
                }
            }
        }

        val extension = root.getJSONArray(EXTENSION_KEY)
        assertEquals(7, extension.length())
        val entries = linkedMapOf<Pair<Int, String>, String>()
        for (index in 0 until extension.length()) {
            val entry = extension.getJSONObject(index)
            assertEquals("Compatibility entry keeps only row/field/value", 3, entry.length())
            assertTrue(entry.has("row"))
            assertTrue(entry.has("field"))
            assertTrue(entry.has("value"))
            val row = entry.getInt("row")
            val field = entry.getString("field")
            assertTrue(field in BINDING_FIELDS)
            assertTrue(row in 0 until safeElements.length())
            assertNull("Duplicate compatibility entry for row=$row field=$field",
                entries.put(row to field, entry.getString("value")))
        }
        val typeFieldValues = entries.entries.associate { (key, value) ->
            val type = safeElements.getJSONObject(key.first).getInt("element_type")
            (type to key.second) to value
        }
        val expectedEntries = mapOf(
            (Element.ELEMENT_TYPE_DIGITAL_STICK to Element.COLUMN_STRING_ELEMENT_UP_VALUE) to STICK_UP,
            (Element.ELEMENT_TYPE_DIGITAL_STICK to Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE) to STICK_MIDDLE,
            (Element.ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON to Element.COLUMN_STRING_ELEMENT_VALUE) to comboMacro,
            (Element.ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON to Element.COLUMN_STRING_ELEMENT_UP_VALUE) to COMBO_UP,
            (Element.ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON to Element.COLUMN_STRING_ELEMENT_DOWN_VALUE) to "k47",
            (Element.ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON to Element.COLUMN_STRING_ELEMENT_LEFT_VALUE) to "k29",
            (Element.ELEMENT_TYPE_WHEEL_PAD to Element.COLUMN_STRING_ELEMENT_VALUE) to wheelStoredValue
        )
        assertEquals(expectedEntries, typeFieldValues)
    }

    private fun assertRestoredBindings(
        db: SuperConfigDatabaseHelper,
        configId: Long,
        elementIds: Collection<Long>
    ) {
        val idByType = elementIds.associateBy { elementId ->
            (db.queryElementAttribute(configId, elementId, Element.COLUMN_INT_ELEMENT_TYPE) as Number).toInt()
        }
        assertEquals(4, idByType.size)

        val ordinaryId = idByType.getValue(Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON)
        assertEquals(ORDINARY_KEY,
            db.queryElementAttribute(configId, ordinaryId, Element.COLUMN_STRING_ELEMENT_VALUE))

        val stickId = idByType.getValue(Element.ELEMENT_TYPE_DIGITAL_STICK)
        assertEquals(STICK_UP,
            db.queryElementAttribute(configId, stickId, Element.COLUMN_STRING_ELEMENT_UP_VALUE))
        assertEquals(STICK_MIDDLE,
            db.queryElementAttribute(configId, stickId, Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE))
        assertEquals("k47",
            db.queryElementAttribute(configId, stickId, Element.COLUMN_STRING_ELEMENT_DOWN_VALUE))
        assertEquals("k29",
            db.queryElementAttribute(configId, stickId, Element.COLUMN_STRING_ELEMENT_LEFT_VALUE))
        assertEquals("k32",
            db.queryElementAttribute(configId, stickId, Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE))

        val combineId = idByType.getValue(Element.ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON)
        assertEquals(comboMacro,
            db.queryElementAttribute(configId, combineId, Element.COLUMN_STRING_ELEMENT_VALUE))
        assertEquals(COMBO_UP,
            db.queryElementAttribute(configId, combineId, Element.COLUMN_STRING_ELEMENT_UP_VALUE))
        assertEquals("k47",
            db.queryElementAttribute(configId, combineId, Element.COLUMN_STRING_ELEMENT_DOWN_VALUE))
        assertEquals("k29",
            db.queryElementAttribute(configId, combineId, Element.COLUMN_STRING_ELEMENT_LEFT_VALUE))
        assertEquals("null",
            db.queryElementAttribute(configId, combineId, Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE))

        val wheelId = idByType.getValue(Element.ELEMENT_TYPE_WHEEL_PAD)
        val storedWheel = db.queryElementAttribute(
            configId, wheelId, Element.COLUMN_STRING_ELEMENT_VALUE
        ) as String
        assertEquals(wheelStoredValue, storedWheel)
        assertEquals(wheelExtrasJson,
            db.queryElementAttribute(configId, wheelId, Element.COLUMN_STRING_EXTRA_ATTRIBUTES))
        val sectors = storedWheel.split(',')
        assertEquals(listOf("k51", wheelMacroStored, "k29", WHEEL_RETIRED_SEGMENT), sectors)
        assertEquals(wheelMacro, sectors[1].replace("%2C", ","))
        assertTrue(CrownBindingActions.parseMacro(sectors[1].replace("%2C", ",")).isValid)
    }

    private fun assertElementsMatch(
        db: SuperConfigDatabaseHelper,
        expected: Map<Int, Map<String, Any>>,
        configId: Long,
        elementIds: Collection<Long>,
        message: String
    ) {
        val actual = normalizedByType(db, configId, elementIds)
        assertEquals("$message element count", expected.size, actual.size)
        assertEquals("$message element types", expected.keys, actual.keys)
        for ((type, expectedAttributes) in expected) {
            assertEquals("$message attributes for element type $type",
                expectedAttributes, actual.getValue(type))
        }
    }

    private fun normalizedByType(
        db: SuperConfigDatabaseHelper,
        configId: Long,
        elementIds: Collection<Long>
    ): Map<Int, Map<String, Any>> {
        val result = LinkedHashMap<Int, Map<String, Any>>()
        for (elementId in elementIds) {
            val attributes = db.queryAllElementAttributes(configId, elementId)
            val type = (attributes[Element.COLUMN_INT_ELEMENT_TYPE] as Number).toInt()
            attributes.remove("_id")
            attributes.remove("config_id")
            attributes.remove("element_id")
            assertNull("Duplicate element type $type in test fixture", result.put(type, attributes.toMap()))
        }
        return result
    }

    private fun rawRows(
        db: SuperConfigDatabaseHelper,
        configId: Long
    ): Map<Long, Map<String, Any>> =
        db.queryAllElementIds(configId).associateWith {
            db.queryAllElementAttributes(configId, it).toMap()
        }

    private fun assertRowsByIdUnchanged(
        db: SuperConfigDatabaseHelper,
        configId: Long,
        elementIds: Set<Long>,
        before: Map<Long, Map<String, Any>>
    ) {
        val after = elementIds.associateWith {
            db.queryAllElementAttributes(configId, it).toMap()
        }
        assertEquals("Existing target elements must remain unchanged", before, after)
    }

    private fun configAttributes(db: SuperConfigDatabaseHelper, configId: Long): Map<String, Any?> {
        val columns = listOf(
            "config_name",
            "touch_enable",
            "touch_mode",
            "touch_sense",
            "game_vibrator",
            "button_vibrator",
            "mouse_wheel_speed",
            "apply_touchpad_sensitivity",
            "apply_mouse_wheel_speed",
            "enhanced_touch",
            "quick_action_ids"
        )
        return columns.associateWith { db.queryConfigAttribute(configId, it, null) }
    }

    private fun assertSourceUnchanged(
        db: SuperConfigDatabaseHelper,
        sourceId: Long,
        rowsBefore: Map<Long, Map<String, Any>>,
        payloadBefore: String
    ) {
        assertEquals("Source SQLite payload must stay unchanged", payloadBefore, db.exportConfig(sourceId))
        assertEquals("Source SQLite rows must stay unchanged", rowsBefore, rawRows(db, sourceId))
        assertFalse(JSONObject(payloadBefore).has(EXTENSION_KEY))
    }

    private fun assertPayloadEquivalent(originalPayload: String, restoredPayload: String) {
        CrownProfileShareManager.validatePayload(restoredPayload)
        assertFalse("Restored payload must not keep compatibility extension",
            JSONObject(restoredPayload).has(EXTENSION_KEY))
        assertEquals(canonicalPayload(originalPayload), canonicalPayload(restoredPayload))
    }

    private fun canonicalPayload(payload: String): Map<String, Any?> {
        val root = JSONObject(payload)
        return mapOf(
            "version" to root.getInt("version"),
            "settings" to canonicalJson(JSONObject(root.getString("settings"))),
            "elements" to canonicalJson(JSONArray(root.getString("elements")))
        )
    }

    private fun canonicalJson(value: Any?): Any? {
        if (value == null || value == JSONObject.NULL) return null
        return when (value) {
            is JSONObject -> {
                val result = sortedMapOf<String, Any?>()
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    result[key] = canonicalJson(value.opt(key))
                }
                result
            }
            is JSONArray -> (0 until value.length()).map { canonicalJson(value.opt(it)) }
            is Number -> value.toDouble()
            is Boolean, is String -> value
            else -> value.toString()
        }
    }

    private fun assertBundleHasNoSensitiveFields(bundle: String, root: JSONObject) {
        for (key in SENSITIVE_KEYS) {
            assertFalse("Shared bundle leaked $key", bundle.contains(key))
            assertFalse("Shared bundle root has $key", root.has(key))
        }
    }

    private fun assertShareRejected(message: String, block: () -> Unit) {
        val error = try {
            block()
            null
        } catch (error: Throwable) {
            error
        }
        assertTrue("$message: expected CrownProfileShareException, got $error",
            error is CrownProfileShareManager.CrownProfileShareException)
    }

    private fun withIsolatedDatabase(block: (SuperConfigDatabaseHelper, ProfileScope) -> Unit) {
        SuperConfigDatabaseHelper(testContext).use { db ->
            val baselineIds = db.queryAllConfigIds().toSet()
            val scope = ProfileScope(db, baselineIds)
            var bodyFailure: Throwable? = null
            try {
                block(db, scope)
            } catch (error: Throwable) {
                bodyFailure = error
                throw error
            } finally {
                scope.cleanup(bodyFailure)
            }
        }
    }

    private inner class ProfileScope(
        private val db: SuperConfigDatabaseHelper,
        private val baselineIds: Set<Long>
    ) {
        private val ownedIds = LinkedHashSet<Long>()
        private var nextNegativeId = -maxOf(System.currentTimeMillis(), 1L)

        fun newNegativeId(): Long {
            val existingIds = db.queryAllConfigIds().toSet()
            var candidate = nextNegativeId
            while (candidate == 0L || candidate in existingIds || candidate in baselineIds || candidate in ownedIds) {
                candidate--
            }
            nextNegativeId = candidate - 1
            ownedIds.add(candidate)
            return candidate
        }

        fun trackCreatedConfig(beforeIds: Set<Long>): Long {
            val created = db.queryAllConfigIds().toSet() - beforeIds
            check(created.size == 1) { "Expected one imported profile but found $created" }
            val id = created.single()
            assertTrue("Imported profile unexpectedly reused a pre-existing ID", id !in baselineIds)
            ownedIds.add(id)
            return id
        }

        fun cleanup(bodyFailure: Throwable?) {
            val toDelete = ownedIds - baselineIds
            val failures = mutableListOf<String>()
            for (id in toDelete) {
                runCatching { db.deleteConfig(id) }
                    .onFailure { failures.add("$id: ${it.message}") }
            }
            if (bodyFailure != null) return
            assertTrue("Failed to clean isolated test profiles: $failures", failures.isEmpty())
            val remaining = db.queryAllConfigIds().toSet()
            assertEquals("Test profiles were not cleaned up", emptySet<Long>(), remaining - baselineIds)
            assertTrue("Pre-existing profiles must remain untouched", remaining.containsAll(baselineIds))
        }
    }

    private companion object {
        const val EXTENSION_KEY = "crownBindingsV1"
        const val SOURCE_NAME = "Crown 分享源配置"
        const val SHARE_NAME = "Crown 分享回归"
        const val TARGET_NAME = "Crown 合并目标"
        const val ORDINARY_TEXT = "普通键"
        const val STICK_TEXT = "方向键"
        const val COMBO_TEXT = "组合·爆发"
        const val ORDINARY_KEY = "k51"
        const val STICK_UP = "CHLD:7"
        const val STICK_MIDDLE = "CHLD:8"
        const val COMBO_UP = "CLYR:9"
        const val WHEEL_RETIRED_SEGMENT = "CHLD:7"
        const val WHEEL_LABEL_MACRO = "连招"
        const val WHEEL_LABEL_RETIRED = "换层"

        val EXPECTED_LABELS = setOf(STICK_TEXT, COMBO_TEXT, WHEEL_LABEL_MACRO, WHEEL_LABEL_RETIRED)
        val SENSITIVE_KEYS = listOf("deviceId", "backupDeviceKey", "pairing", "clientPrivateKey")
        val UNSUPPORTED_PREFIXES = listOf("CMAC:", "CLYR:", "CHLD:")
        val BINDING_FIELDS = listOf(
            Element.COLUMN_STRING_ELEMENT_VALUE,
            Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE,
            Element.COLUMN_STRING_ELEMENT_UP_VALUE,
            Element.COLUMN_STRING_ELEMENT_DOWN_VALUE,
            Element.COLUMN_STRING_ELEMENT_LEFT_VALUE,
            Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE
        )
        val COMBINE_BINDING_FIELDS = listOf(
            Element.COLUMN_STRING_ELEMENT_VALUE,
            Element.COLUMN_STRING_ELEMENT_UP_VALUE,
            Element.COLUMN_STRING_ELEMENT_DOWN_VALUE,
            Element.COLUMN_STRING_ELEMENT_LEFT_VALUE,
            Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE
        )
    }
}
