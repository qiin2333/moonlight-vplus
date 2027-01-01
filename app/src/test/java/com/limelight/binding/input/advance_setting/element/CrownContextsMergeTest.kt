package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownContextsMergeTest {
    @Test
    fun mergeReturnsNullWhenNeitherSideHasLayers() {
        assertNull(mergeCrownContextRows(emptyMap(), emptyMap()))
        assertNull(mergeCrownContextRows(mapOf(1L to null), mapOf(2L to null)))
        assertNull(mergeCrownContextRows(mapOf(1L to "{bad"), mapOf(2L to "{}")))
        val base = CrownContexts().encode(1L)
        assertNull(mergeCrownContextRows(mapOf(1L to base), mapOf(2L to base)))
        val baseBound = CrownContexts().bind(
            1L, "base", "", "element_value", CrownOverride("k51", "W")
        )
        assertNull(mergeCrownContextRows(
            mapOf(1L to baseBound.encode(1L)),
            mapOf(2L to baseBound.encode(2L))
        ))
    }

    @Test
    fun emptyTargetMergesLayeredImportCatalog() {
        val model = CrownContexts()
            .addLayer("base", "瞄准")
            .addLayer("base", "连发")
            .bind(10L, "base", "layer-1", "element_value", CrownOverride("k51", "W"))
            .setOwnerLayer(11L, "base", "layer-1")
            .bind(12L, "base", "", "element_value", CrownOverride("@hold:layer-2|k48", "连发"))
        val imported = mapOf(
            10L to model.encode(10L),
            11L to model.encode(11L),
            12L to model.encode(12L),
            13L to model.encode(13L)
        )

        val result = mergeCrownContextRows(mapOf(20L to null), imported)
        assertTrue(result != null)
        val merged = result!!
        assertEquals(setOf(20L, 10L, 11L, 12L, 13L), merged.encodedByElementId.keys)
        assertEquals(
            mapOf("layer-1" to "layer-1", "layer-2" to "layer-2"),
            merged.remappedLayerIds
        )
        val decoded = CrownContexts.decode(merged.encodedByElementId)
        assertEquals(model.sets, decoded.sets)
        assertEquals("k51", decoded.get(10L, "base", "layer-1", "element_value")?.tag)
        assertEquals("layer-1", decoded.ownerLayer(11L))
        assertEquals(
            "@hold:layer-2|k48",
            decoded.get(12L, "base", "", "element_value")?.tag
        )
        assertEquals("", decoded.ownerLayer(20L))
    }

    @Test
    fun layeredTargetCatalogSurvivesManyImportRowsWithoutLayers() {
        val existing = CrownContexts()
            .addLayer("base", "瞄准")
            .bind(1L, "base", "layer-1", "element_value", CrownOverride("k87", "F"))
            .setHiddenInLayer(2L, "base", "layer-1", true)
        val existingRows = mapOf(
            1L to existing.encode(1L),
            2L to existing.encode(2L)
        )
        val baseOnly = CrownContexts().encode(99L)
        val importedRows = (10L..30L).associateWith { baseOnly }

        val result = mergeCrownContextRows(existingRows, importedRows)
        assertTrue(result != null)
        val merged = result!!
        assertTrue(merged.remappedLayerIds.isEmpty())
        assertEquals(23, merged.encodedByElementId.size)
        val decoded = CrownContexts.decode(merged.encodedByElementId)
        assertEquals(existing.sets, decoded.sets)
        assertEquals("k87", decoded.get(1L, "base", "layer-1", "element_value")?.tag)
        assertTrue(decoded.isHiddenInLayer(2L, "layer-1"))
        assertEquals(1, decoded.sets.single().layers.size)
        assertEquals("瞄准", decoded.sets.single().layers.single().name)
    }

    @Test
    fun mergeRemapsConflictsHierarchyTagsAndMeta() {
        val existing = CrownContexts()
            .addLayer("base", "瞄准")
            .addLayer("base", "载具")
            .bind(1L, "base", "layer-1", "element_value", CrownOverride("k87", "F"))
            .bind(1L, "base", "layer-2", "element_value", CrownOverride("@toggle:layer-2|k48", "载具"))
            .setOwnerLayer(2L, "base", "layer-2")
            .setHiddenInLayer(3L, "base", "layer-1", true)
        val existingRows = mapOf(
            1L to existing.encode(1L),
            2L to existing.encode(2L),
            3L to existing.encode(3L)
        )
        // Deliberately list child before parent to exercise topological ordering.
        val importedSet = CrownSet(
            "base",
            "默认",
            listOf(
                CrownLayer("aim", "载具", "layer-2"),
                CrownLayer("layer-2", "辅助", "layer-1"),
                CrownLayer("layer-1", "瞄准")
            )
        )
        val imported = CrownContexts(
            sets = listOf(importedSet),
            elementMeta = mapOf(
                12L to CrownElementLayerMeta(
                    ownerLayer = "layer-1",
                    hiddenLayers = setOf("layer-2"),
                    shownLayers = setOf("aim")
                )
            )
        )
            .bind(10L, "base", "layer-1", "element_value", CrownOverride("k51", "W"))
            .bind(10L, "base", "layer-2", "element_up_value", CrownOverride("k52", "X"))
            .bind(10L, "base", "aim", "element_down_value", CrownOverride("k53", "C"))
            .bind(11L, "base", "", "element_left_value", CrownOverride("@hold:layer-1|k48", "根"))
            .bind(11L, "base", "", "element_right_value", CrownOverride("@toggle:layer-2|k49", "子"))
            .bind(11L, "base", "", "element_middle_value", CrownOverride("@switch:aim|k50", "孙"))
            .bind(11L, "base", "", "element_value", CrownOverride("@switch:|k51", "基础"))
        val importedRows = mapOf(
            10L to imported.encode(10L),
            11L to imported.encode(11L),
            12L to imported.encode(12L)
        )

        val result = mergeCrownContextRows(existingRows, importedRows)
        assertTrue(result != null)
        val merged = result!!
        assertEquals(
            mapOf("layer-1" to "layer-3", "layer-2" to "layer-4", "aim" to "aim"),
            merged.remappedLayerIds
        )

        val decoded = CrownContexts.decode(merged.encodedByElementId)
        val layers = decoded.sets.single().layers
        assertEquals(5, layers.size)
        val parents = layers.associate { it.id to it.parentLayerId }
        assertEquals("", parents["layer-1"])
        assertEquals("", parents["layer-2"])
        assertEquals("", parents["layer-3"])
        assertEquals("layer-3", parents["layer-4"])
        assertEquals("layer-4", parents["aim"])
        val names = layers.associate { it.id to it.name }
        assertEquals("瞄准", names["layer-1"])
        assertEquals("载具", names["layer-2"])
        assertEquals("瞄准 2", names["layer-3"])
        assertEquals("辅助", names["layer-4"])
        assertEquals("载具 2", names["aim"])
        assertEquals(
            listOf("layer-3", "layer-4", "aim"),
            decoded.ancestryChain("base", "aim")
        )

        // Existing element overrides and meta stay unchanged.
        assertEquals("k87", decoded.get(1L, "base", "layer-1", "element_value")?.tag)
        assertEquals(
            "@toggle:layer-2|k48",
            decoded.get(1L, "base", "layer-2", "element_value")?.tag
        )
        assertEquals("layer-2", decoded.ownerLayer(2L))
        assertTrue(decoded.isHiddenInLayer(3L, "layer-1"))

        // Imported overrides/meta are remapped to the merged layer ids.
        assertEquals("k51", decoded.get(10L, "base", "layer-3", "element_value")?.tag)
        assertEquals("k52", decoded.get(10L, "base", "layer-4", "element_up_value")?.tag)
        assertEquals("k53", decoded.get(10L, "base", "aim", "element_down_value")?.tag)
        assertEquals(
            "@hold:layer-3|k48",
            decoded.get(11L, "base", "", "element_left_value")?.tag
        )
        assertEquals(
            "@toggle:layer-4|k49",
            decoded.get(11L, "base", "", "element_right_value")?.tag
        )
        assertEquals(
            "@switch:aim|k50",
            decoded.get(11L, "base", "", "element_middle_value")?.tag
        )
        assertEquals(
            "@switch:|k51",
            decoded.get(11L, "base", "", "element_value")?.tag
        )
        assertEquals("layer-3", decoded.ownerLayer(12L))
        assertTrue(decoded.isHiddenInLayer(12L, "layer-4"))
        assertFalse(decoded.isHiddenInLayer(12L, "aim"))
        assertEquals(setOf("aim"), decoded.elementMeta[12L]?.shownLayers)
    }

    @Test
    fun mergeRejectsLayersBeyondMaxInsteadOfTruncating() {
        fun existingWith(count: Int): CrownContexts {
            var existing = CrownContexts()
            for (index in 1..count) existing = existing.addLayer("base", "已有$index")
            return existing
        }
        val importedSet = CrownSet(
            "base",
            "默认",
            listOf(
                CrownLayer("layer-1", "导入1"),
                CrownLayer("layer-2", "导入2", "layer-1"),
                CrownLayer("layer-3", "导入3", "layer-2"),
                CrownLayer("layer-4", "导入4")
            )
        )
        val imported = CrownContexts(sets = listOf(importedSet))
        assertThrows(IllegalArgumentException::class.java) {
            mergeCrownContextRows(
                mapOf(1L to existingWith(10).encode(1L)),
                mapOf(20L to imported.encode(20L))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            mergeCrownContextRows(
                mapOf(1L to existingWith(CrownContexts.MAX_LAYERS).encode(1L)),
                mapOf(20L to imported.encode(20L))
            )
        }
    }

    @Test
    fun mergeAcceptsCatalogExactlyAtMaxAndSkipsDanglingReferences() {
        var existing = CrownContexts()
        for (index in 1..8) existing = existing.addLayer("base", "已有$index")
        existing = existing.bind(
            1L, "base", "layer-8", "element_value", CrownOverride("k87", "F")
        )
        val importedSet = CrownSet(
            "base",
            "默认",
            listOf(
                CrownLayer("layer-1", "导入1"),
                CrownLayer("layer-2", "导入2", "layer-1"),
                CrownLayer("layer-3", "导入3", "layer-2"),
                CrownLayer("layer-4", "导入4")
            )
        )
        val imported = CrownContexts(
            sets = listOf(importedSet),
            elementMeta = mapOf(
                20L to CrownElementLayerMeta(
                    ownerLayer = "layer-3",
                    hiddenLayers = setOf("layer-1", "layer-4"),
                    shownLayers = setOf("layer-3")
                )
            )
        )
            .bind(20L, "base", "layer-1", "element_value", CrownOverride("k51", "W"))
            .bind(20L, "base", "layer-2", "element_up_value", CrownOverride("k52", "X"))
            .bind(20L, "base", "layer-3", "element_down_value", CrownOverride("k53", "C"))
            .bind(20L, "base", "layer-4", "element_left_value", CrownOverride("k54", "V"))
            .bind(
                20L, "base", "", "element_middle_value",
                CrownOverride("@switch:layer-4|k48", "孙")
            )
            .bind(21L, "base", "", "element_value", CrownOverride("k51", "W"))
            .let { contexts ->
                val danglingKey = crownKeyOf("base", "", "element_right_value")
                val dangling = CrownOverride("@hold:layer-99|k48", "坏")
                contexts.copy(
                    overrides = contexts.overrides + (
                        20L to (contexts.overrides[20L].orEmpty() + (danglingKey to dangling))
                    )
                )
            }

        val result = mergeCrownContextRows(
            mapOf(1L to existing.encode(1L)),
            mapOf(20L to imported.encode(20L), 21L to imported.encode(21L))
        )
        assertTrue(result != null)
        val merged = result!!
        assertEquals(
            mapOf(
                "layer-1" to "layer-9",
                "layer-2" to "layer-10",
                "layer-3" to "layer-11",
                "layer-4" to "layer-12"
            ),
            merged.remappedLayerIds
        )
        val decoded = CrownContexts.decode(merged.encodedByElementId)
        val layers = decoded.sets.single().layers
        assertEquals(CrownContexts.MAX_LAYERS, layers.size)
        assertEquals(
            (1..8).map { "已有$it" } + listOf("导入1", "导入2", "导入3", "导入4"),
            layers.map { it.name }
        )
        val parents = layers.associate { it.id to it.parentLayerId }
        assertEquals("", parents["layer-9"])
        assertEquals("layer-9", parents["layer-10"])
        assertEquals("layer-10", parents["layer-11"])
        assertEquals("", parents["layer-12"])
        assertEquals("k87", decoded.get(1L, "base", "layer-8", "element_value")?.tag)

        assertEquals("k51", decoded.get(20L, "base", "layer-9", "element_value")?.tag)
        assertEquals("k52", decoded.get(20L, "base", "layer-10", "element_up_value")?.tag)
        assertEquals("k53", decoded.get(20L, "base", "layer-11", "element_down_value")?.tag)
        assertEquals("k54", decoded.get(20L, "base", "layer-12", "element_left_value")?.tag)
        assertEquals(
            "@switch:layer-12|k48",
            decoded.get(20L, "base", "", "element_middle_value")?.tag
        )
        assertNull(decoded.get(20L, "base", "", "element_right_value"))
        assertEquals("layer-11", decoded.ownerLayer(20L))
        assertTrue(decoded.isHiddenInLayer(20L, "layer-9"))
        assertTrue(decoded.isHiddenInLayer(20L, "layer-12"))
        assertFalse(decoded.isHiddenInLayer(20L, "layer-11"))
        assertEquals(setOf("layer-11"), decoded.elementMeta[20L]?.shownLayers)
        assertEquals("k51", decoded.get(21L, "base", "", "element_value")?.tag)
    }

    @Test
    fun mergedLayerNameConflictRespectsMaxLength() {
        val maxName = "1234567890123456"
        val existingSet = CrownSet(
            "base",
            "默认",
            listOf(CrownLayer("layer-1", maxName))
        )
        val existing = CrownContexts(sets = listOf(existingSet))
        val importedSet = CrownSet(
            "base",
            "默认",
            listOf(CrownLayer("aim", maxName))
        )
        val imported = CrownContexts(sets = listOf(importedSet))

        val result = mergeCrownContextRows(
            mapOf(1L to existing.encode(1L)),
            mapOf(2L to imported.encode(2L))
        )
        assertTrue(result != null)
        val decoded = CrownContexts.decode(result!!.encodedByElementId)
        val merged = decoded.sets.single().layers.first { it.id == "aim" }
        assertEquals("12345678901234 2", merged.name)
        assertEquals(CrownContexts.MAX_NAME_LENGTH, merged.name.length)
    }

    @Test
    fun mergeLayerNameSuffixAdvancesPastExistingNames() {
        val existingSet = CrownSet(
            "base",
            "默认",
            listOf(
                CrownLayer("layer-1", "瞄准"),
                CrownLayer("layer-2", "瞄准 2")
            )
        )
        val existing = CrownContexts(sets = listOf(existingSet))
        val importedSet = CrownSet(
            "base",
            "默认",
            listOf(CrownLayer("aim", "瞄准"))
        )
        val imported = CrownContexts(sets = listOf(importedSet))

        val result = mergeCrownContextRows(
            mapOf(1L to existing.encode(1L)),
            mapOf(2L to imported.encode(2L))
        )
        assertTrue(result != null)
        val decoded = CrownContexts.decode(result!!.encodedByElementId)
        val merged = decoded.sets.single().layers.first { it.id == "aim" }
        assertEquals("瞄准 3", merged.name)
    }

    @Test
    fun remapLayerActionTagRewritesOnlyMappedLayerTargets() {
        val mapping = mapOf("layer-1" to "layer-9")
        assertNull(remapLayerActionTag(null, mapping))
        assertEquals("@hold:layer-9", remapLayerActionTag("@hold:layer-1", mapping))
        assertEquals("@toggle:layer-9|k48", remapLayerActionTag("@toggle:layer-1|k48", mapping))
        assertEquals("@switch:layer-9|k51", remapLayerActionTag("@switch:layer-1|k51", mapping))
        assertEquals("@hold:layer-9|m3", remapLayerActionTag("@hold:layer-1|m3", mapping))
        assertEquals("@switch:|k48", remapLayerActionTag("@switch:|k48", mapping))
        assertEquals("@switch:", remapLayerActionTag("@switch:", mapping))
        assertEquals("@hold:layer-2", remapLayerActionTag("@hold:layer-2", mapping))
        assertEquals("@hold:layer-1|k48", remapLayerActionTag("@hold:layer-1|k48", emptyMap()))
        assertEquals("k51", remapLayerActionTag("k51", mapping))
        assertEquals("CMAC:[]", remapLayerActionTag("CMAC:[]", mapping))
        assertEquals("@hold:layer-1|bad tag", remapLayerActionTag("@hold:layer-1|bad tag", mapping))
        assertEquals("@hold:layer-9", remapLayerActionTag("@hold:layer-1", mapOf("layer-1" to "layer-9")))
    }
}
