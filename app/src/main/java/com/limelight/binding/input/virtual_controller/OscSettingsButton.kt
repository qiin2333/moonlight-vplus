package com.limelight.binding.input.virtual_controller

import android.animation.ObjectAnimator
import android.content.Context
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatImageButton
import com.limelight.R

/** Keep the hit target and user opacity independent of the icon animation. */
internal class OscSettingsButton(context: Context) : AppCompatImageButton(context) {
    private companion object {
        const val NORMAL_ALPHA = 180
        const val FADED_ALPHA = 42
        const val FADE_DELAY_MS = 3000L
        const val FADE_DURATION_MS = 350L
    }

    private var alwaysVisible = false
    private var editing = false
    private var touching = false
    private var fade: ObjectAnimator? = null
    private val fadeLater = Runnable { fadeForPlay() }

    init {
        isFocusable = false
        contentDescription = context.getString(R.string.osc_quick_menu)
        background = null
        scaleType = ScaleType.FIT_CENTER
    }

    fun configure(style: String, size: Int, scale: Float) {
        alwaysVisible = style == "gear"
        val bar = style == "bar"
        setImageResource(if (bar) R.drawable.osc_settings_bar else R.drawable.osc_settings_gear)
        val iconSize = (resources.displayMetrics.density * scale * (if (bar) 30 else 21)).toInt()
        val inset = maxOf(size / 6, (size - iconSize) / 2)
        setPadding(inset, inset, inset, inset)
        reveal()
    }

    fun setEditing(enabled: Boolean) {
        editing = enabled
        reveal()
    }

    fun reveal() {
        stopFade()
        imageAlpha = if (editing || touching) 255 else NORMAL_ALPHA
        if (!editing && !touching && !alwaysVisible && visibility == VISIBLE) {
            postDelayed(fadeLater, FADE_DELAY_MS)
        }
    }

    fun fadeForPlay() {
        if (editing || touching || alwaysVisible || visibility != VISIBLE || fade != null) return
        removeCallbacks(fadeLater)
        fade = ObjectAnimator.ofInt(this, "imageAlpha", imageAlpha, FADED_ALPHA).apply {
            duration = FADE_DURATION_MS
            start()
        }
    }

    private fun stopFade() {
        removeCallbacks(fadeLater)
        fade?.cancel()
        fade = null
    }

    fun suspendEffects() {
        touching = false
        stopFade()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                reveal()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                reveal()
            }
        }
        return super.dispatchTouchEvent(event)
    }
}
