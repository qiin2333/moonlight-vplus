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

    @Test fun inheritedLockHintMatchesContract() {
        assertEquals("基础层继承按键请在基础层修改位置与外观", CrownLayerEditPolicy.INHERITED_LOCK_HINT)
    }
}
