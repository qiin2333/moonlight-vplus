package com.limelight.binding.input.advance_setting

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewTreeObserver
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.view.isVisible
import com.limelight.Game
import com.limelight.R
import com.limelight.ui.CursorView

/** A local Crown cursor, independent of the host cursor shape and visibility protocol. */
class CrownPointerView(context: Context, attrs: AttributeSet) :
    AppCompatImageView(context, attrs), ViewTreeObserver.OnPreDrawListener {

    private var game: Game? = null
    private var cursorOverlay: CursorView? = null
    private val motion = CrownPointerMotion()
    private val point = FloatArray(2)
    private var enabledForProfile = false
    private var editing = false

    internal fun configure(game: Game, enabled: Boolean) {
        this.game = game
        cursorOverlay = game.findViewById(R.id.cursorOverlay)
        enabledForProfile = enabled
        updateVisibility()
    }

    internal fun setEditing(editing: Boolean) {
        this.editing = editing
        updateVisibility()
    }

    private fun updateVisibility() {
        isVisible = !editing && enabledForProfile
        if (isAttachedToWindow) {
            viewTreeObserver.removeOnPreDrawListener(this)
            if (isVisible) viewTreeObserver.addOnPreDrawListener(this)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateVisibility()
    }

    override fun onDetachedFromWindow() {
        cursorOverlay?.setCrownPointerVisible(false)
        viewTreeObserver.removeOnPreDrawListener(this)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            cursorOverlay?.setCrownPointerVisible(false)
        }
    }

    private fun activeGame(): Game? = game?.takeIf {
        enabledForProfile && !editing && isShown && it.connected &&
            it.activeStreamView === it.streamView && it.streamView.width > 1 && it.streamView.height > 1
    }

    override fun onPreDraw(): Boolean {
        val stream = activeGame()?.streamView
        cursorOverlay?.setCrownPointerVisible(stream != null)
        alpha = if (stream == null) 0f else 1f
        if (stream != null) {
            point[0] = motion.pixelX(stream.width).toFloat()
            point[1] = motion.pixelY(stream.height).toFloat()
            // The Crown layer fills the stream parent. Include letterboxing, pan and zoom.
            stream.matrix.mapPoints(point)
            val left = stream.left + point[0] - width * (6f / 24f)
            val top = stream.top + point[1] - height * (3f / 24f)
            if (x != left) x = left
            if (y != top) y = top
        }
        return true
    }

    internal fun swipe(dx: Float, dy: Float): Boolean {
        val active = activeGame() ?: return false
        motion.move(dx, dy)
        sendPosition(active)
        return true
    }

    internal fun syncBeforeClick() {
        activeGame()?.let { sendPosition(it) }
    }

    private fun sendPosition(active: Game) {
        val stream = active.streamView
        active.conn?.sendMousePosition(
            motion.pixelX(stream.width).toShort(), motion.pixelY(stream.height).toShort(),
            stream.width.toShort(), stream.height.toShort()
        )
        invalidate()
    }
}
