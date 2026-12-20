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
        assertTrue(hiddenAim.resolveVisibility(1L, "base", listOf(aim, vehicle)))
        assertFalse(hiddenAim.resolveVisibility(1L, "base", listOf(vehicle, aim)))

        val hiddenBoth = hiddenAim.setHiddenInLayer(1L, "base", vehicle, true)
        assertFalse(hiddenBoth.resolveVisibility(1L, "base", listOf(aim, vehicle)))
        assertFalse(hiddenBoth.resolveVisibility(1L, "base", listOf(vehicle, aim)))
        val unhidden = hiddenBoth.setHiddenInLayer(1L, "base", aim, false)
        assertFalse(unhidden.isHiddenInLayer(1L, aim))
        assertTrue(unhidden.resolveVisibility(1L, "base", listOf(aim)))
        assertTrue(unhidden.resolveVisibility(1L, "base", listOf(vehicle, aim)))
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
}
