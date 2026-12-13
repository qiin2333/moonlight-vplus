package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.view.MotionEvent
import android.view.View

class CrownResizeOverlayView(
    context: Context,
    private val controller: ElementController
) : View(context) {

    private var target: Element? = null
    private var pointerId = MotionEvent.INVALID_POINTER_ID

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
                pointerId = event.getPointerId(event.actionIndex)
                selected.beginOverlayResize(corner, event.x, event.y)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointerId)
                if (index >= 0) target?.updateOverlayResize(event.getX(index), event.getY(index))
                return true
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val index = event.actionIndex
                if (event.getPointerId(index) == pointerId) {
                    target?.updateOverlayResize(event.getX(index), event.getY(index))
                    finishResize()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                finishResize()
                return true
            }
        }
        return target != null
    }

    private fun finishResize() {
        val element = target
        target = null
        pointerId = MotionEvent.INVALID_POINTER_ID
        element?.finishOverlayResize()
    }
}
