package com.limelight.binding.input.advance_setting.element

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ContentValues
import android.os.Build
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.limelight.R
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout
import kotlin.math.abs
import kotlin.math.roundToInt

internal class CrownAddDrawer(
    private val page: SuperPageLayout,
    private val canvas: FrameLayout,
    private val controller: ElementController,
    private val onAdd: (ContentValues, Pair<Int, Int>?) -> Unit,
    private val onBundle: (CrownTemplateBundles.BundleType) -> Unit
) {

    fun bind() {
        bindAddElementButton(R.id.page_edit_bundle_gamepad, null, CrownTemplateBundles.BundleType.GAMEPAD)
        bindAddElementButton(R.id.page_edit_bundle_fps, null, CrownTemplateBundles.BundleType.FPS)
        bindAddElementButton(R.id.page_edit_bundle_moba, null, CrownTemplateBundles.BundleType.MOBA)
        bindAddElementButton(R.id.page_edit_bundle_desktop, null, CrownTemplateBundles.BundleType.DESKTOP)

        val context = page.context
        bindAddElementButton(R.id.page_edit_add_digital_common_button,
            DigitalCommonButton.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_digital_switch_button,
            DigitalSwitchButton.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_digital_movable_button,
            DigitalMovableButton.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_pad,
            DigitalPad.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_analog_stick,
            AnalogStick.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_digital_stick,
            DigitalStick.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_invisible_analog_stick,
            InvisibleAnalogStick.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_invisible_digital_stick,
            InvisibleDigitalStick.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_simplify_performance,
            SimplifyPerformance.getInitialInfo(context))
        bindAddElementButton(R.id.page_edit_add_digital_combine_button,
            DigitalCombineButton.getInitialInfo(context))
        bindAddElementButton(R.id.page_edit_add_wheel_pad,
            WheelPad.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_group_button,
            GroupButton.getInitialInfo())
        compactEditAddRows()
    }

    private fun compactEditAddRows() {
        reflowActionRows(
            intArrayOf(
                R.id.page_edit_bundle_gamepad,
                R.id.page_edit_bundle_fps,
                R.id.page_edit_bundle_moba,
                R.id.page_edit_bundle_desktop
            )
        )
        reflowActionRows(
            intArrayOf(
                R.id.page_edit_add_digital_common_button,
                R.id.page_edit_add_digital_switch_button,
                R.id.page_edit_add_digital_movable_button,
                R.id.page_edit_add_digital_combine_button,
                R.id.page_edit_add_pad,
                R.id.page_edit_add_digital_stick,
                R.id.page_edit_add_analog_stick,
                R.id.page_edit_add_invisible_analog_stick,
                R.id.page_edit_add_invisible_digital_stick,
                R.id.page_edit_add_group_button,
                R.id.page_edit_add_wheel_pad,
                R.id.page_edit_add_simplify_performance
            )
        )
    }

    private fun reflowActionRows(ids: IntArray) {
        val idSet = ids.toSet()
        val firstRow = ids.toList().firstNotNullOfOrNull { page.findViewById<View>(it) } ?: return
        val parent = firstRow.parent as? ViewGroup ?: return

        val runs = ArrayList<MutableList<View>>()
        var currentRun: MutableList<View>? = null
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child.id in idSet) {
                if (currentRun == null) {
                    currentRun = ArrayList()
                    runs.add(currentRun)
                }
                currentRun.add(child)
            } else {
                currentRun = null
            }
        }

        val context = page.context
        for (run in runs) {
            if (run.size < 2) continue
            val insertIndex = parent.indexOfChild(run.first())
            for (row in run) parent.removeView(row)

            val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            var gridRow: LinearLayout? = null
            for ((index, row) in run.withIndex()) {
                if (index % 2 == 0) {
                    gridRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    grid.addView(gridRow, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4) })
                }
                val params = LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                    if (index % 2 == 0) marginEnd = dp(4) else marginStart = dp(4)
                }
                gridRow!!.addView(row, params)
            }
            parent.addView(grid, insertIndex, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
    }

    private fun dp(value: Int): Int {
        return (value * page.context.resources.displayMetrics.density).roundToInt()
    }

    private fun bindAddElementButton(
        viewId: Int,
        template: ContentValues?,
        bundleType: CrownTemplateBundles.BundleType? = null
    ) {
        val view = page.findViewById<View>(viewId) ?: return
        view.setOnClickListener {
            if (bundleType != null) {
                onBundle(bundleType)
            } else if (template != null) {
                onAdd(template, null)
            }
        }
        if (template != null) {
            bindDirectAddDrag(view, template)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindDirectAddDrag(view: View, template: ContentValues) {
        val slop = ViewConfiguration.get(page.context).scaledTouchSlop
        var startX = 0f
        var startY = 0f
        var tracking = false
        view.setOnTouchListener { row, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    tracking = true
                    // Decide the axis before ScrollView intercepts a diagonal movement.
                    row.parent.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> if (tracking) {
                    val dx = abs(event.rawX - startX)
                    val dy = abs(event.rawY - startY)
                    if (maxOf(dx, dy) > slop) {
                        tracking = false
                        row.parent.requestDisallowInterceptTouchEvent(false)
                        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                        try { row.onTouchEvent(cancel) } finally { cancel.recycle() }
                        if (dx > dy) startAddCardDrag(row, template)
                        return@setOnTouchListener true
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    tracking = false
                    row.parent.requestDisallowInterceptTouchEvent(false)
                }
            }
            // Keep native click, accessibility and keyboard handling for normal taps.
            false
        }
    }

    private fun startAddCardDrag(view: View, template: ContentValues): Boolean {
        val label = view.contentDescription?.toString().orEmpty()
        val dragData = ClipData.newPlainText("crown_add_card", label)
        val shadow = View.DragShadowBuilder(view)
        val listener = View.OnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED,
                DragEvent.ACTION_DRAG_ENTERED,
                DragEvent.ACTION_DRAG_LOCATION,
                DragEvent.ACTION_DRAG_EXITED -> true
                DragEvent.ACTION_DROP -> {
                    if (controller.getMode() === ElementController.Mode.Edit) {
                        onAdd(template, Pair(event.x.roundToInt(), event.y.roundToInt()))
                    }
                    true
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    canvas.setOnDragListener(null)
                    controller.setEditorGestureActive("add", false)
                    true
                }
                else -> true
            }
        }
        canvas.setOnDragListener(listener)
        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            view.startDragAndDrop(dragData, shadow, null, 0)
        } else {
            @Suppress("DEPRECATION")
            view.startDrag(dragData, shadow, null, 0)
        }
        if (!started) {
            canvas.setOnDragListener(null)
        } else {
            controller.setEditorGestureActive("add", true)
        }
        return true
    }
}
