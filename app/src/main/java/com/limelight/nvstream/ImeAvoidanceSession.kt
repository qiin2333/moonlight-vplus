package com.limelight.nvstream

/** A local IME and the V+ keyboard can share one remote editing cycle. */
class ImeAvoidanceSession {
    private var pending: RemoteTextContext? = null
    private var receivedAt = 0L
    private var virtualVisible = false
    var visible = false
        private set
    var userControlled = false
        private set
    var target: RemoteTextContext? = null
        private set

    fun offer(context: RemoteTextContext, now: Long) {
        if (visible) {
            // A manually opened dock can predate the first click in a remote field.
            // Keep the anchor stable across revisions and respect an explicit pan.
            if (virtualVisible && !userControlled && target?.activationId != context.activationId) {
                target = context
            }
            return
        }
        pending = context
        receivedAt = now
    }

    fun updateVisibility(imeVisible: Boolean, now: Long, virtualVisible: Boolean = false) {
        this.virtualVisible = virtualVisible
        val isVisible = imeVisible || virtualVisible
        if (visible == isVisible) return
        visible = isVisible
        userControlled = false
        target = if (isVisible && now - receivedAt in 0..MAX_PENDING_AGE_MS) pending else null
        pending = null
    }

    fun takeControl() {
        if (visible) userControlled = true
    }

    fun invalidateTarget() {
        pending = null
        target = null
    }

    fun reset() {
        invalidateTarget()
        visible = false
        virtualVisible = false
        userControlled = false
    }

    companion object {
        const val MAX_PENDING_AGE_MS = 5000L
    }
}
