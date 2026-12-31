package com.limelight.ui

import android.content.Context
import android.database.ContentObserver
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import com.limelight.R
import com.limelight.utils.UiHelper
import kotlin.math.min

/** The assembly follows downloaded bytes. Only the inspection result unlocks the outro. */
class UpdateWorkshopView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val scene = WorkshopScene(
        BitmapFactory.decodeResource(resources, R.drawable.vivi_workshop), UiHelper.accentColor(context)
    )
    private val clip = Path()
    private val bounds = RectF()
    private val timeline = WorkshopTimeline()
    private var playing = false
    private var lastTime = 0L
    private var startedAt = 0L

    private val motionObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (isAttachedToWindow) refresh()
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            // On O+, the settings observer can fire before ValueAnimator updates its cached scale.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ExpressiveMotion.enabled(context)) {
                refresh(motion = false)
                return
            }
            val now = SystemClock.uptimeMillis()
            timeline.advance((now - lastTime).coerceAtMost(100))
            lastTime = now
            invalidate()
            if (timeline.finished) {
                playing = false
            } else {
                // Skip missed frames; never run a burst of catch-up callbacks.
                postDelayed(this, timeline.nextDelay(now - startedAt))
            }
        }
    }

    fun download(percent: Int?, active: Boolean) {
        timeline.download(percent, active)
        refresh()
    }

    fun inspected(animate: Boolean) {
        timeline.inspect(animate)
        refresh()
    }

    private fun refresh(motion: Boolean = ExpressiveMotion.enabled(context)) {
        if (!motion) timeline.snap()
        val visible = isAttachedToWindow && isShown && windowVisibility == VISIBLE && hasWindowFocus()
        val run = visible && motion && timeline.active && !timeline.finished
        if (run != playing) {
            playing = run
            if (run) {
                lastTime = SystemClock.uptimeMillis()
                startedAt = lastTime
                postDelayed(tick, timeline.nextDelay(0))
            } else {
                removeCallbacks(tick)
            }
        }
        if (visible && !playing) invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, motionObserver
        )
        refresh()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        refresh()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        refresh()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) refresh()
    }

    override fun onDetachedFromWindow() {
        context.contentResolver.unregisterContentObserver(motionObserver)
        removeCallbacks(tick)
        playing = false
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val cap = resources.getDimensionPixelSize(R.dimen.update_workshop_height)
        setMeasuredDimension(width, resolveSize(min(width * 3 / 5, cap), heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val scale = min(w / 500f, h / 300f)
        bounds.set((w - 500 * scale) / 2, 0f, (w + 500 * scale) / 2, 300 * scale)
        clip.rewind()
        val radius = resources.getDimension(R.dimen.corner_radius_medium)
        clip.addRoundRect(bounds, radius, radius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.clipPath(clip)
        canvas.translate(bounds.left, 0f)
        canvas.scale(bounds.width() / 500, bounds.width() / 500)
        scene.draw(canvas, timeline.assembly, timeline.elapsed, timeline.outro)
        canvas.restore()
    }
}
