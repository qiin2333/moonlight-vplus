package com.limelight.binding.input.advance_setting.element

import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView

internal object CrownInspectorViews {
    fun findDetailScrollView(view: View): ScrollView? {
        if (view is ScrollView) {
            return view
        }
        if (view !is ViewGroup) {
            return null
        }
        for (i in 0 until view.childCount) {
            val result = findDetailScrollView(view.getChildAt(i))
            if (result != null) return result
        }
        return null
    }
}
