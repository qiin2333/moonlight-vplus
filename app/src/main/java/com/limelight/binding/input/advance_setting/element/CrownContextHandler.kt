package com.limelight.binding.input.advance_setting.element

private const val CONTEXT_DISABLED_TAG = "null"
private const val CONTEXT_ACTION_HOLD = "@hold:"
private const val CONTEXT_ACTION_TOGGLE = "@toggle:"
private const val CONTEXT_ACTION_SWITCH = "@switch:"

private const val ROUTE_NONE = 0
private const val ROUTE_DISABLED = 1
private const val ROUTE_NORMAL = 2
private const val ROUTE_HOLD = 3
private const val ROUTE_TOGGLE = 4
private const val ROUTE_SWITCH = 5

/**
 * Returns a handler for one logical control slot.
 *
 * With no action-set override the wrapper forwards directly to the original
 * router handler. On DOWN it resolves the effective override, captures the
 * concrete route for this press, and uses that same capture for UP/cleanup.
 */
internal fun ElementController.contextHandler(
    element: Element,
    slot: String,
    original: String?
): ElementController.SendEventHandler = CrownContextSlotHandler(this, element, slot, original)

/**
 * Resolve a caption from the same binding used for automatic icon selection.
 * Never reads the database or parses persisted JSON.
 */
internal fun ElementController.contextOverrideLabel(override: CrownOverride): String {
    val tag = override.tag
    val label = override.label
    if (tag == CONTEXT_DISABLED_TAG) return label.ifBlank { "禁用" }
    val trimmed = label.trim()
    if (trimmed.isNotEmpty() && trimmed != tag) return trimmed
    val action = CrownContexts.parseLayerAction(tag)
    if (action != null) {
        val layerName = when {
            action.layerId.isEmpty() -> "基础层"
            else -> currentLayerName(action.layerId) ?: when (action.prefix) {
                CONTEXT_ACTION_HOLD -> "按住层"
                CONTEXT_ACTION_TOGGLE -> "锁定层"
                CONTEXT_ACTION_SWITCH -> "切换层"
                else -> action.layerId
            }
        }
        val keyTag = action.keyTag
        return if (keyTag != null) "$layerName + ${contextKeyName(keyTag)}" else layerName
    }
    return when {
        tag.startsWith(CONTEXT_ACTION_HOLD) -> {
            val id = tag.substring(CONTEXT_ACTION_HOLD.length)
            currentLayerName(id) ?: "按住层"
        }
        tag.startsWith(CONTEXT_ACTION_TOGGLE) -> {
            val id = tag.substring(CONTEXT_ACTION_TOGGLE.length)
            currentLayerName(id) ?: "锁定层"
        }
        else -> tag
    }
}

private fun ElementController.currentLayerName(layerId: String): String? {
    val model = contexts.model
    val current = model.sets.firstOrNull { it.id == contexts.setId }
    return current?.layers?.firstOrNull { it.id == layerId }?.name
        ?: model.sets.asSequence().flatMap { it.layers.asSequence() }
            .firstOrNull { it.id == layerId }?.name
}

private class CrownContextSlotHandler(
    private val controller: ElementController,
    private val element: Element,
    private val slot: String,
    private val original: String?
) : ElementController.SendEventHandler {

    private var originalLoaded = false
    private var originalHandler: ElementController.SendEventHandler? = null

    private var overrideLoaded = false
    private var lastOverrideTag: String? = null
    private var lastOverrideHandler: ElementController.SendEventHandler? = null

    private var activeKind = ROUTE_NONE
    private var activeEpoch = 0L
    private var activeTarget: ElementController.SendEventHandler? = null
    private var activeId: String? = null

    override fun sendEvent(down: Boolean) {
        if (!down) {
            releaseCaptured(cleanup = false, switchRelease = false)
            return
        }
        pressCaptured()
    }

    override fun sendDigitalSwitchEvent(down: Boolean, cleanup: Boolean) {
        if (down) {
            if (!cleanup) pressCaptured()
            return
        }
        releaseCaptured(cleanup, switchRelease = true)
    }

    override fun sendEvent(analog1: Int, analog2: Int) {
        val override = resolvedOverride()
        if (override == null) {
            originalTarget()?.sendEvent(analog1, analog2)
            return
        }
        val tag = override.tag
        if (tag == CONTEXT_DISABLED_TAG || CrownContexts.parseLayerAction(tag) != null) {
            return
        }
        overrideTarget(tag)?.sendEvent(analog1, analog2)
    }

    private fun resolvedOverride(): CrownOverride? {
        val session = controller.contexts
        val model = session.model
        if (model.overrides.isEmpty()) return null
        val elementId = element.elementId ?: return null
        val elementOverrides = model.overrides[elementId]
        if (elementOverrides == null || elementOverrides.isEmpty()) return null
        return session.resolve(element, slot)
    }

    private fun originalTarget(): ElementController.SendEventHandler? {
        if (!originalLoaded) {
            originalLoaded = true
            originalHandler = controller.getSendEventHandler(original)
        }
        return originalHandler
    }

    private fun overrideTarget(tag: String): ElementController.SendEventHandler? {
        if (overrideLoaded && lastOverrideTag == tag) return lastOverrideHandler
        overrideLoaded = true
        lastOverrideTag = tag
        val handler = controller.getSendEventHandler(tag)
        lastOverrideHandler = handler
        return handler
    }

    private fun capture(
        kind: Int,
        epoch: Long,
        target: ElementController.SendEventHandler?,
        id: String?
    ) {
        activeKind = kind
        activeEpoch = epoch
        activeTarget = target
        activeId = id
    }

    private fun clearCapture() {
        activeKind = ROUTE_NONE
        activeEpoch = 0L
        activeTarget = null
        activeId = null
    }

    private fun clearCaptureIfEpochChanged(epoch: Long) {
        if (controller.contextEpoch != epoch) clearCapture()
    }

    private fun layerExists(id: String): Boolean {
        val session = controller.contexts
        return session.model.sets.firstOrNull { it.id == session.setId }
            ?.layers?.any { it.id == id } == true
    }

    private fun pressCaptured() {
        val epoch = controller.contextEpoch
        if (activeKind != ROUTE_NONE) {
            if (activeEpoch == epoch) return
            clearCapture()
        }
        val override = resolvedOverride()
        val effectiveTag = override?.tag ?: original
        val layerAction = effectiveTag?.let { CrownContexts.parseLayerAction(it) }
        if (override == null && layerAction == null) {
            val target = originalTarget()
            capture(ROUTE_NORMAL, epoch, target, null)
            target?.sendEvent(true)
            clearCaptureIfEpochChanged(epoch)
            return
        }
        val tag = effectiveTag ?: return
        when {
            tag == CONTEXT_DISABLED_TAG -> {
                capture(ROUTE_DISABLED, epoch, null, null)
            }
            layerAction != null -> {
                when (layerAction.prefix) {
                    CONTEXT_ACTION_HOLD -> {
                        val id = layerAction.layerId
                        if (id.isEmpty() || !layerExists(id)) {
                            capture(ROUTE_DISABLED, epoch, null, null)
                        } else {
                            capture(ROUTE_HOLD, epoch, null, id)
                            controller.preserveElementPressDuringCancel(element) {
                                controller.contexts.hold(id, this, true)
                            }
                            if (activeKind == ROUTE_HOLD && activeEpoch == epoch &&
                                controller.contextEpoch == epoch) {
                                val target = layerAction.keyTag?.let { overrideTarget(it) }
                                activeTarget = target
                                target?.sendEvent(true)
                                clearCaptureIfEpochChanged(epoch)
                            }
                        }
                    }
                    CONTEXT_ACTION_TOGGLE -> {
                        val id = layerAction.layerId
                        if (id.isEmpty() || !layerExists(id)) {
                            capture(ROUTE_DISABLED, epoch, null, null)
                        } else {
                            capture(ROUTE_TOGGLE, epoch, null, id)
                            controller.preserveElementPressDuringCancel(element) {
                                controller.contexts.toggle(id)
                            }
                            if (activeKind == ROUTE_TOGGLE && activeEpoch == epoch &&
                                controller.contextEpoch == epoch) {
                                val target = layerAction.keyTag?.let { overrideTarget(it) }
                                activeTarget = target
                                target?.sendEvent(true)
                                clearCaptureIfEpochChanged(epoch)
                            }
                        }
                    }
                    CONTEXT_ACTION_SWITCH -> {
                        val id = layerAction.layerId
                        if (id.isNotEmpty() && !layerExists(id)) {
                            capture(ROUTE_DISABLED, epoch, null, null)
                        } else {
                            controller.preserveElementPressDuringCancel(element) {
                                controller.contexts.switchLayerExclusive(id)
                            }
                            val newEpoch = controller.contextEpoch
                            val target = layerAction.keyTag?.let { overrideTarget(it) }
                            capture(ROUTE_SWITCH, newEpoch, target, id)
                            target?.sendEvent(true)
                            clearCaptureIfEpochChanged(newEpoch)
                        }
                    }
                    else -> {
                        capture(ROUTE_DISABLED, epoch, null, null)
                    }
                }
            }
            tag.startsWith(CONTEXT_ACTION_HOLD) -> {
                val id = tag.substring(CONTEXT_ACTION_HOLD.length)
                if (id.isEmpty() || !layerExists(id)) {
                    capture(ROUTE_DISABLED, epoch, null, null)
                } else {
                    capture(ROUTE_HOLD, epoch, null, id)
                    controller.preserveElementPressDuringCancel(element) {
                        controller.contexts.hold(id, this, true)
                    }
                    clearCaptureIfEpochChanged(epoch)
                }
            }
            tag.startsWith(CONTEXT_ACTION_TOGGLE) -> {
                val id = tag.substring(CONTEXT_ACTION_TOGGLE.length)
                if (id.isEmpty() || !layerExists(id)) {
                    capture(ROUTE_DISABLED, epoch, null, null)
                } else {
                    capture(ROUTE_TOGGLE, epoch, null, id)
                    controller.preserveElementPressDuringCancel(element) {
                        controller.contexts.toggle(id)
                    }
                    clearCaptureIfEpochChanged(epoch)
                }
            }
            else -> {
                val target = overrideTarget(tag)
                capture(ROUTE_NORMAL, epoch, target, null)
                target?.sendEvent(true)
                clearCaptureIfEpochChanged(epoch)
            }
        }
    }

    private fun releaseCaptured(cleanup: Boolean, switchRelease: Boolean) {
        val kind = activeKind
        if (kind == ROUTE_NONE) return
        val epoch = activeEpoch
        val target = activeTarget
        val id = activeId
        clearCapture()
        // A global cleanup already released inputs/macros and cleared layers.
        if (epoch != controller.contextEpoch) return
        when (kind) {
            ROUTE_NORMAL -> {
                if (target != null) {
                    if (switchRelease) target.sendDigitalSwitchEvent(false, cleanup)
                    else target.sendEvent(false)
                }
            }
            ROUTE_HOLD -> {
                if (target != null) releaseTarget(target, cleanup, switchRelease)
                if (id != null) controller.contexts.hold(id, this, false)
            }
            ROUTE_TOGGLE -> {
                if (target != null) releaseTarget(target, cleanup, switchRelease)
                // Both a second tap and a local CANCEL clear the switch latch.
                // Global cleanup already returned above on the epoch change.
                if (switchRelease && id != null) controller.contexts.toggle(id)
            }
            ROUTE_SWITCH -> {
                if (target != null) releaseTarget(target, cleanup, switchRelease)
            }
            else -> Unit
        }
    }

    private fun releaseTarget(
        target: ElementController.SendEventHandler,
        cleanup: Boolean,
        switchRelease: Boolean
    ) {
        if (switchRelease) target.sendDigitalSwitchEvent(false, cleanup)
        else target.sendEvent(false)
    }
}
