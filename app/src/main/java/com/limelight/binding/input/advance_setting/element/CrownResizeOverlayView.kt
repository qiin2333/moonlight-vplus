package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.view.MotionEvent
import android.view.View

class CrownResizeOverlayView(
    context: Context,
    private val controller: ElementController
) : View(context) {

    private var target: Element? = null

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (controller.getMode() !== ElementController.Mode.Edit) return false
                val selected = controller.getSelectedElement() ?: return false
                val corner = selected.hitTestResizeCornerGlobal(event.x, event.y)
                if (corner == 0) return false
                target = selected
                selected.beginOverlayResize(corner, event.x, event.y)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val element = target ?: return false
                element.updateOverlayResize(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                target?.finishOverlayResize()
                target = null
                return true
            }
        }
        return false
    }
}
