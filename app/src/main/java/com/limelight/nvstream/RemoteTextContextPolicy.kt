package com.limelight.nvstream

/** Pure validation and viewport policy for host-reported text focus. */
object RemoteTextContextPolicy {
    fun isTrustedActivation(context: RemoteTextContext): Boolean {
        if (!context.hasFlag(RemoteTextContext.FLAG_INPUT_MATCHED)) return false

        return when (context.source) {
            RemoteTextContext.SOURCE_INPUT_PANE ->
                context.cause == RemoteTextContext.CAUSE_REMOTE_TOUCH &&
                    context.hasFlag(RemoteTextContext.FLAG_PANE_VISIBLE) &&
                    context.hasFlag(RemoteTextContext.FLAG_AUTO_SHOW)
            RemoteTextContext.SOURCE_UIA ->
                (context.cause == RemoteTextContext.CAUSE_REMOTE_TOUCH ||
                    context.cause == RemoteTextContext.CAUSE_REMOTE_MOUSE) &&
                    context.hasFlag(RemoteTextContext.FLAG_ACTIVE) &&
                    context.hasFlag(RemoteTextContext.FLAG_EDITABLE) &&
                    context.hasFlag(RemoteTextContext.FLAG_ELEMENT_RECT) &&
                    isValidRect(
                        context.elementLeft,
                        context.elementTop,
                        context.elementRight,
                        context.elementBottom,
                    )
            else -> false
        }
    }

    fun isNewerRevision(candidate: Long, previous: Long): Boolean {
        val delta = (candidate - previous) and 0xffff_ffffL
        return delta in 1..0x7fff_ffffL
    }

    fun isTrustedDeactivation(context: RemoteTextContext, activeActivationId: Long): Boolean {
        if (activeActivationId == 0L || context.activationId != activeActivationId) return false
        if (!context.hasFlag(RemoteTextContext.FLAG_INPUT_MATCHED)) return false
        if (context.source != RemoteTextContext.SOURCE_UIA) return false
        if (context.cause != RemoteTextContext.CAUSE_REMOTE_TOUCH &&
            context.cause != RemoteTextContext.CAUSE_REMOTE_MOUSE
        ) return false

        return !context.hasFlag(RemoteTextContext.FLAG_ACTIVE) ||
            !context.hasFlag(RemoteTextContext.FLAG_EDITABLE)
    }

    data class Focus(val x: Int, val y: Int)

    fun focus(context: RemoteTextContext): Focus? {
        if (context.captureWidth <= 0 || context.captureHeight <= 0) return null
        val validCaret = context.hasFlag(RemoteTextContext.FLAG_CARET_RECT) &&
            isValidRect(context.caretLeft, context.caretTop, context.caretRight, context.caretBottom) &&
            context.caretLeft >= 0 && context.caretTop >= 0 &&
            context.caretRight <= context.captureWidth && context.caretBottom <= context.captureHeight &&
            context.hasFlag(RemoteTextContext.FLAG_ELEMENT_RECT) &&
            context.caretLeft >= context.elementLeft && context.caretTop >= context.elementTop &&
            context.caretRight <= context.elementRight && context.caretBottom <= context.elementBottom
        if (validCaret) {
            return Focus(context.caretLeft + (context.caretRight - context.caretLeft) / 2, context.caretBottom)
        }
        // Document bounds may cover the whole page; never pan to its bottom.
        if (context.hasFlag(RemoteTextContext.FLAG_INPUT_MATCHED) &&
            context.hasFlag(RemoteTextContext.FLAG_ANCHOR_POINT) &&
            context.anchorX in 0 until context.captureWidth &&
            context.anchorY in 0 until context.captureHeight
        ) {
            return Focus(context.anchorX, context.anchorY)
        }
        return null
    }

    fun focusY(context: RemoteTextContext): Int? = focus(context)?.y

    private fun isValidRect(left: Int, top: Int, right: Int, bottom: Int): Boolean =
        left < right && top < bottom

    fun viewportOffset(focusInWindow: Float, visibleBottom: Float, margin: Float): Float =
        minOf(0f, visibleBottom - margin - focusInWindow)

    /** A floating dock only obstructs its own part of the stream. All coordinates are on screen. */
    fun virtualKeyboardOffset(
        focusX: Float, focusY: Float, windowTop: Float, margin: Float,
        left: Int, top: Int, right: Int, bottom: Int,
        imeOffset: Float = 0f,
    ): Float {
        // During handoff the IME can lift an otherwise unobstructed caret into the dock.
        val adjustedY = focusY + imeOffset
        if (right <= left || bottom <= top || focusX < left || focusX >= right ||
            adjustedY >= bottom + margin || top <= windowTop + margin
        ) {
            return imeOffset
        }
        // Keep the caret on screen when the user drags the keyboard near the top.
        val target = maxOf(windowTop + margin, top - margin)
        return imeOffset + minOf(0f, target - adjustedY)
    }

    fun imeVisibleBottom(rootTop: Float, rootHeight: Int, imeBottomInset: Int): Float? {
        if (rootHeight <= 0 || imeBottomInset <= 0) return null
        return rootTop + (rootHeight - imeBottomInset.coerceAtMost(rootHeight))
    }

    fun legacyVisibleBottom(
        rootTop: Float,
        rootHeight: Int,
        frameBottom: Int,
        minimumOcclusionFraction: Float = 0.15f,
    ): Float? {
        if (rootHeight <= 0) return null
        val rootBottom = rootTop + rootHeight
        val occlusion = rootBottom - frameBottom
        return frameBottom.toFloat().takeIf {
            occlusion > rootHeight * minimumOcclusionFraction
        }
    }
}
