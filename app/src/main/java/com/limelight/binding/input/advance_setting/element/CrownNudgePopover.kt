package com.limelight.binding.input.advance_setting.element

import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.limelight.R
import kotlin.math.roundToInt

/**
 * Toggleable full-screen free-drag move mode for a single control or the
 * current multi-selection, with a slim top HUD pill for status, speed and exit.
 */
internal class CrownNudgePopover(
    private val overlayRoot: FrameLayout,
    private val elementController: ElementController,
    private val createTextChip: (String, () -> Unit) -> TextView,
    private val onDismissPopovers: () -> Unit,
    private val onRefresh: () -> Unit,
    private val onStepCommitted: () -> Unit
) {
    private val context = overlayRoot.context

    private var built = false
    private lateinit var touchPad: View
    private lateinit var hudPill: LinearLayout
    private lateinit var statusLabel: TextView
    private lateinit var speedChip: TextView

    private var currentScale = CrownNudgeMath.SCALES[0]
    private var targetElement: Element? = null
    private var multiMode = false
    private var multiTargetIds: Set<Long> = emptySet()

    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var lastX = 0f
    private var lastY = 0f
    private var accX = 0f
    private var accY = 0f
    private var sessionActive = false
    private var sessionToken: Any? = null
    private var sessionMoved = false
    private var tapCandidate = false

    val isVisible: Boolean
        get() = built && touchPad.visibility == View.VISIBLE

    val isMultiMode: Boolean
        get() = multiMode && isVisible

    fun build() {
        if (built) return
        built = true

        touchPad = object : View(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean = handleTouchEvent(event)

            override fun performClick(): Boolean {
                super.performClick()
                return true
            }

            override fun onDetachedFromWindow() {
                finishActiveSession(notify = false)
                activePointerId = MotionEvent.INVALID_POINTER_ID
                tapCandidate = false
                super.onDetachedFromWindow()
            }
        }.apply {
            visibility = View.GONE
            isClickable = true
        }
        overlayRoot.addView(touchPad, 0, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        statusLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(color(R.color.crown_text_primary))
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        hudPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            elevation = dp(8).toFloat()
            visibility = View.GONE
            isClickable = true
            setPadding(dp(10), dp(4), dp(6), dp(4))
        }
        hudPill.addView(statusLabel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) })

        speedChip = createTextChip("1x") {
            toggleScale()
        }.apply {
            gravity = Gravity.CENTER
        }
        hudPill.addView(speedChip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(4) })

        val closeChip = createTextChip(context.getString(R.string.crown_move_done)) {
            onDismissPopovers()
            onRefresh()
        }.apply {
            gravity = Gravity.CENTER
        }
        hudPill.addView(closeChip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        updateScaleUi()
        overlayRoot.addView(hudPill, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ))
    }

    fun showForElement(element: Element, topSafe: Int) {
        if (!built) return
        finishActiveSession(notify = false)
        activePointerId = MotionEvent.INVALID_POINTER_ID
        tapCandidate = false
        accX = 0f
        accY = 0f
        targetElement = element
        multiMode = false
        multiTargetIds = emptySet()
        syncStatus()
        showHud(topSafe)
    }

    fun showForMultiSelect(topSafe: Int) {
        if (!built) return
        finishActiveSession(notify = false)
        activePointerId = MotionEvent.INVALID_POINTER_ID
        tapCandidate = false
        accX = 0f
        accY = 0f
        targetElement = null
        multiMode = true
        multiTargetIds = currentMultiSelectionIds()
        syncStatus()
        showHud(topSafe)
    }

    private fun showHud(topSafe: Int) {
        val lp = hudPill.layoutParams as FrameLayout.LayoutParams
        lp.topMargin = topSafe
        hudPill.layoutParams = lp
        hudPill.visibility = View.VISIBLE
        touchPad.visibility = View.VISIBLE
    }

    fun syncStatus() {
        if (!built) return
        if (multiMode) {
            statusLabel.text = context.getString(R.string.crown_move_active_prefix) + " · " +
                context.getString(
                    R.string.crown_nudge_selected_count,
                    elementController.getMultiSelectionCount()
                )
        } else {
            val element = targetElement
            statusLabel.text = if (element == null) {
                ""
            } else {
                context.getString(R.string.crown_move_active_prefix) +
                    " · X: ${element.getElementCentralX()}  Y: ${element.getElementCentralY()}"
            }
        }
    }

    fun matchesSelection(selected: Element?, multi: Boolean): Boolean {
        if (!built) return false
        if (multiMode) {
            if (!multi) return false
            return currentMultiSelectionIds() == multiTargetIds
        }
        return !multi && selected != null && selected === targetElement &&
            elementController.elements.contains(selected)
    }

    fun hide() {
        if (!built) return
        activePointerId = MotionEvent.INVALID_POINTER_ID
        tapCandidate = false
        accX = 0f
        accY = 0f
        touchPad.visibility = View.GONE
        hudPill.visibility = View.GONE
        targetElement = null
        multiMode = false
        multiTargetIds = emptySet()
        finishActiveSession(notify = false)
        currentScale = CrownNudgeMath.SCALES[0]
        updateScaleUi()
    }

    private fun handleTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (activePointerId == MotionEvent.INVALID_POINTER_ID) {
                    activePointerId = event.getPointerId(0)
                    lastX = event.x
                    lastY = event.y
                    accX = 0f
                    accY = 0f
                    tapCandidate = true
                    startSession()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                tapCandidate = false
                val idx = event.findPointerIndex(activePointerId)
                if (idx >= 0 && sessionActive) {
                    val x = event.getX(idx)
                    val y = event.getY(idx)
                    val rawDx = x - lastX
                    val rawDy = y - lastY
                    lastX = x
                    lastY = y
                    val (stepX, remX) = CrownNudgeMath.consumeDelta(accX, rawDx, currentScale)
                    val (stepY, remY) = CrownNudgeMath.consumeDelta(accY, rawDy, currentScale)
                    accX = remX
                    accY = remY
                    if (stepX != 0 || stepY != 0) {
                        if (performStep(stepX, stepY, recordHistory = false)) {
                            sessionMoved = true
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                if (idx >= 0 && event.getPointerId(idx) == activePointerId) {
                    tapCandidate = false
                    endHold()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val click = tapCandidate
                tapCandidate = false
                endHold()
                if (click) touchPad.performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                tapCandidate = false
                endHold()
                return true
            }
        }
        return true
    }

    private fun startSession() {
        if (sessionActive) finishActiveSession(notify = false)
        sessionToken = elementController.beginNudgeSession()
        sessionMoved = false
        sessionActive = true
    }

    private fun endHold() {
        activePointerId = MotionEvent.INVALID_POINTER_ID
        if (!sessionActive) return
        finishActiveSession(notify = true)
    }

    private fun finishActiveSession(notify: Boolean) {
        if (!sessionActive) return
        sessionActive = false
        val token = sessionToken
        val moved = sessionMoved
        sessionToken = null
        sessionMoved = false
        elementController.endNudgeSession(token, moved)
        if (built) syncStatus()
        if (notify) onStepCommitted()
    }

    private fun performStep(dx: Int, dy: Int, recordHistory: Boolean): Boolean {
        val moved = if (multiMode) {
            elementController.nudgeMultiSelection(dx, dy, recordHistory)
        } else {
            val element = targetElement ?: return false
            elementController.nudgeElement(element, dx, dy, recordHistory)
        }
        if (moved && !multiMode) syncStatus()
        return moved
    }

    private fun toggleScale() {
        currentScale = if (currentScale == CrownNudgeMath.SCALES[0]) {
            CrownNudgeMath.SCALES[1]
        } else {
            CrownNudgeMath.SCALES[0]
        }
        updateScaleUi()
    }

    private fun updateScaleUi() {
        if (!::speedChip.isInitialized) return
        val half = currentScale != CrownNudgeMath.SCALES[0]
        speedChip.text = if (half) "0.5x" else "1x"
        speedChip.setBackgroundResource(
            if (half) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
        )
    }

    private fun currentMultiSelectionIds(): Set<Long> =
        elementController.elements
            .filter { elementController.isInMultiSelection(it) }
            .mapNotNull { it.elementId }
            .toSet()

    private fun color(resId: Int): Int = ContextCompat.getColor(context, resId)

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()
}
