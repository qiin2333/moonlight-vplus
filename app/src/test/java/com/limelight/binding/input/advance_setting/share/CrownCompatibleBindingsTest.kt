package com.limelight.binding.input.advance_setting.share

import com.limelight.utils.MathUtils
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest

class CrownCompatibleBindingsTest {
    private val normalMacro = """CMAC:[{"tag":"k1","down":true},{"tag":"k1","down":false}]"""
    private val repeatMacro = """CMAC:{"repeat":true,"steps":[{"tag":"k1","down":true},{"tag":"k1","down":false}]}"""
    private val holdMacro = """CMAC:{"hold":true,"steps":[{"tag":"m1","down":true},{"waitMs":150},{"tag":"k1","down":true},{"tag":"k1","down":false}]}"""

    @Test
    fun ordinaryPayloadIsByteIdentical() {
        val elements = JSONArray().put(
            JSONObject()
                .put("element_id", 1)
                .put("element_type", 0)
                .put("element_value", "k29")
                .put("element_text", "A")
        )
        val payload = payload(elements)

        assertEquals(payload, CrownCompatibleBindings.encode(payload))
        assertEquals(payload, CrownCompatibleBindings.decode(payload))
        assertTrue(CrownCompatibleBindings.affectedLabels(payload).isEmpty())
        assertFalse(JSONObject(CrownCompatibleBindings.encode(payload)).has("crownBindingsV1"))
    }

    @Test
    fun normalRepeatAndHeldMacrosAreProjectedAndRestored() {
        for (macro in listOf(normalMacro, repeatMacro, holdMacro)) {
            val elements = JSONArray().put(
                JSONObject()
                    .put("element_id", 7)
                    .put("element_type", 0)
                    .put("element_value", macro)
                    .put("element_text", "宏按键")
                    .put("extra_attributes", """{"iconId":"icon"}""")
                    .put("unknown_element_field", "keep-me")
            )
            val payload = payload(elements)

            val encoded = CrownCompatibleBindings.encode(payload)
            val encodedRoot = JSONObject(encoded)
            val encodedElement = elementsOf(encodedRoot).getJSONObject(0)
            assertEquals("null", encodedElement.getString("element_value"))
            assertEquals("宏按键", encodedElement.getString("element_text"))
            assertEquals("""{"iconId":"icon"}""", encodedElement.getString("extra_attributes"))
            assertEquals("keep-me", encodedElement.getString("unknown_element_field"))
            assertEquals("keep-root", encodedRoot.getString("unknown_root_field"))
            assertEquals(
                MathUtils.computeMD5(
                    "${encodedRoot.getInt("version")}${encodedRoot.getString("settings")}${encodedRoot.getString("elements")}"
                ),
                encodedRoot.getString("md5")
            )

            val extension = encodedRoot.getJSONArray("crownBindingsV1")
            assertEquals(1, extension.length())
            val entry = extension.getJSONObject(0)
            assertEquals(0, entry.getInt("row"))
            assertEquals("element_value", entry.getString("field"))
            assertEquals(macro, entry.getString("value"))
            assertEquals(listOf("宏按键"), CrownCompatibleBindings.affectedLabels(payload))

            val decoded = CrownCompatibleBindings.decode(encoded)
            val decodedRoot = JSONObject(decoded)
            assertFalse(decodedRoot.has("crownBindingsV1"))
            val decodedElement = elementsOf(decodedRoot).getJSONObject(0)
            assertEquals(macro, decodedElement.getString("element_value"))
            assertEquals("宏按键", decodedElement.getString("element_text"))
            assertEquals("""{"iconId":"icon"}""", decodedElement.getString("extra_attributes"))
            assertEquals("keep-me", decodedElement.getString("unknown_element_field"))
            assertEquals("keep-root", decodedRoot.getString("unknown_root_field"))
            CrownProfileShareManager.validatePayload(decoded)
        }
    }

    @Test
    fun directionalPadOnlyClearsAffectedFieldsAndRetiredLayers() {
        val elements = JSONArray().put(
            JSONObject()
                .put("element_id", 20)
                .put("element_type", 20)
                .put("element_middle_value", "k59")
                .put("element_up_value", normalMacro)
                .put("element_down_value", "k47")
                .put("element_left_value", "CLYR:0")
                .put("element_right_value", "CHLD:1")
                .put("element_text", "方向键")
        )
        val payload = payload(elements)

        val encoded = CrownCompatibleBindings.encode(payload)
        val encodedElement = elementsOf(JSONObject(encoded)).getJSONObject(0)
        assertEquals("null", encodedElement.getString("element_up_value"))
        assertEquals("k47", encodedElement.getString("element_down_value"))
        assertEquals("null", encodedElement.getString("element_left_value"))
        assertEquals("null", encodedElement.getString("element_right_value"))
        assertEquals("k59", encodedElement.getString("element_middle_value"))
        assertEquals(listOf("方向键"), CrownCompatibleBindings.affectedLabels(payload))
        assertEquals(3, JSONObject(encoded).getJSONArray("crownBindingsV1").length())

        val restored = elementsOf(JSONObject(CrownCompatibleBindings.decode(encoded))).getJSONObject(0)
        assertEquals(normalMacro, restored.getString("element_up_value"))
        assertEquals("k47", restored.getString("element_down_value"))
        assertEquals("CLYR:0", restored.getString("element_left_value"))
        assertEquals("CHLD:1", restored.getString("element_right_value"))
        assertEquals("k59", restored.getString("element_middle_value"))
    }

    @Test
    fun combineButtonClearsWholeGroup() {
        val elements = JSONArray().put(
            JSONObject()
                .put("element_id", 3)
                .put("element_type", 3)
                .put("element_value", "k29")
                .put("element_up_value", normalMacro)
                .put("element_down_value", "k47")
                .put("element_left_value", "null")
                .put("element_right_value", "k32")
                .put("element_text", "组合键")
        )
        val payload = payload(elements)

        val encoded = CrownCompatibleBindings.encode(payload)
        val encodedElement = elementsOf(JSONObject(encoded)).getJSONObject(0)
        assertEquals("null", encodedElement.getString("element_value"))
        assertFalse(encodedElement.has("element_middle_value"))
        assertEquals("null", encodedElement.getString("element_up_value"))
        assertEquals("null", encodedElement.getString("element_down_value"))
        assertEquals("null", encodedElement.getString("element_left_value"))
        assertEquals("null", encodedElement.getString("element_right_value"))
        assertEquals(listOf("组合键"), CrownCompatibleBindings.affectedLabels(payload))

        val restored = elementsOf(JSONObject(CrownCompatibleBindings.decode(encoded))).getJSONObject(0)
        assertEquals("k29", restored.getString("element_value"))
        assertFalse(restored.has("element_middle_value"))
        assertEquals(normalMacro, restored.getString("element_up_value"))
        assertEquals("k47", restored.getString("element_down_value"))
        assertEquals("null", restored.getString("element_left_value"))
        assertEquals("k32", restored.getString("element_right_value"))
    }

    @Test
    fun wheelOnlyClearsAffectedSectorsAndPreservesLabels() {
        val extra = JSONObject()
            .put(
                "segmentNames",
                JSONArray().put("普通").put("技能").put("连招").put("旧标签")
            )
            .toString()
        val originalValue =
            "k29|普通,k1+${normalMacro.replace(",", "%2C")}|技能,k2+k3|连招,CLYR:0|旧标签"
        val elements = JSONArray().put(
            JSONObject()
                .put("element_id", 54)
                .put("element_type", 54)
                .put("element_value", originalValue)
                .put("extra_attributes", extra)
                .put("element_text", "轮盘")
        )
        val payload = payload(elements)

        val encoded = CrownCompatibleBindings.encode(payload)
        val encodedElement = elementsOf(JSONObject(encoded)).getJSONObject(0)
        assertEquals(
            "k29|普通,null|技能,k2+k3|连招,null|旧标签",
            encodedElement.getString("element_value")
        )
        assertEquals(extra, encodedElement.getString("extra_attributes"))
        assertEquals(listOf("技能", "旧标签"), CrownCompatibleBindings.affectedLabels(payload))
        val extension = JSONObject(encoded).getJSONArray("crownBindingsV1")
        assertEquals(1, extension.length())
        assertEquals(originalValue, extension.getJSONObject(0).getString("value"))

        val restored = elementsOf(JSONObject(CrownCompatibleBindings.decode(encoded))).getJSONObject(0)
        assertEquals(originalValue, restored.getString("element_value"))
        assertEquals(extra, restored.getString("extra_attributes"))
    }

    @Test
    fun labelsAreNeverMistakenForMacros() {
        val elements = JSONArray()
            .put(
                JSONObject()
                    .put("element_id", 1)
                    .put("element_type", 0)
                    .put("element_value", "k29|CMAC:中文标签")
                    .put("element_text", "CLYR:中文")
            )
            .put(
                JSONObject()
                    .put("element_id", 2)
                    .put("element_type", 54)
                    .put("element_value", "k29|CMAC:中文标签")
                    .put(
                        "extra_attributes",
                        JSONObject().put(
                            "segmentNames",
                            JSONArray().put("CMAC:中文标签")
                        ).toString()
                    )
                    .put("element_text", "CHLD:中文")
            )
        val payload = payload(elements)

        assertEquals(payload, CrownCompatibleBindings.encode(payload))
        assertEquals(payload, CrownCompatibleBindings.decode(payload))
        assertTrue(CrownCompatibleBindings.affectedLabels(payload).isEmpty())
    }

    @Test
    fun decodeRejectsNonBindingFieldExtension() {
        val encoded = encodeMacroPayload()
        val root = JSONObject(encoded)
        val entry = root.getJSONArray("crownBindingsV1").getJSONObject(0)
        entry.put("field", "element_text")
        entry.put("value", "overwritten")
        assertRejected { CrownCompatibleBindings.decode(root.toString()) }
    }

    @Test
    fun decodeRejectsExtensionThatChangesSafeProjection() {
        val encoded = encodeMacroPayload()
        val root = JSONObject(encoded)
        val entry = root.getJSONArray("crownBindingsV1").getJSONObject(0)
        entry.put("value", "k29")
        assertRejected { CrownCompatibleBindings.decode(root.toString()) }
    }

    @Test
    fun decodeRejectsMalformedExtensionShapes() {
        val encoded = encodeMacroPayload()

        val extraKeyRoot = JSONObject(encoded)
        extraKeyRoot.getJSONArray("crownBindingsV1").getJSONObject(0).put("extra", "bad")
        assertRejected { CrownCompatibleBindings.decode(extraKeyRoot.toString()) }

        val badRowRoot = JSONObject(encoded)
        badRowRoot.getJSONArray("crownBindingsV1").getJSONObject(0).put("row", 99)
        assertRejected { CrownCompatibleBindings.decode(badRowRoot.toString()) }

        val duplicateRoot = JSONObject(encoded)
        val duplicateArray = duplicateRoot.getJSONArray("crownBindingsV1")
        duplicateArray.put(JSONObject(duplicateArray.getJSONObject(0).toString()))
        assertRejected { CrownCompatibleBindings.decode(duplicateRoot.toString()) }

        val wrongTypeRoot = JSONObject(encoded)
        wrongTypeRoot.put("crownBindingsV1", "bad")
        assertRejected { CrownCompatibleBindings.decode(wrongTypeRoot.toString()) }
    }

    @Test
    fun decodeRejectsExtensionOnCleanBinding() {
        val elements = JSONArray().put(
            JSONObject()
                .put("element_type", 0)
                .put("element_value", "k29")
                .put("element_text", "A")
        )
        val root = JSONObject(payload(elements))
        root.put(
            "crownBindingsV1",
            JSONArray().put(
                JSONObject()
                    .put("row", 0)
                    .put("field", "element_value")
                    .put("value", normalMacro)
            )
        )
        assertRejected { CrownCompatibleBindings.decode(root.toString()) }
    }

    @Test
    fun encodeRejectsPreExistingExtension() {
        val encoded = encodeMacroPayload()
        assertRejected { CrownCompatibleBindings.encode(encoded) }
    }

    @Test
    fun createBundleWritesCompatibleV1PayloadAndImportRestoresOriginal() {
        val elements = JSONArray().put(
            JSONObject()
                .put("element_id", 1)
                .put("element_type", 0)
                .put("element_value", normalMacro)
                .put("element_text", "宏按键")
        )
        val originalPayload = payload(elements)
        val bundle = CrownProfileShareManager.createBundle(
            profileName = "Compat Layout",
            payload = originalPayload,
            metadata = CrownProfileShareManager.ExportMetadata(
                packageName = "com.limelight.test",
                appVersionCode = 390,
                appVersionName = "12.18.11"
            )
        )
        val root = JSONObject(bundle)
        assertEquals(1, root.getInt("schemaVersion"))
        val sharedPayload = root.getJSONObject("profile").getString("payload")
        assertTrue(sharedPayload != originalPayload)
        assertEquals(
            sha256Hex(sharedPayload),
            root.getJSONObject("profile").getString("payloadSha256")
        )
        val sharedElement = elementsOf(JSONObject(sharedPayload)).getJSONObject(0)
        assertEquals("null", sharedElement.getString("element_value"))

        val imported = CrownProfileShareManager.parseImportText(bundle)
        assertEquals("Compat Layout", imported.name)
        val restoredElement = elementsOf(JSONObject(imported.payload)).getJSONObject(0)
        assertEquals(normalMacro, restoredElement.getString("element_value"))
        assertEquals("宏按键", restoredElement.getString("element_text"))
        assertFalse(JSONObject(imported.payload).has("crownBindingsV1"))
        CrownProfileShareManager.validatePayload(imported.payload)
    }

    @Test
    fun createBundleKeepsOrdinaryPayloadBytesUntouched() {
        val elements = JSONArray().put(
            JSONObject()
                .put("element_id", 1)
                .put("element_type", 0)
                .put("element_value", "k29")
                .put("element_text", "A")
        )
        val originalPayload = payload(elements)
        val bundle = CrownProfileShareManager.createBundle(
            profileName = "Plain",
            payload = originalPayload,
            metadata = CrownProfileShareManager.ExportMetadata(
                packageName = "com.limelight.test",
                appVersionCode = 390,
                appVersionName = "12.18.11"
            )
        )
        val root = JSONObject(bundle)
        assertEquals(1, root.getInt("schemaVersion"))
        assertEquals(originalPayload, root.getJSONObject("profile").getString("payload"))
        assertEquals(
            sha256Hex(originalPayload),
            root.getJSONObject("profile").getString("payloadSha256")
        )
    }

    @Test
    fun legacyEncodedPayloadIsDecodedOnImport() {
        val encoded = encodeMacroPayload()
        val imported = CrownProfileShareManager.parseImportText(encoded)
        val restoredElement = elementsOf(JSONObject(imported.payload)).getJSONObject(0)
        assertEquals(normalMacro, restoredElement.getString("element_value"))
        assertEquals("Legacy .mdat", imported.sourceLabel)
        CrownProfileShareManager.validatePayload(imported.payload)
    }

    @Test
    fun keyLayerActionsAreProjectedAndRestored() {
        val layerActions = listOf(
            "@hold:l1",
            "@hold:l1|k29",
            "@toggle:l1",
            "@toggle:l1|m1",
            "@switch:",
            "@switch:l1|k48"
        )
        for (action in layerActions) {
            val elements = JSONArray().put(
                JSONObject()
                    .put("element_id", 11)
                    .put("element_type", 0)
                    .put("element_value", action)
                    .put("element_text", "切层键")
                    .put("extra_attributes", """{"crownContextsV1":"{\"v\":1,\"sets\":[{\"id\":\"base\",\"name\":\"默认\",\"layers\":[{\"id\":\"l1\",\"name\":\"瞄准\"}]}]}"}""")
            )
            val payload = payload(elements)
            assertTrue(CrownCompatibleBindings.mayNeedProjection(payload))
            assertEquals(listOf("切层键"), CrownCompatibleBindings.affectedLabels(payload))

            val encoded = CrownCompatibleBindings.encode(payload)
            val encodedElement = elementsOf(JSONObject(encoded)).getJSONObject(0)
            assertEquals("null", encodedElement.getString("element_value"))
            assertTrue(encodedElement.getString("extra_attributes").contains("crownContextsV1"))

            val decoded = CrownCompatibleBindings.decode(encoded)
            val decodedElement = elementsOf(JSONObject(decoded)).getJSONObject(0)
            assertEquals(action, decodedElement.getString("element_value"))
            assertTrue(decodedElement.getString("extra_attributes").contains("crownContextsV1"))
            CrownProfileShareManager.validatePayload(decoded)
        }
    }

    @Test
    fun wheelKeyLayerSectorsAreProjectedAndRestoredWithoutMistakingLabels() {
        val extra = JSONObject()
            .put("segmentNames", JSONArray().put("普攻").put("切瞄准").put("组合切层").put("普通标签"))
            .toString()
        val originalValue = "k29|普攻,@switch:l1|切瞄准,k1+@hold:l1|组合切层,k30|@hold:普通标签"
        val elements = JSONArray().put(
            JSONObject()
                .put("element_id", 54)
                .put("element_type", 54)
                .put("element_value", originalValue)
                .put("extra_attributes", extra)
                .put("element_text", "轮盘")
        )
        val payload = payload(elements)

        assertEquals(listOf("切瞄准", "组合切层"), CrownCompatibleBindings.affectedLabels(payload))
        val encoded = CrownCompatibleBindings.encode(payload)
        val encodedElement = elementsOf(JSONObject(encoded)).getJSONObject(0)
        assertEquals(
            "k29|普攻,null|切瞄准,null|组合切层,k30|@hold:普通标签",
            encodedElement.getString("element_value")
        )

        val restored = elementsOf(JSONObject(CrownCompatibleBindings.decode(encoded))).getJSONObject(0)
        assertEquals(originalValue, restored.getString("element_value"))
    }

    @Test
    fun schemaVersionsReadOneAndTwoAndRejectOthers() {
        val elements = JSONArray().put(
            JSONObject()
                .put("element_id", 1)
                .put("element_type", 0)
                .put("element_value", "k29")
                .put("element_text", "A")
        )
        val bundle = JSONObject(
            CrownProfileShareManager.createBundle(
                profileName = "Versioned",
                payload = payload(elements),
                metadata = CrownProfileShareManager.ExportMetadata(
                    packageName = "com.limelight.test",
                    appVersionCode = 390,
                    appVersionName = "12.18.11"
                )
            )
        )
        assertEquals(1, bundle.getInt("schemaVersion"))
        bundle.put("schemaVersion", 2)
        assertEquals("Versioned", CrownProfileShareManager.parseImportText(bundle.toString()).name)
        for (version in listOf(0, 3)) {
            val invalidBundle = JSONObject(bundle.toString()).put("schemaVersion", version)
            assertRejected { CrownProfileShareManager.parseImportText(invalidBundle.toString()) }
        }

        val indexV2 = JSONObject()
            .put("kind", CrownProfileShareManager.INDEX_KIND)
            .put("schemaVersion", 2)
            .put("profiles", JSONArray())
        assertTrue(CrownProfileShareManager.parseStoreIndex(indexV2.toString()).isEmpty())
        for (version in listOf(0, 3)) {
            val invalidIndex = JSONObject(indexV2.toString()).put("schemaVersion", version)
            assertRejected { CrownProfileShareManager.parseStoreIndex(invalidIndex.toString()) }
        }
    }

    private fun encodeMacroPayload(): String {
        val elements = JSONArray().put(
            JSONObject()
                .put("element_id", 1)
                .put("element_type", 0)
                .put("element_value", normalMacro)
                .put("element_text", "宏按键")
        )
        return CrownCompatibleBindings.encode(payload(elements))
    }

    private fun payload(elements: JSONArray): String {
        val settings = """{"config_name":"default","touch_enable":"true"}"""
        val elementsText = elements.toString()
        val version = 9
        return JSONObject()
            .put("version", version)
            .put("settings", settings)
            .put("elements", elementsText)
            .put("md5", MathUtils.computeMD5("$version$settings$elementsText"))
            .put("unknown_root_field", "keep-root")
            .toString()
    }

    private fun elementsOf(root: JSONObject): JSONArray =
        JSONArray(root.getString("elements"))

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString(separator = "") { "%02x".format(it) }
    }

    private fun assertRejected(block: () -> Unit) {
        try {
            block()
            fail("Expected CrownProfileShareException")
        } catch (_: CrownProfileShareManager.CrownProfileShareException) {
        }
    }
}
