package com.limelight.utils

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.AppCompatSeekBar
import com.limelight.R

/** Shared artwork on the native SeekBar, including API 22 and rotated controls. */
class AppSliderView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : AppCompatSeekBar(context, attrs) {
    init {
        val palette = AppTheme.paletteContext(context)
        thumbTintList = null
        progressTintList = null
        secondaryProgressTintList = null
        if (attrs?.getAttributeValue("http://schemas.android.com/apk/res/android", "progressBackgroundTint") == null) {
            progressBackgroundTintList = null
        }
        progressDrawable = AppCompatResources.getDrawable(palette, R.drawable.pref_seekbar_track)?.mutate()
        thumb = AppCompatResources.getDrawable(palette, R.drawable.pref_seekbar_thumb)?.mutate()
        splitTrack = false
    }

    override fun onDraw(canvas: Canvas) {
        val opacity = if (isEnabled) 255 else 97
        progressDrawable?.apply {
            // ProgressBar translates the canvas by padding (and mirrors it for RTL).
            // Use its local width, and the native thumb's actual vertical center.
            // On older Android versions the framework can stretch the track beyond
            // its intrinsic height, so only its artwork height needs adapting.
            val contentWidth = (width - paddingLeft - paddingRight).coerceAtLeast(0)
            val contentHeight = (height - paddingTop - paddingBottom).coerceAtLeast(0)
            val trackHeight = intrinsicHeight.coerceIn(0, contentHeight)
            val centerY = thumb?.bounds?.centerY() ?: bounds.centerY()
            val top = centerY - trackHeight / 2
            setBounds(0, top, contentWidth, top + trackHeight)
            alpha = opacity
        }
        thumb?.alpha = opacity
        super.onDraw(canvas)
    }
}
