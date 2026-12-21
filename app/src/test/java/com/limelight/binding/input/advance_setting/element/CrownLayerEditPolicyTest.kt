package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownLayerEditPolicyTest {
    @Test fun inheritedItemCapabilitiesAreLockedToLayerOverridesAndHide() {
        val inherited = setOf("base_a", "base_b")
        val policy = CrownLayerEditPolicy<String> { it in inherited }

        assertTrue(policy.isInherited("base_a"))
        assertFalse(policy.canEditGeometry("base_a"))
        assertFalse(policy.canEditAppearance("base_a"))
        assertFalse(policy.canDuplicate("base_a"))
        assertTrue(policy.usesLayerBindingOverride("base_a"))
        assertEquals(CrownLayerEditPolicy.DeleteAction.HIDE_IN_LAYER, policy.deleteAction("base_a"))
    }

    @Test fun ownedItemCapabilitiesAllowFullEditingAndDelete() {
        val inherited = setOf("base_a")
        val policy = CrownLayerEditPolicy<String> { it in inherited }

        assertFalse(policy.isInherited("layer_x"))
        assertTrue(policy.canEditGeometry("layer_x"))
        assertTrue(policy.canEditAppearance("layer_x"))
        assertTrue(policy.canDuplicate("layer_x"))
        assertFalse(policy.usesLayerBindingOverride("layer_x"))
        assertEquals(CrownLayerEditPolicy.DeleteAction.DELETE, policy.deleteAction("layer_x"))
    }

    @Test fun filterGeometryAndAppearanceEditablePreserveOrder() {
        val inherited = setOf("b1", "b2")
        val policy = CrownLayerEditPolicy<String> { it in inherited }
        val items = listOf("l1", "b1", "l2", "b2", "l3")

        assertEquals(listOf("l1", "l2", "l3"), policy.filterGeometryEditable(items))
        assertEquals(listOf("l1", "l2", "l3"), policy.filterAppearanceEditable(items))
        assertEquals(emptyList<String>(), policy.filterGeometryEditable(listOf("b1", "b2")))
        assertEquals(emptyList<String>(), policy.filterAppearanceEditable(emptyList()))
    }

    @Test fun partitionForDeleteMixedPreservesOrderInBothBuckets() {
        val inherited = setOf("b1", "b2", "b3")
        val policy = CrownLayerEditPolicy<String> { it in inherited }
        val items = listOf("l1", "b1", "l2", "b2", "b3", "l3")

        val partition = policy.partitionForDelete(items)
        assertEquals(listOf("b1", "b2", "b3"), partition.toHide)
        assertEquals(listOf("l1", "l2", "l3"), partition.toDelete)
    }

    @Test fun partitionForDeleteHandlesAllInheritedAllOwnedAndEmpty() {
        val inherited = setOf("b1", "b2")
        val policy = CrownLayerEditPolicy<String> { it in inherited }

        val allInherited = policy.partitionForDelete(listOf("b2", "b1"))
        assertEquals(listOf("b2", "b1"), allInherited.toHide)
        assertEquals(emptyList<String>(), allInherited.toDelete)

        val allOwned = policy.partitionForDelete(listOf("l2", "l1"))
        assertEquals(emptyList<String>(), allOwned.toHide)
        assertEquals(listOf("l2", "l1"), allOwned.toDelete)

        val empty = policy.partitionForDelete(emptyList())
        assertEquals(emptyList<String>(), empty.toHide)
        assertEquals(emptyList<String>(), empty.toDelete)
    }

    @Test fun dynamicPredicateReflectsLayerSwitch() {
        var editingChildLayer = false
        val baseIds = setOf(1L, 2L)
        val policy = CrownLayerEditPolicy<Long> { editingChildLayer && it in baseIds }

        assertTrue(policy.canEditGeometry(1L))
        assertTrue(policy.canEditAppearance(1L))
        assertTrue(policy.canDuplicate(1L))
        assertFalse(policy.usesLayerBindingOverride(1L))
        assertEquals(CrownLayerEditPolicy.DeleteAction.DELETE, policy.deleteAction(1L))

        editingChildLayer = true

        assertFalse(policy.canEditGeometry(1L))
        assertFalse(policy.canEditAppearance(1L))
        assertFalse(policy.canDuplicate(1L))
        assertTrue(policy.usesLayerBindingOverride(1L))
        assertEquals(CrownLayerEditPolicy.DeleteAction.HIDE_IN_LAYER, policy.deleteAction(1L))
        assertTrue(policy.canEditGeometry(3L))
        assertEquals(CrownLayerEditPolicy.DeleteAction.DELETE, policy.deleteAction(3L))
    }

    @Test fun deleteActionRoutesInheritedFirstThenOtherLayerThenDelete() {
        val inherited = setOf("inherited")
        val otherLayer = setOf("inherited", "other", "foreign")
        val policy = CrownLayerEditPolicy<String>(
            isInheritedElement = { it in inherited },
            isOwnedByOtherLayer = { it in otherLayer }
        )

        // Inherited wins even when the item is also reported as owned by another layer.
        assertEquals(CrownLayerEditPolicy.DeleteAction.HIDE_IN_LAYER, policy.deleteAction("inherited"))
        assertEquals(CrownLayerEditPolicy.DeleteAction.SKIP_OTHER_LAYER, policy.deleteAction("other"))
        assertEquals(CrownLayerEditPolicy.DeleteAction.SKIP_OTHER_LAYER, policy.deleteAction("foreign"))
        assertEquals(CrownLayerEditPolicy.DeleteAction.DELETE, policy.deleteAction("owned"))

        // Non-delete capabilities remain governed solely by inherited state.
        assertTrue(policy.canEditGeometry("other"))
        assertTrue(policy.canEditAppearance("other"))
        assertTrue(policy.canDuplicate("other"))
        assertFalse(policy.usesLayerBindingOverride("other"))
    }

    @Test fun partitionForDeleteDistributesThreeStatesPreservingOrder() {
        val inherited = setOf("i1", "i2")
        val otherLayer = setOf("s1", "s2", "i1")
        val policy = CrownLayerEditPolicy<String>(
            isInheritedElement = { it in inherited },
            isOwnedByOtherLayer = { it in otherLayer }
        )
        val items = listOf("d1", "i1", "s1", "d2", "s2", "i2", "d3")

        val partition = policy.partitionForDelete(items)
        assertEquals(listOf("i1", "i2"), partition.toHide)
        assertEquals(listOf("d1", "d2", "d3"), partition.toDelete)
        assertEquals(listOf("s1", "s2"), partition.skipped)

        val empty = policy.partitionForDelete(emptyList())
        assertEquals(emptyList<String>(), empty.toHide)
        assertEquals(emptyList<String>(), empty.toDelete)
        assertEquals(emptyList<String>(), empty.skipped)

        val allSkipped = policy.partitionForDelete(listOf("s2", "s1"))
        assertEquals(emptyList<String>(), allSkipped.toHide)
        assertEquals(emptyList<String>(), allSkipped.toDelete)
        assertEquals(listOf("s2", "s1"), allSkipped.skipped)
    }

    @Test fun singleArgumentDefaultOtherLayerPredicateTreatsEverythingAsOwned() {
        val inherited = setOf("b1")
        val policy = CrownLayerEditPolicy<String> { it in inherited }

        assertEquals(CrownLayerEditPolicy.DeleteAction.DELETE, policy.deleteAction("l1"))
        assertEquals(CrownLayerEditPolicy.DeleteAction.HIDE_IN_LAYER, policy.deleteAction("b1"))
        val partition = policy.partitionForDelete(listOf("l1", "b1"))
        assertEquals(listOf("b1"), partition.toHide)
        assertEquals(listOf("l1"), partition.toDelete)
        assertTrue(partition.skipped.isEmpty())
    }
}
