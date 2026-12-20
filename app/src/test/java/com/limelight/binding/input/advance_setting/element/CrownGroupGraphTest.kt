package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownGroupGraphTest {

    @Test
    fun parseChildIdsDropsSentinelBlankAndInvalidTokens() {
        assertEquals(
            listOf(10L, 20L, 30L),
            CrownGroupGraph.parseChildIds("-1, 10, ,abc,-1,20,30")
        )
        assertTrue(CrownGroupGraph.parseChildIds(null).isEmpty())
        assertTrue(CrownGroupGraph.parseChildIds("").isEmpty())
        assertTrue(CrownGroupGraph.parseChildIds("-1").isEmpty())
    }

    @Test
    fun validateAddRejectsSelfDuplicateInvalidAndCycle() {
        val adjacency = mapOf(
            1L to listOf(2L),
            2L to listOf(3L)
        )
        val validIds = setOf(1L, 2L, 3L, 4L)

        assertEquals(
            CrownGroupGraph.AddChildResult.SELF_REFERENCE,
            CrownGroupGraph.validateAddChild(adjacency, 1L, 1L, validIds)
        )
        assertEquals(
            CrownGroupGraph.AddChildResult.DUPLICATE,
            CrownGroupGraph.validateAddChild(adjacency, 1L, 2L, validIds)
        )
        assertEquals(
            CrownGroupGraph.AddChildResult.INVALID_ID,
            CrownGroupGraph.validateAddChild(adjacency, 1L, 404L, validIds)
        )
        assertEquals(
            CrownGroupGraph.AddChildResult.INVALID_ID,
            CrownGroupGraph.validateAddChild(adjacency, 404L, 1L, validIds)
        )
        assertEquals(
            CrownGroupGraph.AddChildResult.CYCLE,
            CrownGroupGraph.validateAddChild(adjacency, 3L, 1L, validIds)
        )
        assertEquals(
            CrownGroupGraph.AddChildResult.OK,
            CrownGroupGraph.validateAddChild(adjacency, 3L, 4L, validIds)
        )
        // A grandchild is already reachable through another path; a direct edge is not a cycle.
        assertEquals(
            CrownGroupGraph.AddChildResult.OK,
            CrownGroupGraph.validateAddChild(adjacency, 1L, 3L, validIds)
        )
    }

    @Test
    fun validateAddRejectsDirectAndIndirectCycles() {
        val directCycle = mapOf(2L to listOf(1L))
        assertEquals(
            CrownGroupGraph.AddChildResult.CYCLE,
            CrownGroupGraph.validateAddChild(directCycle, 1L, 2L, setOf(1L, 2L))
        )

        val indirectCycle = mapOf(
            2L to listOf(4L),
            4L to listOf(3L)
        )
        assertEquals(
            CrownGroupGraph.AddChildResult.CYCLE,
            CrownGroupGraph.validateAddChild(indirectCycle, 3L, 2L, setOf(1L, 2L, 3L, 4L))
        )
        assertTrue(CrownGroupGraph.isReachable(indirectCycle, 2L, 3L))
        assertFalse(CrownGroupGraph.isReachable(indirectCycle, 3L, 2L))
    }

    @Test
    fun sanitizeRelationshipsKeepsNormalNestingAndRemovesInvalidAndDuplicates() {
        val raw = mapOf(
            1L to listOf(1L, 2L, 2L, 99L, 404L, 3L),
            2L to listOf(4L),
            3L to listOf(4L),
            4L to emptyList()
        )
        val sanitized = CrownGroupGraph.sanitizeRelationships(raw, setOf(1L, 2L, 3L, 4L, 99L))
        // 99 is an ordinary control. Only groups have their own adjacency entries.
        assertEquals(listOf(2L, 99L, 3L), sanitized[1L])
        assertEquals(listOf(4L), sanitized[2L])
        assertEquals(listOf(4L), sanitized[3L])
        assertEquals(emptyList<Long>(), sanitized[4L])
    }

    @Test
    fun sanitizeRelationshipsBreaksDirectAndIndirectLoopsDeterministically() {
        val mutual = mapOf(
            2L to listOf(1L),
            1L to listOf(2L)
        )
        val sanitizedMutual = CrownGroupGraph.sanitizeRelationships(mutual, setOf(1L, 2L))
        assertEquals(listOf(2L), sanitizedMutual[1L])
        assertEquals(emptyList<Long>(), sanitizedMutual[2L])
        assertFalse(hasCycle(sanitizedMutual))

        val cycle = mapOf(
            1L to listOf(2L),
            2L to listOf(3L),
            3L to listOf(1L, 4L),
            4L to listOf(2L)
        )
        val sanitizedCycle = CrownGroupGraph.sanitizeRelationships(cycle, setOf(1L, 2L, 3L, 4L))
        assertEquals(listOf(2L), sanitizedCycle[1L])
        assertEquals(listOf(3L), sanitizedCycle[2L])
        assertEquals(listOf(4L), sanitizedCycle[3L])
        assertEquals(emptyList<Long>(), sanitizedCycle[4L])
        assertFalse(hasCycle(sanitizedCycle))

        // Reloading already sanitized relations is a no-op.
        assertEquals(sanitizedCycle, CrownGroupGraph.sanitizeRelationships(sanitizedCycle, setOf(1L, 2L, 3L, 4L)))
    }

    private fun hasCycle(adjacency: Map<Long, List<Long>>): Boolean {
        for (start in adjacency.keys) {
            for (child in adjacency[start].orEmpty()) {
                if (CrownGroupGraph.isReachable(adjacency, child, start)) return true
            }
        }
        return false
    }

    @Test
    fun childrenToRestoreOnGroupDelete_restoresExclusiveChildrenAndKeepsSharedHidden() {
        val restored = CrownGroupGraph.childrenToRestoreOnGroupDelete(
            deletedGroupId = 100L,
            directChildIds = listOf(1L, 2L, 3L),
            remainingHiddenGroupChildSets = listOf(listOf(2L, 9L))
        )
        assertEquals(setOf(1L, 3L), restored)
    }

    @Test
    fun childrenToRestoreOnGroupDelete_ignoresSelfReferenceAndHandlesEmpty() {
        val restored = CrownGroupGraph.childrenToRestoreOnGroupDelete(
            deletedGroupId = 100L,
            directChildIds = listOf(100L, 5L),
            remainingHiddenGroupChildSets = emptyList()
        )
        assertEquals(setOf(5L), restored)
        assertEquals(
            emptySet<Long>(),
            CrownGroupGraph.childrenToRestoreOnGroupDelete(100L, emptyList(), listOf(listOf(1L)))
        )
    }

    @Test
    fun childrenToRestoreOnGroupDelete_undoRestoresSymmetricHiddenState() {
        val groupAChildren = listOf(1L, 2L)
        val groupBChildren = listOf(2L, 3L)

        // Before delete: both A and B are hidden -> {1, 2, 3} hidden
        val hiddenBeforeDelete = (groupAChildren + groupBChildren).toSet()
        assertEquals(setOf(1L, 2L, 3L), hiddenBeforeDelete)

        // Delete A only: child 1 is restored, child 2 stays hidden because of B
        val restoredOnDelete = CrownGroupGraph.childrenToRestoreOnGroupDelete(
            deletedGroupId = 10L,
            directChildIds = groupAChildren,
            remainingHiddenGroupChildSets = listOf(groupBChildren)
        )
        assertEquals(setOf(1L), restoredOnDelete)
        val hiddenAfterDelete = hiddenBeforeDelete - restoredOnDelete
        assertEquals(setOf(2L, 3L), hiddenAfterDelete)

        // Undo restores group A in hidden state -> {1, 2, 3} hidden again
        val hiddenAfterUndo = (groupAChildren + groupBChildren).toSet()
        assertEquals(hiddenBeforeDelete, hiddenAfterUndo)
    }
}
