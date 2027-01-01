package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CrownContextsTest {
    private fun expectIllegal(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun defaultModelAndResolutionPreferLastActiveLayerThenBase() {
        val model = CrownContexts()
        assertEquals(listOf(CrownSet("base", "默认")), model.sets)
        assertTrue(model.overrides.isEmpty())

        val withLayers = model.addLayer("base", "瞄准").addLayer("base", "连发")
        val aim = withLayers.sets.first().layers[0].id
        val burst = withLayers.sets.first().layers[1].id
        assertNotEquals(aim, burst)

        val bound = withLayers
            .bind(1L, "base", "", "element_value", CrownOverride("k51", "W"))
            .bind(1L, "base", aim, "element_value", CrownOverride("k87", "F"))
            .bind(1L, "base", burst, "element_value", CrownOverride("k52", "X"))
        assertEquals(CrownOverride("k51", "W"), bound.get(1L, "base", "", "element_value"))
        assertEquals(CrownOverride("k87", "F"), bound.get(1L, "base", aim, "element_value"))
        assertNull(bound.get(1L, "base", burst, "element_up_value"))

        assertEquals(CrownOverride("k51", "W"), bound.resolve(1L, "base", emptyList(), "element_value"))
        assertEquals(CrownOverride("k51", "W"), bound.resolve(1L, "base", listOf("missing", ""), "element_value"))
        assertEquals(CrownOverride("k87", "F"), bound.resolve(1L, "base", listOf(aim), "element_value"))
        assertEquals(CrownOverride("k52", "X"), bound.resolve(1L, "base", listOf(aim, burst), "element_value"))
        assertEquals(CrownOverride("k87", "F"), bound.resolve(1L, "base", listOf(burst, aim), "element_value"))
        assertNull(bound.resolve(1L, "base", listOf(aim), "element_up_value"))

        val disabled = bound
            .bind(1L, "base", "", "element_value", CrownOverride("null", "禁用"))
            .bind(1L, "base", aim, "element_value", null)
        assertEquals(CrownOverride("null", "禁用"), disabled.resolve(1L, "base", emptyList(), "element_value"))
        assertEquals(CrownOverride("null", "禁用"), disabled.resolve(1L, "base", listOf(aim), "element_value"))
        assertNull(disabled.get(1L, "base", aim, "element_value"))
        val inherited = disabled.bind(1L, "base", "", "element_value", null)
        assertNull(inherited.get(1L, "base", "", "element_value"))
        assertEquals(CrownOverride("k52", "X"), inherited.get(1L, "base", burst, "element_value"))
        assertTrue(inherited.bind(1L, "base", burst, "element_value", null).overrides.isEmpty())
    }

    @Test
    fun namesIdsCapacitiesAndUnsupportedBindingsAreValidated() {
        val model = CrownContexts()
        assertEquals("瞄准", model.addLayer("base", "  瞄准  ").sets[0].layers[0].name)
        expectIllegal { model.addLayer("base", "   ") }
        expectIllegal { model.addLayer("base", "x".repeat(17)) }
        expectIllegal { model.addLayer("base", "瞄准").addLayer("base", "瞄准") }
        expectIllegal { model.addLayer("missing", "瞄准") }
        expectIllegal { model.renameLayer("base", "missing", "新名") }
        expectIllegal { model.addLayer("base", "瞄\n准") }

        var manyLayers = model
        for (index in 1..12) manyLayers = manyLayers.addLayer("base", "层$index")
        expectIllegal { manyLayers.addLayer("base", "层13") }
        expectIllegal { manyLayers.renameLayer("base", manyLayers.sets[0].layers[1].id, "层1") }

        val only = CrownContexts()
        expectIllegal { only.bind(1L, "base", "", "element_value", CrownOverride("DCS:42", "配置")) }
        expectIllegal { only.bind(1L, "base", "", "element_value", CrownOverride("gb12", "组")) }
        expectIllegal { only.bind(1L, "base", "", "element_unknown", CrownOverride("k51", "W")) }
        expectIllegal { only.bind(1L, "missing", "", "element_value", CrownOverride("k51", "W")) }
        expectIllegal { only.bind(1L, "base", "", "element_value", CrownOverride("@hold:missing", "层")) }
        val maxLabel = "x".repeat(256)
        assertEquals(
            CrownOverride("k51", maxLabel),
            only.bind(1L, "base", "", "element_value", CrownOverride("k51", maxLabel))
                .get(1L, "base", "", "element_value")
        )
        expectIllegal { only.bind(1L, "base", "", "element_value", CrownOverride("k51", "x".repeat(257))) }
    }

    @Test
    fun supportedTagsSlotsAndContextActions() {
        val validMacro = CrownBindingActions.encodeMacro(
            listOf(
                CrownBindingActions.Step.Input("k51", true),
                CrownBindingActions.Step.Input("k51", false)
            )
        )
        listOf(
            "k1", "k51", "k32767", "m1", "m5", "SU", "SD", "lt", "rt",
            "g1", "g4096", "g65535", "null", validMacro,
            "@hold:layer-1", "@toggle:layer-1", "@switch:", "@switch:layer-1"
        ).forEach { assertTrue(it, CrownContexts.supports(it)) }
        assertTrue(CrownOverride.supports("k51"))
        listOf("lt", "rt").forEach { tag ->
            val bound = CrownContexts().bind(1L, "base", "", "element_value", CrownOverride(tag, tag.uppercase()))
            assertEquals(CrownOverride(tag, tag.uppercase()), bound.get(1L, "base", "", "element_value"))
        }
        listOf(
            "", "k0", "k32768", "k-1", "m0", "m6", "g0", "g65536",
            "DCS:42", "gb12", "gb", "MMS", "CMS", "LS", "RS",
            "CLYR:base", "CHLD:aim", "CMAC:[]", "CMAC:[", " k51",
            "@set:base", "@set:", "@hold:", "@toggle:", "@set:a/b", "@other:x"
        ).forEach { assertFalse(it, CrownContexts.supports(it)) }

        val slots = listOf(
            "element_value", "element_up_value", "element_down_value",
            "element_left_value", "element_right_value", "element_middle_value"
        )
        assertEquals(slots, CrownContexts.SUPPORTED_SLOTS)
        slots.forEach {
            assertTrue(it, CrownContexts.isSupportedSlot(it))
            assertNotNullBinding(it)
        }
        assertFalse(CrownContexts.isSupportedSlot("element_other_value"))
    }

    private fun assertNotNullBinding(slot: String) {
        val bound = CrownContexts().bind(1L, "base", "", slot, CrownOverride("k51", "W"))
        assertEquals(CrownOverride("k51", "W"), bound.get(1L, "base", "", slot))
    }

    @Test
    fun deleteLayerClearsLayerReferences() {
        val model = CrownContexts().addLayer("base", "瞄准")
        val aim = model.sets[0].layers[0].id
        val filled = model
            .bind(1L, "base", "", "element_up_value", CrownOverride("@hold:$aim", "瞄准"))
            .bind(1L, "base", "", "element_down_value", CrownOverride("@toggle:$aim", "切换"))
            .bind(1L, "base", aim, "element_value", CrownOverride("k51", "W"))

        val layerDeleted = filled.deleteLayer("base", aim)
        assertTrue(layerDeleted.sets[0].layers.isEmpty())
        assertNull(layerDeleted.get(1L, "base", "", "element_up_value"))
        assertNull(layerDeleted.get(1L, "base", "", "element_down_value"))
        assertNull(layerDeleted.get(1L, "base", aim, "element_value"))
    }

    @Test
    fun encodeOnlyIncludesSelectedElementAndDecodeUsesProvidedRowIds() {
        val model = CrownContexts()
            .addLayer("base", "瞄准")
            .bind(7L, "base", "", "element_value", CrownOverride("k51", "W"))
            .bind(7L, "base", "layer-1", "element_up_value", CrownOverride("k87", "F"))
            .bind(8L, "base", "", "element_value", CrownOverride("k29", "A"))
        val encoded7 = model.encode(7L)
        assertTrue(encoded7.contains("\"version\":1"))
        assertTrue(encoded7.contains("\"sets\""))
        assertTrue(encoded7.contains("\"overrides\""))
        assertTrue(encoded7.contains("\"setId\":\"base\""))
        assertTrue(encoded7.contains("\"layerId\":\"layer-1\""))
        assertTrue(encoded7.contains("\"slot\":\"element_up_value\""))
        assertFalse(encoded7.contains("k29"))
        assertFalse(encoded7.contains("deviceId"))

        val decoded = CrownContexts.decode(mapOf(100L to encoded7, 200L to model.encode(8L)))
        assertEquals(model.sets, decoded.sets)
        assertEquals(
            CrownOverride("k51", "W"),
            decoded.get(100L, "base", "", "element_value")
        )
        assertEquals(
            CrownOverride("k87", "F"),
            decoded.get(100L, "base", "layer-1", "element_up_value")
        )
        assertEquals(
            CrownOverride("k29", "A"),
            decoded.get(200L, "base", "", "element_value")
        )
        assertNull(decoded.get(7L, "base", "", "element_value"))
    }

    @Test
    fun decodeSafelyFallsBackOnBadDataAndDropsInvalidOverrides() {
        assertEquals(CrownContexts(), CrownContexts.decode(emptyMap()))
        listOf("", "{", "[]", "{}", "null", "{\"version\":2,\"sets\":[]}").forEach {
            assertEquals(it, CrownContexts(), CrownContexts.decode(mapOf(1L to it)))
        }
        val valid = CrownContexts().bind(1L, "base", "", "element_value", CrownOverride("k51", "W")).encode(1L)
        assertEquals(1, CrownContexts.decode(mapOf(1L to "{bad", 2L to valid)).overrides[2L]?.size)

        val manuallyBuilt = valid.replace(
            "\"overrides\":[",
            "\"overrides\":[{\"setId\":\"base\",\"layerId\":\"\",\"slot\":\"element_value\",\"tag\":\"DCS:1\",\"label\":\"x\"}," +
                "{\"setId\":\"base\",\"layerId\":\"\",\"slot\":\"element_value\",\"tag\":\"gb1\",\"label\":\"x\"}," +
                "{\"setId\":\"base\",\"layerId\":\"\",\"slot\":\"element_other_value\",\"tag\":\"k52\",\"label\":\"x\"}," +
                "{\"setId\":\"base\",\"layerId\":\"missing\",\"slot\":\"element_value\",\"tag\":\"k53\",\"label\":\"x\"}," +
                "{\"setId\":\"base\",\"layerId\":\"\",\"slot\":\"element_up_value\",\"tag\":\"@set:missing\",\"label\":\"x\"}," +
                "{\"setId\":\"base\",\"layerId\":\"\",\"slot\":\"element_down_value\",\"tag\":\"m2\",\"label\":\"M\"},"
        )
        val filtered = CrownContexts.decode(mapOf(5L to manuallyBuilt))
        assertEquals(2, filtered.overrides[5L]?.size)
        assertEquals(CrownOverride("k51", "W"), filtered.get(5L, "base", "", "element_value"))
        assertEquals(CrownOverride("m2", "M"), filtered.get(5L, "base", "", "element_down_value"))
        assertNull(filtered.resolve(5L, "base", emptyList(), "element_up_value"))

        val trailing = valid + " trailing"
        assertEquals(CrownContexts(), CrownContexts.decode(mapOf(1L to trailing)))
        val longLabel = valid.replace("\"label\":\"W\"", "\"label\":\"${"x".repeat(257)}\"")
        assertEquals(CrownContexts(), CrownContexts.decode(mapOf(1L to longLabel)))
    }

    @Test
    fun layerStackOrdersActivationsKeepsHoldsAndToggleLocksIndependent() {
        val stack = CrownLayerStack()
        val otherStack = CrownLayerStack()
        val firstOwner = Any()
        val secondOwner = Any()
        assertTrue(stack.active.isEmpty())

        stack.hold("aim", firstOwner, true)
        stack.hold("rapid", secondOwner, true)
        stack.hold("aim", secondOwner, true)
        assertEquals(listOf("aim", "rapid"), stack.active)
        stack.hold("aim", firstOwner, false)
        assertEquals(listOf("aim", "rapid"), stack.active)
        stack.hold("aim", firstOwner, false)
        assertEquals(listOf("aim", "rapid"), stack.active)
        stack.hold("aim", secondOwner, false)
        assertEquals(listOf("rapid"), stack.active)

        // Locking while held keeps the layer active after the hold is released.
        stack.toggle("rapid")
        assertEquals(listOf("rapid"), stack.active)
        stack.hold("rapid", secondOwner, false)
        assertEquals(listOf("rapid"), stack.active)
        stack.toggle("rapid")
        assertTrue(stack.active.isEmpty())

        // Unlocking a still-held layer keeps it active until every hold source releases.
        stack.toggle("aim")
        assertEquals(listOf("aim"), stack.active)
        stack.hold("aim", firstOwner, true)
        stack.toggle("aim")
        assertEquals(listOf("aim"), stack.active)
        stack.hold("aim", firstOwner, false)
        assertTrue(stack.active.isEmpty())

        stack.hold("a", firstOwner, true)
        stack.hold("b", secondOwner, true)
        stack.toggle("a")
        stack.hold("a", secondOwner, true)
        stack.hold("a", firstOwner, false)
        assertEquals(listOf("a", "b"), stack.active)
        stack.hold("a", secondOwner, false)
        assertEquals(listOf("a", "b"), stack.active)
        stack.hold("b", secondOwner, false)
        assertEquals(listOf("a"), stack.active)
        stack.toggle("a")
        assertTrue(stack.active.isEmpty())

        stack.toggle("one")
        stack.hold("two", firstOwner, true)
        stack.clear()
        assertTrue(stack.active.isEmpty())
        assertTrue(otherStack.active.isEmpty())

        // Active is a cached read-only live view (no per-call list copy).
        stack.toggle("aim")
        val view = stack.active
        assertEquals(listOf("aim"), view)
        assertEquals(view, stack.active)
        try {
            @Suppress("UNCHECKED_CAST")
            val mutable = view as MutableList<String>
            mutable.add("other")
            fail("Active view must be read-only")
        } catch (_: UnsupportedOperationException) {
        }
        stack.clear()
        assertTrue(view.isEmpty())
        assertTrue(stack.active.isEmpty())
    }

    @Test
    fun layerOwnedControlsAndBaseVisibilityResolveByActiveLayers() {
        val model = CrownContexts()
            .addLayer("base", "瞄准")
            .addLayer("base", "载具")
        val aim = model.sets[0].layers[0].id
        val vehicle = model.sets[0].layers[1].id

        assertEquals("", model.ownerLayer(1L))
        val withOwner = model.setOwnerLayer(2L, "base", aim)
        assertEquals(aim, withOwner.ownerLayer(2L))
        assertEquals("", model.ownerLayer(2L))
        assertEquals(setOf(2L), withOwner.elementsOwnedByLayer(aim))
        assertTrue(withOwner.elementsOwnedByLayer("").isEmpty())
        assertTrue(withOwner.elementsOwnedByLayer(vehicle).isEmpty())

        assertFalse(withOwner.resolveVisibility(2L, "base", emptyList()))
        assertTrue(withOwner.resolveVisibility(2L, "base", listOf(aim)))
        assertFalse(withOwner.resolveVisibility(2L, "base", listOf(vehicle)))
        assertTrue(withOwner.resolveVisibility(2L, "base", listOf(vehicle, aim)))

        val clearedOwner = withOwner.setOwnerLayer(2L, "base", "")
        assertEquals("", clearedOwner.ownerLayer(2L))
        assertFalse(clearedOwner.elementMeta.containsKey(2L))
        expectIllegal { model.setOwnerLayer(2L, "base", "missing") }
        expectIllegal { model.setOwnerLayer(2L, "missing", aim) }

        val hiddenAim = model.setHiddenInLayer(1L, "base", aim, true)
        assertFalse(model.isHiddenInLayer(1L, aim))
        assertTrue(hiddenAim.isHiddenInLayer(1L, aim))
        assertFalse(hiddenAim.isHiddenInLayer(1L, vehicle))
        assertFalse(hiddenAim.isHiddenInLayer(1L, ""))
        assertTrue(hiddenAim.resolveVisibility(1L, "base", emptyList()))
        assertTrue(hiddenAim.resolveVisibility(1L, "base", listOf("missing")))
        assertFalse(hiddenAim.resolveVisibility(1L, "base", listOf(aim)))
        assertFalse(hiddenAim.resolveVisibility(1L, "base", listOf(aim, vehicle)))
        assertFalse(hiddenAim.resolveVisibility(1L, "base", listOf(vehicle, aim)))

        val hiddenBoth = hiddenAim.setHiddenInLayer(1L, "base", vehicle, true)
        assertFalse(hiddenBoth.resolveVisibility(1L, "base", listOf(aim, vehicle)))
        assertFalse(hiddenBoth.resolveVisibility(1L, "base", listOf(vehicle, aim)))
        val unhidden = hiddenBoth.setHiddenInLayer(1L, "base", aim, false)
        assertFalse(unhidden.isHiddenInLayer(1L, aim))
        assertTrue(unhidden.resolveVisibility(1L, "base", listOf(aim)))
        assertFalse(unhidden.resolveVisibility(1L, "base", listOf(vehicle, aim)))
        assertFalse(unhidden.resolveVisibility(1L, "base", listOf(aim, vehicle)))
        expectIllegal { model.setHiddenInLayer(1L, "base", "", true) }
        expectIllegal { model.setHiddenInLayer(1L, "base", "missing", true) }
        expectIllegal { model.setHiddenInLayer(1L, "missing", aim, true) }
    }

    @Test
    fun layerActionsParseEncodeAndValidateAttachedKeys() {
        assertEquals(
            CrownLayerAction("@switch:", "", "k48"),
            CrownContexts.parseLayerAction("@switch:|k48")
        )
        assertEquals(
            CrownLayerAction("@toggle:", "layer-1", "k48"),
            CrownContexts.parseLayerAction("@toggle:layer-1|k48")
        )
        assertEquals(
            CrownLayerAction("@hold:", "layer-1", "m3"),
            CrownContexts.parseLayerAction("@hold:layer-1|m3")
        )
        assertEquals(
            CrownLayerAction("@switch:", "", null),
            CrownContexts.parseLayerAction("@switch:")
        )
        assertEquals(
            CrownLayerAction("@hold:", "layer-1", null),
            CrownContexts.parseLayerAction("@hold:layer-1")
        )
        assertEquals("@switch:|k48", CrownContexts.encodeLayerAction("@switch:", "", "k48"))
        assertEquals(
            "@toggle:layer-1|k48",
            CrownContexts.encodeLayerAction("@toggle:", "layer-1", "k48")
        )
        assertEquals("@hold:layer-1", CrownContexts.encodeLayerAction("@hold:", "layer-1"))

        val macro = CrownBindingActions.encodeMacro(
            listOf(
                CrownBindingActions.Step.Input("k51", true),
                CrownBindingActions.Step.Input("k51", false)
            )
        )
        assertEquals(
            CrownLayerAction("@hold:", "layer-1", macro),
            CrownContexts.parseLayerAction("@hold:layer-1|$macro")
        )

        listOf(
            "@toggle:layer-1|@hold:layer-2",
            "@hold:layer-1|@set:base",
            "@switch:|@toggle:layer-2",
            "@toggle:layer-1|null",
            "@hold:layer-1|",
            "@hold:|k48",
            "@toggle:|k48",
            "@switch:a/b",
            "@hold:layer-1|DCS:42",
            "@other:x"
        ).forEach { assertNull(it, CrownContexts.parseLayerAction(it)) }
        listOf(
            "@toggle:layer-1|@hold:layer-2",
            "@hold:layer-1|@set:base",
            "@switch:|@toggle:layer-2",
            "@toggle:layer-1|null",
            "@hold:layer-1|",
            "@switch:|null",
            "@switch:a/b"
        ).forEach { assertFalse(it, CrownContexts.supports(it)) }
        assertTrue(CrownContexts.supports("@switch:|k48"))
        assertTrue(CrownContexts.supports("@toggle:layer-1|k48"))
        assertTrue(CrownContexts.supports("@hold:layer-1|m3"))
        assertTrue(CrownContexts.supports("@hold:layer-1|$macro"))
    }

    @Test
    fun switchActionValidatesReferencesAndDeleteLayerCleansMetaAndOverrides() {
        assertTrue(CrownContexts.supports("@switch:"))
        assertTrue(CrownContexts.supports("@switch:layer-1"))
        listOf(
            "@switch:a/b", "@switch: layer-1", "@switch:" + "x".repeat(65)
        ).forEach { assertFalse(it, CrownContexts.supports(it)) }

        val base = CrownContexts()
            .addLayer("base", "瞄准")
            .addLayer("base", "载具")
        val aim = base.sets[0].layers[0].id
        val vehicle = base.sets[0].layers[1].id
        val bound = base
            .bind(1L, "base", "", "element_value", CrownOverride("@switch:", "基础层"))
            .bind(1L, "base", "", "element_up_value", CrownOverride("@switch:$aim", "瞄准"))
            .bind(1L, "base", "", "element_down_value", CrownOverride("@switch:$vehicle", "载具"))
            .bind(1L, "base", "", "element_left_value", CrownOverride("@hold:$aim|k51", "瞄准"))
            .bind(1L, "base", "", "element_right_value", CrownOverride("@toggle:$aim|m3", "锁定"))
            .bind(1L, "base", "", "element_middle_value", CrownOverride("@switch:|k48", "基础层"))
        expectIllegal {
            base.bind(1L, "base", "", "element_value", CrownOverride("@switch:missing", "坏"))
        }
        expectIllegal {
            base.bind(1L, "base", "", "element_value", CrownOverride("@toggle:$aim|@hold:$vehicle", "嵌套"))
        }
        expectIllegal {
            base.bind(1L, "base", "", "element_value", CrownOverride("@hold:$aim|null", "禁用"))
        }

        val populated = bound
            .setOwnerLayer(2L, "base", aim)
            .setHiddenInLayer(3L, "base", aim, true)
            .setHiddenInLayer(3L, "base", vehicle, true)
        assertEquals(setOf(2L), populated.elementsOwnedByLayer(aim))

        val deleted = populated.deleteLayer("base", aim)
        assertTrue(deleted.sets[0].layers.none { it.id == aim })
        assertNull(deleted.get(1L, "base", "", "element_up_value"))
        assertNull(deleted.get(1L, "base", "", "element_left_value"))
        assertNull(deleted.get(1L, "base", "", "element_right_value"))
        assertEquals(CrownOverride("@switch:", "基础层"), deleted.get(1L, "base", "", "element_value"))
        assertEquals(
            CrownOverride("@switch:$vehicle", "载具"),
            deleted.get(1L, "base", "", "element_down_value")
        )
        assertEquals(
            CrownOverride("@switch:|k48", "基础层"),
            deleted.get(1L, "base", "", "element_middle_value")
        )
        assertEquals("", deleted.ownerLayer(2L))
        assertFalse(deleted.elementMeta.containsKey(2L))
        assertFalse(deleted.isHiddenInLayer(3L, aim))
        assertTrue(deleted.isHiddenInLayer(3L, vehicle))
        assertTrue(deleted.elementsOwnedByLayer(aim).isEmpty())
    }

    @Test
    fun switchExclusiveReplacesHoldsAndLocksWithSingleLayer() {
        val stack = CrownLayerStack()
        val owner = Any()
        val secondOwner = Any()
        stack.hold("aim", owner, true)
        stack.toggle("rapid")
        assertEquals(listOf("aim", "rapid"), stack.active)

        stack.switchExclusive("vehicle")
        assertEquals(listOf("vehicle"), stack.active)
        stack.hold("aim", owner, false)
        assertEquals(listOf("vehicle"), stack.active)

        stack.switchExclusive("rapid")
        assertEquals(listOf("rapid"), stack.active)
        // The exclusive target starts locked; unlocking without holds clears it.
        stack.toggle("rapid")
        assertTrue(stack.active.isEmpty())

        stack.hold("one", owner, true)
        stack.switchExclusive("two")
        stack.hold("one", owner, false)
        assertEquals(listOf("two"), stack.active)
        stack.hold("two", secondOwner, true)
        stack.toggle("two")
        assertEquals(listOf("two"), stack.active)
        stack.hold("two", secondOwner, false)
        assertTrue(stack.active.isEmpty())

        stack.hold("a", owner, true)
        stack.toggle("b")
        stack.switchExclusive("")
        assertTrue(stack.active.isEmpty())
        stack.hold("a", owner, false)
        assertTrue(stack.active.isEmpty())
        stack.toggle("a")
        assertEquals(listOf("a"), stack.active)
    }

    @Test
    fun encodeDecodeRoundTripsLayerMetaAndAcceptsLegacyPayload() {
        val base = CrownContexts()
            .addLayer("base", "瞄准")
            .addLayer("base", "载具")
        val aim = base.sets[0].layers[0].id
        val vehicle = base.sets[0].layers[1].id
        val model = base
            .bind(7L, "base", "", "element_value", CrownOverride("@switch:$aim|k48", "瞄准"))
            .setOwnerLayer(7L, "base", aim)
            .bind(8L, "base", "", "element_value", CrownOverride("k51", "W"))
            .setHiddenInLayer(8L, "base", aim, true)

        val encoded7 = model.encode(7L)
        assertTrue(encoded7.contains("\"ownerLayer\":\"$aim\""))
        assertFalse(encoded7.contains("\"hiddenLayers\""))

        val encoded8 = model.encode(8L)
        assertFalse(encoded8.contains("\"ownerLayer\""))
        assertTrue(encoded8.contains("\"hiddenLayers\":[\"$aim\"]"))

        val decoded = CrownContexts.decode(mapOf(100L to encoded7, 200L to encoded8))
        assertEquals(model.sets, decoded.sets)
        assertEquals(aim, decoded.ownerLayer(100L))
        assertEquals("", decoded.ownerLayer(200L))
        assertEquals(setOf(100L), decoded.elementsOwnedByLayer(aim))
        assertTrue(decoded.isHiddenInLayer(200L, aim))
        assertFalse(decoded.isHiddenInLayer(200L, vehicle))
        assertEquals(
            CrownOverride("@switch:$aim|k48", "瞄准"),
            decoded.get(100L, "base", "", "element_value")
        )

        val legacy = "{\"version\":1,\"sets\":[{\"id\":\"base\",\"name\":\"默认\",\"layers\":[]}]," +
            "\"overrides\":[]}"
        val legacyDecoded = CrownContexts.decode(mapOf(1L to legacy))
        assertEquals(CrownContexts(), legacyDecoded)
        assertTrue(legacyDecoded.elementMeta.isEmpty())

        val plain = CrownContexts().encode(1L)
        assertFalse(plain.contains("\"ownerLayer\""))
        assertFalse(plain.contains("\"hiddenLayers\""))

        val badType = encoded8.replace("\"hiddenLayers\":[\"$aim\"]", "\"hiddenLayers\":\"$aim\"")
        assertEquals(CrownContexts(), CrownContexts.decode(mapOf(1L to badType)))
        val unknownField = encoded8.replace("\"version\":1", "\"version\":1,\"unexpected\":1")
        assertEquals(CrownContexts(), CrownContexts.decode(mapOf(1L to unknownField)))
    }

    @Test
    fun removeElementsCleansOverridesAndLayerMeta() {
        val model = CrownContexts()
            .addLayer("base", "瞄准")
            .bind(1L, "base", "", "element_value", CrownOverride("k51", "W"))
            .bind(2L, "base", "", "element_value", CrownOverride("k52", "X"))
            .bind(3L, "base", "", "element_value", CrownOverride("k53", "C"))
            .setOwnerLayer(1L, "base", "layer-1")
            .setHiddenInLayer(2L, "base", "layer-1", true)
            .setHiddenInLayer(3L, "base", "layer-1", true)
        val removed = model.removeElements(setOf(1L, 3L))
        assertNull(removed.get(1L, "base", "", "element_value"))
        assertNull(removed.get(3L, "base", "", "element_value"))
        assertEquals(CrownOverride("k52", "X"), removed.get(2L, "base", "", "element_value"))
        assertEquals(setOf(2L), removed.overrides.keys)
        assertFalse(removed.elementMeta.containsKey(1L))
        assertFalse(removed.elementMeta.containsKey(3L))
        assertTrue(removed.isHiddenInLayer(2L, "layer-1"))
        assertEquals("", removed.ownerLayer(1L))
        assertEquals(model, model.removeElements(emptySet()))
        assertEquals(model, model.removeElements(setOf(99L)))
    }

    @Test
    fun switchExclusiveEmptyClearsHoldsAndLocks() {
        val stack = CrownLayerStack()
        val owner = Any()
        stack.hold("aim", owner, true)
        stack.toggle("rapid")
        assertEquals(listOf("aim", "rapid"), stack.active)

        stack.switchExclusive("")
        assertTrue(stack.active.isEmpty())
        stack.hold("aim", owner, false)
        assertTrue(stack.active.isEmpty())
        stack.toggle("rapid")
        assertEquals(listOf("rapid"), stack.active)

        stack.switchExclusive("vehicle")
        assertEquals(listOf("vehicle"), stack.active)
        stack.switchExclusive("")
        assertTrue(stack.active.isEmpty())
        stack.toggle("vehicle")
        assertEquals(listOf("vehicle"), stack.active)
    }

    @Test
    fun toggleParentCascadesOffActiveDescendantsWithoutAffectingSiblings() {
        val modelA = CrownContexts().addLayer("base", "A")
        val aId = modelA.sets[0].layers[0].id
        val modelB = modelA.addLayer("base", "B", aId)
        val bId = modelB.sets[0].layers[1].id
        val modelC = modelB.addLayer("base", "C", bId)
        val cId = modelC.sets[0].layers[2].id
        val modelD = modelC.addLayer("base", "D")
        val dId = modelD.sets[0].layers[3].id

        assertEquals(setOf(bId, cId), modelD.descendantsOf("base", aId))
        assertEquals(setOf(cId), modelD.descendantsOf("base", bId))
        assertEquals(emptySet<String>(), modelD.descendantsOf("base", cId))

        // Base -> A -> B -> toggle A closes both A and child B back to Base.
        val stack = CrownLayerStack()
        stack.toggle(aId, modelD.descendantsOf("base", aId))
        stack.toggle(bId, modelD.descendantsOf("base", bId))
        assertEquals(listOf(aId, bId), stack.active)
        stack.toggle(aId, modelD.descendantsOf("base", aId))
        assertTrue(stack.active.isEmpty())

        // With sibling D active: [D, A, B, C] -> toggle B closes B & C leaving [D, A]; toggle A leaves [D].
        stack.toggle(dId, modelD.descendantsOf("base", dId))
        stack.toggle(aId, modelD.descendantsOf("base", aId))
        stack.toggle(bId, modelD.descendantsOf("base", bId))
        stack.toggle(cId, modelD.descendantsOf("base", cId))
        assertEquals(listOf(dId, aId, bId, cId), stack.active)
        stack.toggle(bId, modelD.descendantsOf("base", bId))
        assertEquals(listOf(dId, aId), stack.active)
        stack.toggle(aId, modelD.descendantsOf("base", aId))
        assertEquals(listOf(dId), stack.active)

        // Entered child B directly via switchExclusive; toggling parent A closes B back to Base.
        stack.switchExclusive(bId)
        assertEquals(listOf(bId), stack.active)
        stack.toggle(aId, modelD.descendantsOf("base", aId))
        assertTrue(stack.active.isEmpty())
    }

    @Test
    fun validationErrorsExposeStructuredCodes() {
        val model = CrownContexts().addLayer("base", "Aim")
        val dup = try { model.addLayer("base", "Aim"); null } catch (e: CrownContextValidationException) { e }
        assertEquals(CrownContextValidationException.Code.LAYER_NAME_EXISTS, dup?.code)
        val empty = try { model.addLayer("base", "   "); null } catch (e: CrownContextValidationException) { e }
        assertEquals(CrownContextValidationException.Code.NAME_EMPTY, empty?.code)
    }

    private fun expectCode(code: CrownContextValidationException.Code, block: () -> Unit) {
        try {
            block()
            fail("Expected CrownContextValidationException($code)")
        } catch (e: CrownContextValidationException) {
            assertEquals(code, e.code)
        }
    }

    @Test
    fun nestedLayerInheritanceResolvesOverridesByChainAndActiveStack() {
        val a = CrownContexts().addLayer("base", "A")
        val aId = a.sets[0].layers[0].id
        val b = a.addLayer("base", "B", aId)
        val bId = b.sets[0].layers[1].id
        val c = b.addLayer("base", "C", bId)
        val cId = c.sets[0].layers[2].id
        assertEquals(aId, c.sets[0].layers[1].parentLayerId)
        assertEquals(bId, c.sets[0].layers[2].parentLayerId)

        val bound = c
            .bind(1L, "base", "", "element_value", CrownOverride("k51", "W"))
            .bind(1L, "base", "", "element_down_value", CrownOverride("k52", "X"))
            .bind(1L, "base", aId, "element_value", CrownOverride("k47", "G"))
            .bind(1L, "base", aId, "element_up_value", CrownOverride("k48", "H"))
            .bind(1L, "base", aId, "element_left_value", CrownOverride("k54", "L"))
            .bind(1L, "base", bId, "element_up_value", CrownOverride("k49", "I"))
            .bind(1L, "base", cId, "element_value", CrownOverride("k50", "J"))

        // C inherits B, B inherits A, and Base is the final fallback.
        assertEquals(CrownOverride("k50", "J"), bound.resolve(1L, "base", listOf(cId), "element_value"))
        assertEquals(CrownOverride("k49", "I"), bound.resolve(1L, "base", listOf(bId), "element_up_value"))
        assertEquals(CrownOverride("k49", "I"), bound.resolve(1L, "base", listOf(cId), "element_up_value"))
        assertEquals(CrownOverride("k54", "L"), bound.resolve(1L, "base", listOf(cId), "element_left_value"))
        assertEquals(CrownOverride("k52", "X"), bound.resolve(1L, "base", listOf(cId), "element_down_value"))
        assertNull(bound.resolve(1L, "base", listOf(cId), "element_right_value"))

        // Multi-active stack: last active layer wins, including overrides found in its ancestry first.
        assertEquals(CrownOverride("k47", "G"), bound.resolve(1L, "base", listOf(cId, bId), "element_value"))
        assertEquals(CrownOverride("k49", "I"), bound.resolve(1L, "base", listOf(cId, bId), "element_up_value"))
        assertEquals(CrownOverride("k50", "J"), bound.resolve(1L, "base", listOf(bId, cId), "element_value"))
        assertEquals(CrownOverride("k49", "I"), bound.resolve(1L, "base", listOf(bId, cId), "element_up_value"))

        // Explicit disable in C blocks inherited A/Base overrides until removed.
        val disabledC = bound.bind(1L, "base", cId, "element_value", CrownOverride("null", "禁用"))
        assertEquals(CrownOverride("null", "禁用"), disabledC.resolve(1L, "base", listOf(cId), "element_value"))
        assertEquals(CrownOverride("k47", "G"), disabledC.resolve(1L, "base", listOf(bId), "element_value"))
        val reenabled = disabledC.bind(1L, "base", cId, "element_value", null)
        assertEquals(CrownOverride("k47", "G"), reenabled.resolve(1L, "base", listOf(cId), "element_value"))
        assertEquals(CrownOverride("k49", "I"), reenabled.resolve(1L, "base", listOf(cId), "element_up_value"))

        // Explicit override on C itself takes priority over B and A.
        val overrideC = reenabled.bind(1L, "base", cId, "element_up_value", CrownOverride("k53", "K"))
        assertEquals(CrownOverride("k53", "K"), overrideC.resolve(1L, "base", listOf(cId), "element_up_value"))
        assertEquals(CrownOverride("k49", "I"), overrideC.resolve(1L, "base", listOf(bId), "element_up_value"))
    }

    @Test
    fun ancestryChainAndInheritanceAwareVisibilityFollowParentChain() {
        val modelA = CrownContexts().addLayer("base", "A")
        val aId = modelA.sets[0].layers[0].id
        val modelB = modelA.addLayer("base", "B", aId)
        val bId = modelB.sets[0].layers[1].id
        val modelC = modelB.addLayer("base", "C", bId)
        val cId = modelC.sets[0].layers[2].id
        val modelD = modelC.addLayer("base", "D")
        val dId = modelD.sets[0].layers[3].id

        assertEquals(emptyList<String>(), modelD.ancestryChain("base", ""))
        assertEquals(emptyList<String>(), modelD.ancestryChain("base", "missing"))
        assertEquals(emptyList<String>(), modelD.ancestryChain("missing", aId))
        assertEquals(listOf(aId), modelD.ancestryChain("base", aId))
        assertEquals(listOf(aId, bId, cId), modelD.ancestryChain("base", cId))
        assertEquals(emptySet<String>(), modelD.ancestorsOf("base", aId))
        assertEquals(setOf(aId, bId), modelD.ancestorsOf("base", cId))

        val owned = modelD.setOwnerLayer(2L, "base", aId)
        assertFalse(owned.isInheritedInLayer(1L, "base", ""))
        assertTrue(owned.isInheritedInLayer(1L, "base", aId))
        assertTrue(owned.isInheritedInLayer(1L, "base", cId))
        assertFalse(owned.isInheritedInLayer(2L, "base", aId))
        assertTrue(owned.isInheritedInLayer(2L, "base", bId))
        assertTrue(owned.isInheritedInLayer(2L, "base", cId))
        assertFalse(owned.isInheritedInLayer(2L, "base", dId))

        // Base control hidden in A propagates to B and C, stays hidden when sibling D is stacked on top of A/B,
        // and remains visible when only unrelated D is active.
        val hiddenA = owned.setHiddenInLayer(1L, "base", aId, true)
        assertFalse(hiddenA.resolveVisibility(1L, "base", listOf(aId)))
        assertFalse(hiddenA.resolveVisibility(1L, "base", listOf(bId)))
        assertFalse(hiddenA.resolveVisibility(1L, "base", listOf(cId)))
        assertTrue(hiddenA.resolveVisibility(1L, "base", listOf(dId)))
        assertFalse(hiddenA.resolveVisibility(1L, "base", listOf(aId, dId)))
        assertFalse(hiddenA.resolveVisibility(1L, "base", listOf(bId, dId)))
        assertFalse(hiddenA.resolveVisibility(1L, "base", listOf(dId, aId)))

        // C explicitly restores the control without affecting parent A/B.
        val restoredC = hiddenA.setHiddenInLayer(1L, "base", cId, false)
        assertEquals(setOf(cId), restoredC.elementMeta[1L]?.shownLayers)
        assertTrue(restoredC.resolveVisibility(1L, "base", listOf(cId)))
        assertFalse(restoredC.resolveVisibility(1L, "base", listOf(bId)))
        assertFalse(restoredC.resolveVisibility(1L, "base", listOf(aId)))
        assertTrue(restoredC.resolveVisibility(1L, "base", listOf(bId, cId)))
        assertFalse(restoredC.resolveVisibility(1L, "base", listOf(cId, bId)))
        assertFalse(restoredC.isHiddenInLayer(1L, cId))

        // Hiding again in C removes the explicit restore for that layer.
        val rehiddenC = restoredC.setHiddenInLayer(1L, "base", cId, true)
        assertTrue(rehiddenC.isHiddenInLayer(1L, cId))
        assertTrue(rehiddenC.elementMeta[1L]?.shownLayers.isNullOrEmpty())
        assertFalse(rehiddenC.resolveVisibility(1L, "base", listOf(cId)))

        // Controls owned by A are inherited by B/C, can be hidden in B, and restored in C.
        val hiddenB = hiddenA.setHiddenInLayer(2L, "base", bId, true)
        assertTrue(hiddenB.resolveVisibility(2L, "base", listOf(aId)))
        assertFalse(hiddenB.resolveVisibility(2L, "base", listOf(bId)))
        assertFalse(hiddenB.resolveVisibility(2L, "base", listOf(cId)))
        assertFalse(hiddenB.resolveVisibility(2L, "base", listOf(dId)))
        val restoredOwnedC = hiddenB.setHiddenInLayer(2L, "base", cId, false)
        assertTrue(restoredOwnedC.resolveVisibility(2L, "base", listOf(cId)))
        assertFalse(restoredOwnedC.resolveVisibility(2L, "base", listOf(bId)))
        assertTrue(restoredOwnedC.resolveVisibility(2L, "base", listOf(dId, cId)))
        assertTrue(restoredOwnedC.resolveVisibility(2L, "base", listOf(cId, dId)))
        assertFalse(restoredOwnedC.resolveVisibility(2L, "base", listOf(dId)))
    }

    @Test
    fun setLayerParentUpdatesParentAndRejectsSelfAndIndirectCycles() {
        val modelA = CrownContexts().addLayer("base", "A")
        val aId = modelA.sets[0].layers[0].id
        val modelB = modelA.addLayer("base", "B", aId)
        val bId = modelB.sets[0].layers[1].id
        val modelC = modelB.addLayer("base", "C", bId)
        val cId = modelC.sets[0].layers[2].id

        expectCode(CrownContextValidationException.Code.LAYER_CYCLE) {
            modelC.setLayerParent("base", aId, aId)
        }
        expectCode(CrownContextValidationException.Code.LAYER_CYCLE) {
            modelC.setLayerParent("base", aId, cId)
        }
        expectCode(CrownContextValidationException.Code.LAYER_CYCLE) {
            modelC.setLayerParent("base", bId, cId)
        }
        expectCode(CrownContextValidationException.Code.LAYER_NOT_FOUND) {
            modelC.setLayerParent("base", "missing", aId)
        }
        expectCode(CrownContextValidationException.Code.LAYER_NOT_FOUND) {
            modelC.setLayerParent("base", aId, "missing")
        }
        expectCode(CrownContextValidationException.Code.SET_NOT_FOUND) {
            modelC.setLayerParent("missing", aId, "")
        }

        // Reparent C directly under base, then under A, then back to B.
        val rootedC = modelC.setLayerParent("base", cId, "")
        assertEquals("", rootedC.sets[0].layers[2].parentLayerId)
        assertEquals(listOf(cId), rootedC.ancestryChain("base", cId))
        assertEquals(setOf(aId), rootedC.ancestorsOf("base", bId))
        val underA = rootedC.setLayerParent("base", cId, aId)
        assertEquals(listOf(aId, cId), underA.ancestryChain("base", cId))
        val underC = underA.setLayerParent("base", bId, cId)
        assertEquals(listOf(aId, cId, bId), underC.ancestryChain("base", bId))

        expectCode(CrownContextValidationException.Code.LAYER_NOT_FOUND) {
            modelC.addLayer("base", "Bad", "missing")
        }
        val added = modelC.addLayer("base", "ChildOfB", bId)
        assertEquals(bId, added.sets[0].layers.last().parentLayerId)
    }

    @Test
    fun deleteLayerReparentsDirectChildrenAndCleansShownLayers() {
        val root = CrownContexts().addLayer("base", "X")
        val xId = root.sets[0].layers[0].id
        val withA = root.addLayer("base", "A", xId)
        val aId = withA.sets[0].layers[1].id
        val withB = withA.addLayer("base", "B", aId)
        val bId = withB.sets[0].layers[2].id
        val withC = withB.addLayer("base", "C", bId)
        val cId = withC.sets[0].layers[3].id

        val populated = withC
            .setOwnerLayer(1L, "base", aId)
            .bind(1L, "base", aId, "element_value", CrownOverride("k51", "W"))
            .setHiddenInLayer(2L, "base", aId, true)
            .setHiddenInLayer(2L, "base", cId, false)
            .setHiddenInLayer(3L, "base", aId, true)

        assertEquals(setOf(xId, aId, bId), populated.ancestorsOf("base", cId))
        assertTrue(populated.elementMeta[2L]?.hiddenLayers?.contains(aId) == true)
        assertTrue(populated.elementMeta[2L]?.shownLayers?.contains(cId) == true)

        val deleted = populated.deleteLayer("base", aId)
        assertTrue(deleted.sets[0].layers.none { it.id == aId })
        // B was A's direct child and is reattached to A's parent X; C stays under B.
        assertEquals(xId, deleted.sets[0].layers.first { it.id == bId }.parentLayerId)
        assertEquals(bId, deleted.sets[0].layers.first { it.id == cId }.parentLayerId)
        assertEquals(listOf(xId, bId, cId), deleted.ancestryChain("base", cId))
        assertEquals("", deleted.ownerLayer(1L))
        assertNull(deleted.get(1L, "base", aId, "element_value"))
        assertFalse(deleted.isHiddenInLayer(2L, aId))
        assertFalse(deleted.isHiddenInLayer(3L, aId))

        // Element 2 still has shownLayers C (hidden A removed); element 3 has no remaining meta.
        assertEquals(setOf(cId), deleted.elementMeta[2L]?.shownLayers)
        assertTrue(deleted.elementMeta[2L]?.hiddenLayers.isNullOrEmpty())
        assertFalse(deleted.elementMeta.containsKey(3L))
        assertEquals("", deleted.ownerLayer(1L))
    }

    @Test
    fun encodeDecodeRoundTripsParentLayerAndShownLayersAndSanitizesCorruptData() {
        val modelA = CrownContexts().addLayer("base", "A")
        val aId = modelA.sets[0].layers[0].id
        val modelB = modelA.addLayer("base", "B", aId)
        val bId = modelB.sets[0].layers[1].id
        val modelC = modelB.addLayer("base", "C", bId)
        val cId = modelC.sets[0].layers[2].id
        val model = modelC
            .bind(7L, "base", aId, "element_value", CrownOverride("k47", "G"))
            .setHiddenInLayer(7L, "base", aId, true)
            .setHiddenInLayer(7L, "base", cId, false)
            .setHiddenInLayer(8L, "base", bId, true)

        val encoded = model.encode(7L)
        assertTrue(encoded.contains("\"parentLayerId\":\"$aId\""))
        assertTrue(encoded.contains("\"parentLayerId\":\"$bId\""))
        assertTrue(encoded.contains("\"hiddenLayers\":[\"$aId\"]"))
        assertTrue(encoded.contains("\"shownLayers\":[\"$cId\"]"))
        assertFalse(encoded.contains("\"parentLayerId\":\"\""))

        val decoded = CrownContexts.decode(mapOf(100L to encoded, 200L to model.encode(8L)))
        assertEquals(model.sets, decoded.sets)
        assertEquals(model.elementMeta[7L], decoded.elementMeta[100L])
        assertEquals(model.elementMeta[8L], decoded.elementMeta[200L])
        assertEquals(listOf(aId, bId, cId), decoded.ancestryChain("base", cId))
        assertTrue(decoded.resolveVisibility(100L, "base", listOf(cId)))
        assertFalse(decoded.resolveVisibility(100L, "base", listOf(bId)))
        assertFalse(decoded.resolveVisibility(100L, "base", listOf(aId)))
        assertTrue(decoded.resolveVisibility(200L, "base", listOf(aId)))
        assertFalse(decoded.resolveVisibility(200L, "base", listOf(bId)))
        assertEquals(CrownOverride("k47", "G"), decoded.resolve(100L, "base", listOf(cId), "element_value"))

        val plain = CrownContexts().encode(1L)
        assertFalse(plain.contains("\"shownLayers\""))
        assertFalse(plain.contains("\"parentLayerId\""))

        // Corrupt parentLayerId type / shownLayers type rejects the payload.
        val badParentType = encoded.replace("\"parentLayerId\":\"$aId\"", "\"parentLayerId\":42")
        assertEquals(CrownContexts(), CrownContexts.decode(mapOf(1L to badParentType)))
        val badShownType = encoded.replace("\"shownLayers\":[\"$cId\"]", "\"shownLayers\":\"$cId\"")
        assertEquals(CrownContexts(), CrownContexts.decode(mapOf(1L to badShownType)))
        val badParentValue = encoded.replace("\"parentLayerId\":\"$aId\"", "\"parentLayerId\":\"a/b\"")
        assertEquals(CrownContexts(), CrownContexts.decode(mapOf(1L to badParentValue)))

        // Dangling and cyclic parentLayerId values degrade safely to "" without losing layers/meta.
        val corrupt = "{\"version\":1,\"sets\":[{\"id\":\"base\",\"name\":\"默认\",\"layers\":[" +
            "{\"id\":\"layer-1\",\"name\":\"A\",\"parentLayerId\":\"layer-2\"}," +
            "{\"id\":\"layer-2\",\"name\":\"B\",\"parentLayerId\":\"layer-1\"}," +
            "{\"id\":\"layer-3\",\"name\":\"C\",\"parentLayerId\":\"ghost\"}," +
            "{\"id\":\"layer-4\",\"name\":\"D\",\"parentLayerId\":\"layer-4\"}" +
            "]}],\"overrides\":[],\"hiddenLayers\":[\"layer-1\",\"ghost\"]," +
            "\"shownLayers\":[\"layer-2\",\"ghost\"]}"
        val sanitized = CrownContexts.decode(mapOf(9L to corrupt))
        assertEquals(4, sanitized.sets[0].layers.size)
        val parents = sanitized.sets[0].layers.associate { it.id to it.parentLayerId }
        assertFalse(parents.values.any { it == "ghost" || it == "layer-4" })
        // The cyclic edge is broken deterministically and the remaining chain stays acyclic.
        val chain1 = sanitized.ancestryChain("base", "layer-1")
        val chain2 = sanitized.ancestryChain("base", "layer-2")
        assertTrue(chain1.isEmpty() || chain1.first() != "layer-2")
        assertTrue(chain2.isEmpty() || "layer-1" !in chain2 || chain2.first() == "layer-1")
        assertEquals(listOf("layer-3"), sanitized.ancestryChain("base", "layer-3"))
        assertEquals(listOf("layer-4"), sanitized.ancestryChain("base", "layer-4"))
        assertTrue(sanitized.sets[0].layers.all { layer ->
            val chain = sanitized.ancestryChain("base", layer.id)
            chain.size <= 4 && chain.toSet().size == chain.size
        })
        assertEquals(setOf("layer-1"), sanitized.elementMeta[9L]?.hiddenLayers)
        assertEquals(setOf("layer-2"), sanitized.elementMeta[9L]?.shownLayers)
    }

    @Test
    fun decodePrefersMajoritySanitizedCatalogOverSingleLargerDirtyRow() {
        val clean = CrownContexts().addLayer("base", "A").addLayer("base", "B")
        val dirty = CrownContexts()
            .addLayer("base", "A")
            .addLayer("base", "B")
            .addLayer("base", "C")
            .addLayer("base", "D")
        // Same layer ids/names as clean; cyclic parents sanitize back to the clean catalog.
        val cyclicCatalog = "{\"version\":1,\"sets\":[{\"id\":\"base\",\"name\":\"默认\",\"layers\":[" +
            "{\"id\":\"layer-1\",\"name\":\"A\",\"parentLayerId\":\"layer-2\"}," +
            "{\"id\":\"layer-2\",\"name\":\"B\",\"parentLayerId\":\"layer-1\"}" +
            "]}],\"overrides\":[]}"
        val cleanBound = clean.bind(10L, "base", "", "element_value", CrownOverride("k51", "W"))
        val decoded = CrownContexts.decode(linkedMapOf(
            1L to dirty.encode(1L),
            2L to cyclicCatalog,
            10L to cleanBound.encode(10L)
        ))
        assertEquals(clean.sets, decoded.sets)
        assertEquals(CrownOverride("k51", "W"), decoded.get(10L, "base", "", "element_value"))
        assertNull(decoded.get(1L, "base", "", "element_value"))
    }

    @Test
    fun decodeTieBreaksByLayerCountThenMinimumElementId() {
        val smaller = CrownContexts().addLayer("base", "A")
        val larger = smaller.addLayer("base", "B")
        val byLayerCount = CrownContexts.decode(linkedMapOf(
            5L to smaller.encode(5L),
            9L to larger.encode(9L)
        ))
        assertEquals(larger.sets, byLayerCount.sets)

        val catalogOne = CrownContexts().addLayer("base", "A")
        val catalogTwo = CrownContexts().addLayer("base", "B")
        val byElementId = CrownContexts.decode(linkedMapOf(
            30L to catalogTwo.encode(30L),
            20L to catalogOne.encode(20L)
        ))
        assertEquals(catalogOne.sets, byElementId.sets)
    }

    @Test
    fun encodeRejectsMultiContainerModels() {
        val multi = CrownContexts(sets = listOf(
            CrownSet("base", "默认"),
            CrownSet("extra", "额外")
        ))
        assertNull(multi.primarySet)
        assertEquals("base", CrownContexts().primarySet?.id)
        expectIllegal { multi.encode(1L) }
    }

    @Test
    fun isOtherLayerElementInLayerCoversBaseSiblingDescendantAndInheritedCases() {
        val modelRoot = CrownContexts().addLayer("base", "A")
        val aId = modelRoot.sets[0].layers[0].id
        val modelB = modelRoot.addLayer("base", "B", aId)
        val bId = modelB.sets[0].layers[1].id
        val modelC = modelB.addLayer("base", "C", bId)
        val cId = modelC.sets[0].layers[2].id
        val modelD = modelC.addLayer("base", "D")
        val dId = modelD.sets[0].layers[3].id

        val model = modelD
            .setOwnerLayer(1L, "base", aId)
            .setOwnerLayer(2L, "base", bId)
            .setOwnerLayer(3L, "base", cId)
            .setOwnerLayer(4L, "base", dId)

        // Editing the base layer: every custom-layer-owned control belongs to another layer.
        assertTrue(model.isOtherLayerElementInLayer(1L, "base", ""))
        assertTrue(model.isOtherLayerElementInLayer(2L, "base", ""))
        assertTrue(model.isOtherLayerElementInLayer(3L, "base", ""))
        assertTrue(model.isOtherLayerElementInLayer(4L, "base", ""))

        // Base-owned and unknown elements are never owned by another layer.
        assertFalse(model.isOtherLayerElementInLayer(99L, "base", ""))
        assertFalse(model.isOtherLayerElementInLayer(99L, "base", aId))
        val withBaseOwned = model.setOwnerLayer(5L, "base", "")
        assertFalse(withBaseOwned.isOtherLayerElementInLayer(5L, "base", ""))
        assertFalse(withBaseOwned.isOtherLayerElementInLayer(5L, "base", aId))

        // Editing A: A-owned control is local; descendants inherit it; siblings/unrelated are foreign.
        assertFalse(model.isOtherLayerElementInLayer(1L, "base", aId))
        assertTrue(model.isOtherLayerElementInLayer(4L, "base", aId))
        assertTrue(model.isOtherLayerElementInLayer(2L, "base", dId))
        assertTrue(model.isOtherLayerElementInLayer(3L, "base", dId))

        // Editing B: ancestor A-owned control is inherited (not foreign); descendant C and sibling D are foreign.
        assertFalse(model.isOtherLayerElementInLayer(1L, "base", bId))
        assertFalse(model.isOtherLayerElementInLayer(2L, "base", bId))
        assertTrue(model.isOtherLayerElementInLayer(3L, "base", bId))
        assertTrue(model.isOtherLayerElementInLayer(4L, "base", bId))

        // Editing descendant C: ancestors A and B are inherited; sibling D is foreign.
        assertFalse(model.isOtherLayerElementInLayer(1L, "base", cId))
        assertFalse(model.isOtherLayerElementInLayer(2L, "base", cId))
        assertFalse(model.isOtherLayerElementInLayer(3L, "base", cId))
        assertTrue(model.isOtherLayerElementInLayer(4L, "base", cId))

        // Editing sibling D: every control owned by A/B/C is a foreign layer element.
        assertTrue(model.isOtherLayerElementInLayer(1L, "base", dId))
        assertTrue(model.isOtherLayerElementInLayer(2L, "base", dId))
        assertTrue(model.isOtherLayerElementInLayer(3L, "base", dId))
        assertFalse(model.isOtherLayerElementInLayer(4L, "base", dId))
    }

    @Test
    fun unlockReleasesOnlyExistingToggleLocksDescendantsAndHolds() {
        val stack = CrownLayerStack()
        val holdOwner = Any()

        // Closed layer: unlock is a no-op and never opens it.
        stack.unlock("aim")
        assertTrue(stack.active.isEmpty())

        // Independent physical hold is owned by its holder and survives unlock.
        stack.hold("aim", holdOwner, true)
        stack.unlock("aim")
        assertEquals(listOf("aim"), stack.active)
        stack.hold("aim", holdOwner, false)
        assertTrue(stack.active.isEmpty())

        // Locked layer: unlock clears the lock and duplicate unlock is safe.
        stack.toggle("aim")
        assertEquals(listOf("aim"), stack.active)
        stack.unlock("aim")
        assertTrue(stack.active.isEmpty())
        stack.unlock("aim")
        assertTrue(stack.active.isEmpty())

        // Lock plus independent hold: unlock removes only the lock.
        stack.hold("aim", holdOwner, true)
        stack.toggle("aim")
        stack.unlock("aim")
        assertEquals(listOf("aim"), stack.active)
        stack.hold("aim", holdOwner, false)
        assertTrue(stack.active.isEmpty())

        // Parent unlock closes locked descendants with the existing cascade.
        val modelA = CrownContexts().addLayer("base", "A")
        val aId = modelA.sets[0].layers[0].id
        val modelB = modelA.addLayer("base", "B", aId)
        val bId = modelB.sets[0].layers[1].id
        val modelD = modelB.addLayer("base", "D")
        val dId = modelD.sets[0].layers.single { it.name == "D" }.id
        stack.toggle(dId, modelD.descendantsOf("base", dId))
        stack.toggle(aId, modelD.descendantsOf("base", aId))
        stack.toggle(bId, modelD.descendantsOf("base", bId))
        assertEquals(listOf(dId, aId, bId), stack.active)
        stack.unlock(aId, modelD.descendantsOf("base", aId))
        assertEquals(listOf(dId), stack.active)
        stack.unlock(dId, modelD.descendantsOf("base", dId))
        assertTrue(stack.active.isEmpty())

        // Parent unlock closes a locked descendant even when the parent is not locked.
        stack.toggle(bId, modelD.descendantsOf("base", bId))
        assertEquals(listOf(bId), stack.active)
        stack.unlock(aId, modelD.descendantsOf("base", aId))
        assertTrue(stack.active.isEmpty())
    }

    @Test
    fun layerIdValidationRejectsPipeCharacter() {
        assertTrue(crownIsValidId("layer-1"))
        assertTrue(crownIsValidId("A_1"))
        assertFalse(crownIsValidId("a|b"))
        assertFalse(crownIsValidId("|"))
        assertFalse(crownIsValidId("layer|"))
        assertFalse(crownIsValidId("|layer"))
        assertFalse(crownIsValidId(""))
        assertFalse(crownIsValidId("a/b"))
        assertFalse(crownIsValidId("a b"))
        assertFalse(crownIsValidId("a\nb"))

        // Tags whose sole layerId portion contains '|' cannot round-trip as a single layer reference.
        assertNull(CrownContexts.parseLayerAction("@hold:a|b"))
        assertNull(CrownContexts.parseLayerAction("@toggle:a|b"))
        assertNull(CrownContexts.parseLayerAction("@switch:a|b"))
        listOf("@hold:a|b", "@toggle:a|b", "@switch:a|b").forEach {
            assertFalse(it, CrownContexts.supports(it))
        }
        expectIllegal {
            CrownContexts().bind(1L, "base", "", "element_value", CrownOverride("@hold:a|b", "坏"))
        }
    }
}
