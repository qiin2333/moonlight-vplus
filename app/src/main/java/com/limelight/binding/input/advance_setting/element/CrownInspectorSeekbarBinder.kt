package com.limelight.binding.input.advance_setting.element

import android.widget.SeekBar
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar

/**
 * Shared binder for [NumberSeekbar] controls across Crown inspector pages,
 * removing repeated anonymous listener boilerplate while keeping exact save-on-stop semantics.
 */
internal object CrownInspectorSeekbarBinder {

    fun bind(
        bar: NumberSeekbar,
        onChanged: (Int) -> Unit,
        onCommit: () -> Unit
    ) {
        bar.setOnNumberSeekbarChangeListener(object : NumberSeekbar.OnNumberSeekbarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                onChanged(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                onCommit()
            }
        })
    }

    fun bind(
        bar: NumberSeekbar,
        initialValue: Int,
        onChanged: (Int) -> Unit,
        onCommit: () -> Unit
    ) {
        bar.setValueWithNoCallBack(initialValue)
        bind(bar, onChanged, onCommit)
    }
}
