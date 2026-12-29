package com.limelight.nvstream

/** A local IME and the V+ keyboard can share one remote editing cycle. */
class ImeAvoidanceSession {
    private var latest: RemoteTextContext? = null
    private var receivedAt = 0L
    private var virtualVisible = false
    var visible = false
        private set
    var userControlled = false
        private set
    var target: RemoteTextContext? = null
        private set
    val handoffTarget: RemoteTextContext?
        get() = latest.takeIf { visible && !virtualVisible && !userControlled }

    fun offer(context: RemoteTextContext, now: Long) {
        latest = context
        receivedAt = now
        // Keep the IME fixed while typing. An open dock follows new fields, not every revision.
        if (virtualVisible && !userControlled && target?.activationId != context.activationId) {
            target = context
        }
    }

    fun updateVisibility(imeVisible: Boolean, now: Long, virtualVisible: Boolean = false) {
        if (virtualVisible && !this.virtualVisible && visible && !userControlled) {
            target = latest
        }
        this.virtualVisible = virtualVisible
        val isVisible = imeVisible || virtualVisible
        if (visible == isVisible) return
        visible = isVisible
        userControlled = false
        if (!isVisible || now - receivedAt !in 0..MAX_PENDING_AGE_MS) {
            latest = null
        }
        target = latest
    }

    fun takeControl() {
        if (visible) userControlled = true
    }

    fun invalidateTarget() {
        latest = null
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
