package com.limelight.binding.input.advance_setting.element

/**
 * Pure graph helpers for GroupButton parent/child relationships.
 *
 * All ids are element ids from the group's `value` column ("-1,id1,id2,...").
 * Keeping the traversal logic here makes cycle/duplicate/invalid-id handling
 * testable without Android views or a database.
 */
internal object CrownGroupGraph {

    enum class AddChildResult {
        OK,
        SELF_REFERENCE,
        DUPLICATE,
        INVALID_ID,
        CYCLE
    }

    /**
     * Parses a comma separated child id list, keeping order and dropping the
     * "-1" sentinel and non-numeric entries. Duplicate/invalid ids are handled
     * later by [sanitizeRelationships].
     */
    fun parseChildIds(rawValue: String?): List<Long> {
        if (rawValue.isNullOrEmpty()) return emptyList()
        val ids = ArrayList<Long>()
        for (token in rawValue.split(",")) {
            val trimmed = token.trim()
            if (trimmed.isEmpty() || trimmed == "-1") continue
            val id = trimmed.toLongOrNull() ?: continue
            ids.add(id)
        }
        return ids
    }

    /**
     * Returns true when [targetId] is reachable from [fromId] following the
     * directed parent -> child edges in [adjacency].
     */
    fun isReachable(adjacency: Map<Long, List<Long>>, fromId: Long, targetId: Long): Boolean {
        if (fromId == targetId) return true
        val visited = HashSet<Long>()
        val stack = ArrayDeque<Long>()
        stack.addLast(fromId)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (current == targetId) return true
            if (!visited.add(current)) continue
            val children = adjacency[current] ?: continue
            for (child in children) {
                if (!visited.contains(child)) stack.addLast(child)
            }
        }
        return false
    }

    /**
     * Validates adding `parentId -> childId` to the existing live graph.
     */
    fun validateAddChild(
        adjacency: Map<Long, List<Long>>,
        parentId: Long,
        childId: Long,
        validIds: Set<Long>
    ): AddChildResult {
        if (parentId == childId) return AddChildResult.SELF_REFERENCE
        if (parentId !in validIds || childId !in validIds) return AddChildResult.INVALID_ID
        if (adjacency[parentId].orEmpty().contains(childId)) return AddChildResult.DUPLICATE
        if (isReachable(adjacency, childId, parentId)) return AddChildResult.CYCLE
        return AddChildResult.OK
    }

    /**
     * Sanitizes every group relationship as a whole:
     *  - ignores ids not present in [validIds] and self references,
     *  - removes duplicates while preserving order,
     *  - drops any edge that would close a cycle.
     *
     * Parents are processed in ascending id order so the outcome is stable
     * regardless of element load order, and every accepted edge is checked
     * against all previously accepted edges via [isReachable].
     */
    fun sanitizeRelationships(
        rawRelations: Map<Long, List<Long>>,
        validIds: Set<Long>
    ): Map<Long, List<Long>> {
        val accepted = LinkedHashMap<Long, MutableList<Long>>()
        for (parentId in rawRelations.keys.sorted()) {
            accepted[parentId] = ArrayList()
        }
        for (parentId in rawRelations.keys.sorted()) {
            val target = accepted.getValue(parentId)
            for (childId in rawRelations[parentId].orEmpty()) {
                if (childId == parentId) continue
                if (childId !in validIds) continue
                if (target.contains(childId)) continue
                if (isReachable(accepted, childId, parentId)) continue
                target.add(childId)
            }
        }
        val result = LinkedHashMap<Long, List<Long>>()
        for ((parentId, children) in accepted) {
            result[parentId] = children.toList()
        }
        return result
    }

    /**
     * Computes which direct children of [deletedGroupId] should be restored to
     * visible state when that group is deleted: any direct child (excluding a
     * malformed self-reference) that is no longer covered by any surviving hidden
     * group's child set.
     */
    fun childrenToRestoreOnGroupDelete(
        deletedGroupId: Long,
        directChildIds: Collection<Long>,
        remainingHiddenGroupChildSets: Collection<Collection<Long>>
    ): Set<Long> {
        if (directChildIds.isEmpty()) return emptySet()
        val stillHidden = HashSet<Long>()
        for (childSet in remainingHiddenGroupChildSets) {
            stillHidden.addAll(childSet)
        }
        val restored = LinkedHashSet<Long>()
        for (childId in directChildIds) {
            if (childId == deletedGroupId) continue
            if (childId !in stillHidden) {
                restored.add(childId)
            }
        }
        return restored
    }
}
