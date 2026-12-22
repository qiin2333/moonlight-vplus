package com.limelight

import android.view.View
import kotlin.math.roundToInt

class NotificationOverlayManager(
    private val indicator: View,
    private val content: View,
    private val label: View,
) {
    private var poor = false
    private var hidden = false
    private var warningShown = false
    private val lampPadding = content.paddingStart
    private val expandedPadding = (8 * indicator.resources.displayMetrics.density).roundToInt()
    private val collapse = Runnable { setExpanded(false) }

    private fun setExpanded(expanded: Boolean) {
        val horizontal = if (expanded) expandedPadding else lampPadding
        content.setPaddingRelative(horizontal, content.paddingTop, horizontal, content.paddingBottom)
        label.visibility = if (expanded) View.VISIBLE else View.GONE
    }

    fun show() {
        if (poor) return
        poor = true
        if (hidden) return
        indicator.visibility = View.VISIBLE
        if (!warningShown) {
            warningShown = true
            setExpanded(true)
            indicator.postDelayed(collapse, 5_000L)
        } else {
            setExpanded(false)
        }
    }

    fun onConnectionRecovered() {
        poor = false
        indicator.removeCallbacks(collapse)
        setExpanded(false)
        indicator.visibility = View.GONE
    }

    fun reset() {
        warningShown = false
        onConnectionRecovered()
    }

    fun setHiding(value: Boolean) {
        if (hidden == value) return
        hidden = value
        indicator.removeCallbacks(collapse)
        setExpanded(false)
        indicator.visibility = if (poor && !hidden) View.VISIBLE else View.GONE
    }
}
