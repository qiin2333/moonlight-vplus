package com.limelight.utils

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppSliderViewRenderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    // The inactive track is intentionally translucent (15% light / 18% dark).
    // A tint changes its hue, not necessarily the source drawable's alpha.
    private fun isTrackPixel(pixel: Int): Boolean = Color.alpha(pixel) >= 8

    @Test fun preferenceTrackFollowsThumbWithDefaultAndAsymmetricPadding() {
        instrumentation.runOnMainSync {
            val context = themed("SettingsThemeCompat")
            verifyGeometry(inflate(context, "pref_seekbar_dialog", "pref_seekbar"), dp(context, 240), null)
            for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                val bar = inflate(context, "pref_seekbar_dialog", "pref_seekbar").apply {
                    layoutDirection = direction
                    setPadding(dp(context, 13), dp(context, 5), dp(context, 27), dp(context, 9))
                }
                verifyGeometry(bar, dp(context, 240), dp(context, 56))
            }
            val bar = inflate(context, "pref_seekbar_dialog", "pref_seekbar").apply {
                setPadding(0, 0, 0, 0)
            }
            verifyGeometry(bar, dp(context, 240), dp(context, 40))
        }
    }

    @Test fun rotatedOpacityTrackKeepsThumbAndTouchEndpointsTogether() {
        instrumentation.runOnMainSync {
            val context = themed("StreamTheme")
            val bar = inflate(context, "dialog_game_menu_opacity", "game_menu_opacity_seekbar")
            assertEquals(270f, bar.rotation, 0f)
            assertEquals(bar.thumb.intrinsicWidth / 2, bar.thumbOffset)
            assertEquals(dp(context, 11), bar.paddingLeft)
            assertEquals(dp(context, 11), bar.paddingRight)
            verifyGeometry(bar, dp(context, 112), dp(context, 40))
            // The native touch coordinates are local to the rotated view.
            val y = thumbY(bar)
            tap(bar, bar.paddingLeft.toFloat(), y)
            assertEquals(0, bar.progress)
            tap(bar, (bar.width - bar.paddingRight).toFloat(), y)
            assertEquals(bar.max, bar.progress)
        }
    }

    private fun themed(style: String): Context =
        ContextThemeWrapper(target, resource(target, style, "style"))

    private fun resource(context: Context, name: String, type: String): Int =
        context.resources.getIdentifier(name, type, context.packageName).also { check(it != 0) { name } }

    private fun inflate(context: Context, layout: String, id: String): SeekBar =
        LayoutInflater.from(context).inflate(resource(context, layout, "layout"), null)
            .findViewById(resource(context, id, "id"))

    private fun dp(context: Context, value: Int) =
        (value * context.resources.displayMetrics.density).roundToInt()

    private fun layout(bar: SeekBar, width: Int, height: Int?) {
        bar.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            if (height == null) View.MeasureSpec.makeMeasureSpec(dp(bar.context, 96), View.MeasureSpec.AT_MOST)
            else View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        bar.layout(0, 0, width, bar.measuredHeight)
    }

    private fun thumbX(bar: SeekBar): Float =
        bar.paddingLeft - bar.thumbOffset + bar.thumb.bounds.exactCenterX()

    private fun thumbY(bar: SeekBar): Float =
        bar.paddingTop + bar.thumb.bounds.exactCenterY()

    private fun render(bar: SeekBar): Bitmap =
        Bitmap.createBitmap(bar.width, bar.height, Bitmap.Config.ARGB_8888).also {
            bar.draw(Canvas(it))
        }

    private fun verifyGeometry(bar: SeekBar, width: Int, height: Int?) {
        bar.background = null
        bar.max = 100
        bar.secondaryProgress = 0
        bar.progressTintList = ColorStateList.valueOf(Color.RED)
        bar.progressBackgroundTintList = ColorStateList.valueOf(Color.BLUE)
        val artwork = bar.thumb
        layout(bar, width, height)
        bar.progress = 50
        render(bar).let { bitmap ->
            try {
                assertTrue("real thumb must be visible", Color.alpha(bitmap.getPixel(
                    thumbX(bar).toInt(), thumbY(bar).toInt()
                )) > 0)
            } finally { bitmap.recycle() }
        }
        bar.isEnabled = false
        render(bar).recycle()
        assertEquals(97, artwork.alpha)
        bar.isEnabled = true

        // Expose the active/inactive boundary underneath the thumb without changing
        // its intrinsic dimensions, offset, or the framework's position calculation.
        bar.thumb = GradientDrawable().apply {
            setSize(artwork.intrinsicWidth, artwork.intrinsicHeight)
            setColor(Color.TRANSPARENT)
        }
        layout(bar, width, height)
        bar.progress = 0
        val first = thumbX(bar)
        bar.progress = 100
        val last = thumbX(bar)
        val left = minOf(first, last)
        val right = maxOf(first, last)
        assertEquals("minimum track extent", bar.paddingLeft.toFloat(), left, 1f)
        assertEquals("maximum track extent", (bar.width - bar.paddingRight).toFloat(), right, 1f)
        for (value in listOf(0, 25, 50, 75, 100)) {
            bar.progress = value
            val centerX = thumbX(bar)
            val centerY = thumbY(bar)
            val bitmap = render(bar)
            try {
                val row = centerY.toInt()
                val visible = (0 until bar.width).filter { isTrackPixel(bitmap.getPixel(it, row)) }
                val geometry = "progress=$value direction=${bar.layoutDirection} " +
                    "padding=${bar.paddingLeft},${bar.paddingTop},${bar.paddingRight},${bar.paddingBottom} " +
                    "thumb=${bar.thumb.bounds} track=${bar.progressDrawable.bounds}"
                assertTrue(
                    "track must intersect the thumb center: $geometry, " +
                        "row peak alpha=${(0 until bar.width).maxOf { Color.alpha(bitmap.getPixel(it, row)) }}",
                    visible.isNotEmpty()
                )
                assertEquals("visible track start: $geometry", left, visible.first().toFloat(), 2f)
                assertEquals("visible track end: $geometry", right, (visible.last() + 1).toFloat(), 2f)
                val middleX = ((left + right) / 2).toInt()
                val vertical = (0 until bar.height).filter { isTrackPixel(bitmap.getPixel(middleX, it)) }
                assertTrue("track must be visible", vertical.isNotEmpty())
                assertEquals("vertical center: $geometry", centerY, (vertical.first() + vertical.last() + 1) / 2f, 1f)
                assertTrue("track thickness: $geometry, rows=${vertical.size}", abs(vertical.size - dp(bar.context, 4)) <= 1)
                val active = visible.filter {
                    val pixel = bitmap.getPixel(it, row)
                    Color.red(pixel) > Color.blue(pixel)
                }
                when (value) {
                    0 -> assertTrue("zero progress is inactive: $geometry", active.isEmpty())
                    100 -> assertTrue("maximum progress fills the track: $geometry", active.size >= visible.size - 2)
                    else -> {
                        assertTrue("active track must be visible", active.isNotEmpty())
                        val boundary = if (first < last) active.last() + 1 else active.first()
                        assertEquals("active boundary: $geometry", centerX, boundary.toFloat(), 2f)
                    }
                }
            } finally {
                bitmap.recycle()
            }
        }
        bar.thumb = artwork
    }

    private fun tap(bar: SeekBar, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            try { assertTrue(bar.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
    }
}
