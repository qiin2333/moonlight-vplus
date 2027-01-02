package com.limelight.preferences

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.hardware.input.InputManager
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import com.limelight.PEN_SECTORS
import com.limelight.PenBinding
import com.limelight.PenButtons
import com.limelight.PenEvents
import com.limelight.PenSettings
import com.limelight.PenType
import com.limelight.R
import com.limelight.binding.input.ControllerHandler
import com.limelight.binding.input.MenuAxisNavigationState
import com.limelight.binding.input.resolveControllerPageRightStickYAxis
import com.limelight.binding.input.advance_setting.KeyboardKeyPickerController
import com.limelight.binding.input.advance_setting.element.CrownChord
import com.limelight.containsStylusTool
import com.limelight.penLabel
import com.limelight.penSide
import com.limelight.ui.UiDismissKeyHandler
import com.limelight.ui.isMenuConfirmKey
import com.limelight.utils.UiHelper

/** A single input owner for the settings, Crown pickers and live local probe. */
internal class PenBindingsDialog(context: Context) :
    ComponentDialog(context, R.style.AppActionSheetStyle), InputManager.InputDeviceListener {
    private val store = PenSettings(context)
    private var bindings = store.load()
    private val devices = context.getSystemService(Context.INPUT_SERVICE) as InputManager
    private val seen = BooleanArray(2)
    private val statuses = arrayOfNulls<TextView>(2)
    private val probe = PenEvents(PenButtons { _, _, _, _ -> }) { refresh() }
    private var testing = false
    private val scroll = ScrollView(context)
    private val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = shape(color(R.color.app_dialog_surface), 22)
    }

    private class Page(val render: () -> Unit, var focus: Int = -1)
    private val stack = mutableListOf<Page>()
    private val rows = mutableListOf<View>()
    private val sides = listOf(R.string.pen_binding_first, R.string.pen_binding_second)
    private val accent = UiHelper.accentFocusColor(context)
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(context, id)
    private fun text(id: Int) = context.getString(id)

    fun open(dismissed: () -> Unit): PenBindingsDialog {
        scroll.addView(content)
        scroll.isFocusable = false
        setContentView(scroll)
        setOnDismissListener { dismissed() }
        onBackPressedDispatcher.addCallback { back() }
        push { home() }
        show()
        val width = (context.resources.displayMetrics.widthPixels - dp(24)).coerceIn(dp(120), dp(680))
        window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        return this
    }

    private fun push(render: () -> Unit) {
        stack.add(Page(render))
        renderPage()
    }

    private fun back() {
        if (stack.size == 1) dismiss() else popTo(stack.lastIndex)
    }

    private fun popTo(depth: Int) {
        while (stack.size > depth) stack.removeAt(stack.lastIndex)
        renderPage()
    }

    private fun renderPage() {
        stopRepeating()
        confirmTarget = null
        probe.cancel()
        testing = false
        statuses.fill(null)
        rows.clear()
        content.removeAllViews()
        scroll.scrollTo(0, 0)
        val page = stack.last()
        page.render()
        refresh()
        val target = rows.getOrNull(page.focus) ?: rows.firstOrNull { it.isSelected } ?: rows.firstOrNull() ?: return
        target.doOnLayout {
            it.post {
                if (it.isShown && stack.last() === page) it.requestFocusFromTouch()
            }
        }
    }

    private fun shape(fill: Int, radius: Int, stroke: Boolean = false) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(fill)
        if (stroke) setStroke(dp(2), accent)
    }

    private fun label(value: String, size: Float = 15f) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color(R.color.app_dialog_text_primary))
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setPadding(dp(14), dp(10), dp(14), dp(10))
    }

    private fun title(value: String) {
        content.addView(label(value, 21f).apply { setTypeface(typeface, Typeface.BOLD) })
    }

    private fun note(value: String) {
        content.addView(label(value, 14f).apply { setTextColor(color(R.color.app_dialog_text_secondary)) })
    }

    // Only take focus. TextView retains its normal click, drag cancellation and accessibility actions.
    @SuppressLint("ClickableViewAccessibility")
    private fun TextView.focusOnPress() {
        isFocusableInTouchMode = true
        setOnTouchListener { view, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) view.requestFocus()
            false
        }
    }

    private fun row(value: String, detail: String? = null, selected: Boolean = false, click: () -> Unit): TextView {
        val index = rows.size
        val view = label((if (selected) "✓  " else "") + value + (detail?.let { "\n$it" } ?: "")).apply {
            minHeight = dp(52)
            focusOnPress()
            isSelected = selected
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), shape(color(R.color.app_dialog_surface_pressed), 12))
                addState(intArrayOf(android.R.attr.state_focused), shape(UiHelper.accentSoftColor(context), 12, true))
                addState(intArrayOf(android.R.attr.state_activated), shape(UiHelper.accentSoftColor(context), 12))
                addState(intArrayOf(), shape(Color.TRANSPARENT, 12))
            }
            setOnClickListener {
                stack.last().focus = index
                click()
            }
        }
        rows.add(view)
        content.addView(view)
        return view
    }

    private fun name(type: PenType) = text(when (type) {
        PenType.NATIVE -> R.string.pen_binding_native
        PenType.KEY -> R.string.pen_binding_key
        PenType.MOUSE -> R.string.pen_binding_mouse
        PenType.CHORD -> R.string.pen_binding_chord
        PenType.WHEEL -> R.string.pen_binding_wheel
    })

    private fun mouseName(tag: String) = text(when (tag) {
        "m1" -> R.string.crown_ai_mouse_left
        "m2" -> R.string.crown_ai_mouse_middle
        "m3" -> R.string.crown_ai_mouse_right
        "m4" -> R.string.crown_mouse_x1
        else -> R.string.crown_mouse_x2
    })

    private fun bindingLabel(value: String) = CrownChord.split(value).joinToString(" + ") {
        if (it.startsWith("m")) mouseName(it) else penLabel(it)
    }

    private fun summary(binding: PenBinding) = when (binding.type) {
        PenType.NATIVE -> name(binding.type)
        PenType.WHEEL -> name(binding.type) + "  ·  " + binding.sectors().count { it != "null" } + "/$PEN_SECTORS"
        else -> name(binding.type) + "  ·  " + bindingLabel(binding.payload)
    }

    private fun home() {
        title(text(R.string.pen_binding_title))
        for (side in sides.indices) {
            statuses[side] = row(text(sides[side])) { editSide(side) }
        }
        row(text(R.string.pen_binding_test)) {
            push {
                testing = true
                title(text(R.string.pen_binding_test))
                note(text(R.string.pen_binding_hint))
                for (side in sides.indices) {
                    statuses[side] = label("").apply {
                        background = StateListDrawable().apply {
                            addState(intArrayOf(android.R.attr.state_activated), shape(UiHelper.accentSoftColor(context), 12))
                        }
                        content.addView(this)
                    }
                }
                row(text(R.string.pen_binding_back), click = ::back)
            }
        }
        row(text(R.string.pen_binding_reset)) {
            push {
                title(text(R.string.pen_binding_reset))
                sides.forEach { note(text(it) + "  →  " + name(PenType.NATIVE)) }
                row(text(R.string.pen_binding_cancel), click = ::back)
                row(text(R.string.pen_binding_reset)) {
                    store.reset()
                    bindings = store.load()
                    back()
                }
            }
        }
        row(text(R.string.pen_binding_back), click = ::back)
    }

    private fun refresh() {
        for (side in sides.indices) {
            val view = statuses[side] ?: continue
            val pressed = probe.buttons.pressed(side)
            if (pressed) seen[side] = true
            val state = when {
                pressed -> R.string.pen_binding_pressed
                seen[side] -> R.string.pen_binding_released
                else -> R.string.pen_binding_unknown
            }
            if (view.tag == state) continue
            view.tag = state
            view.isActivated = pressed
            view.text = context.getString(R.string.pen_binding_status, text(sides[side]),
                if (pressed) "●" else "○", text(state), summary(bindings[side]))
        }
    }

    private fun editSide(side: Int) {
        val current = bindings[side]
        fun commit(value: PenBinding) {
            store.save(side, value)
            bindings = store.load()
            popTo(1)
        }
        push {
            title(text(sides[side]))
            row(name(PenType.NATIVE), selected = current.type == PenType.NATIVE) { commit(PenBinding()) }
            actions(current) { commit(it) }
            row(name(PenType.WHEEL), selected = current.type == PenType.WHEEL) {
                editWheel(current, ::commit)
            }
            row(text(R.string.pen_binding_cancel), click = ::back)
        }
    }

    private fun actions(current: PenBinding, done: (PenBinding) -> Unit) {
        for (type in listOf(PenType.KEY, PenType.MOUSE, PenType.CHORD)) {
            val selected = type == current.type
            row(name(type), if (selected) bindingLabel(current.payload) else null, selected) {
                if (type == PenType.CHORD) editChord(if (selected) current.payload else "", done)
                else picker(type) { done(PenBinding(type, it)) }
            }
        }
    }

    private fun editChord(initial: String, done: (PenBinding) -> Unit) {
        val keys = if (initial.isBlank()) mutableListOf() else CrownChord.split(initial).toMutableList()
        push {
            title(name(PenType.CHORD) + "  ·  ${keys.size}/${CrownChord.MAX_KEYS}")
            note(bindingLabel(keys.joinToString("+")))
            if (keys.size < CrownChord.MAX_KEYS) {
                for (type in listOf(PenType.KEY, PenType.MOUSE)) {
                    row("＋  " + name(type)) {
                        picker(type) {
                            if (it !in keys) keys.add(it)
                            back()
                        }
                    }
                }
            }
            if (keys.isNotEmpty()) {
                row("⌫  " + bindingLabel(keys.last())) { keys.removeAt(keys.lastIndex); renderPage() }
                row(text(R.string.pen_binding_save)) { done(PenBinding(PenType.CHORD, keys.joinToString("+"))) }
            }
            row(text(R.string.pen_binding_cancel), click = ::back)
        }
    }

    private fun editWheel(initial: PenBinding, done: (PenBinding) -> Unit) {
        val values = if (initial.type == PenType.WHEEL) initial.sectors() else MutableList(PEN_SECTORS) { "null" }
        val directions = listOf("↑", "↗", "→", "↘", "↓", "↙", "←", "↖")
        push {
            title(name(PenType.WHEEL))
            note(text(R.string.pen_binding_wheel_hint))
            val depth = stack.size
            for (index in values.indices) {
                val slot = "${directions[index]}   ${index + 1}"
                row("$slot      " + bindingLabel(values[index])) {
                    val value = values[index]
                    val current = when {
                        value == "null" -> PenBinding()
                        '+' in value -> PenBinding(PenType.CHORD, value)
                        value.startsWith('k') -> PenBinding(PenType.KEY, value)
                        else -> PenBinding(PenType.MOUSE, value)
                    }
                    push {
                        title(name(PenType.WHEEL) + "  ·  " + slot)
                        actions(current) { values[index] = it.payload; popTo(depth) }
                        row(text(R.string.pen_binding_clear)) { values[index] = "null"; back() }
                        row(text(R.string.pen_binding_cancel), click = ::back)
                    }
                }
            }
            if (values.any { it != "null" }) row(text(R.string.pen_binding_save)) { done(PenBinding.wheel(values)) }
            row(text(R.string.pen_binding_cancel), click = ::back)
        }
    }

    /** Reuse Crown drawings and key tags without entering its editor or opening a database. */
    private fun picker(type: PenType, select: (String) -> Unit) = push {
        title(name(type))
        if (type == PenType.KEY) {
            val keyboard = layoutInflater.inflate(R.layout.crown_keyboard_key_picker, content, false) as ViewGroup
            content.addView(keyboard, ViewGroup.LayoutParams.MATCH_PARENT, dp(280))
            val cancel = row(text(R.string.pen_binding_cancel), click = ::back)
            // The Crown picker owns initial focus and its directional navigation.
            rows.clear()
            KeyboardKeyPickerController(keyboard, { select(it.tag.toString()) }, listOf(cancel)).requestInitialFocus()
        } else {
            val mouse = layoutInflater.inflate(R.layout.crown_mouse_key_picker, content, false) as ViewGroup
            content.addView(mouse, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
            for (tag in listOf("SU", "SD")) mouse.findViewWithTag<View>(tag).visibility = View.GONE
            mouse.findViewWithTag<View>("m2").layoutParams.height = dp(150)
            for (index in 1..5) {
                val tag = "m$index"
                val key = mouse.findViewWithTag<TextView>(tag)
                key.contentDescription = mouseName(tag)
                key.focusOnPress()
                val ring = shape(Color.TRANSPARENT, 8, stroke = true)
                key.setOnFocusChangeListener { _, focused ->
                    if (focused) {
                        ring.setBounds(0, 0, key.width, key.height)
                        key.overlay.add(ring)
                    } else key.overlay.remove(ring)
                }
                key.setOnClickListener { select(tag) }
                rows.add(key)
            }
            row(text(R.string.pen_binding_cancel), click = ::back)
        }
    }

    private fun observe(event: MotionEvent): Boolean {
        if (!containsStylusTool(event.pointerCount) { event.getToolType(it) }) return false
        probe.motion(event, true)
        refresh()
        return testing
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // Probe button state without stealing tip taps from the local Back row.
        observe(event)
        return super.dispatchTouchEvent(event)
    }

    private var confirmTarget: View? = null
    private var controller: Int? = null
    private val navigation = MenuAxisNavigationState()
    private val scrolling = MenuAxisNavigationState()
    private var digital: Int? = null
    private var nextStep = 0L
    private var lastScroll = 0L
    private val repeat = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            if (now >= nextStep && digital == null) navigation.activeKeyCode?.let {
                step(it)
                nextStep = now + 100
            }
            scrolling.activeKeyCode?.let {
                val direction = if (it == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                scroll.scrollBy(0, (direction * dp(420) * (now - lastScroll).coerceAtMost(50) / 1000).toInt())
            }
            lastScroll = now
            if (scrolling.activeKeyCode != null || navigation.activeKeyCode != null) scroll.postOnAnimation(this)
        }
    }

    private fun step(code: Int) {
        super.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        super.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun stopRepeating() {
        scroll.removeCallbacks(repeat)
        digital = null
        controller = null
        navigation.reset()
        scrolling.reset()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        event.penSide()?.let {
            probe.key(event, it, true)
            refresh()
            return true
        }
        if (UiDismissKeyHandler.handle(event.action, event.keyCode, ::back)) return true
        if (isMenuConfirmKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                confirmTarget = currentFocus
                confirmTarget?.isPressed = true
            } else if (event.action == KeyEvent.ACTION_UP) {
                val target = confirmTarget
                confirmTarget = null
                target?.isPressed = false
                if (!event.isCanceled && target === currentFocus) target?.performClick()
            }
            return true
        }
        val code = when (event.keyCode) {
            in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT -> event.keyCode
            else -> if (Build.VERSION.SDK_INT >= 24) when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP_LEFT, KeyEvent.KEYCODE_DPAD_UP_RIGHT -> KeyEvent.KEYCODE_DPAD_UP
                KeyEvent.KEYCODE_DPAD_DOWN_LEFT, KeyEvent.KEYCODE_DPAD_DOWN_RIGHT -> KeyEvent.KEYCODE_DPAD_DOWN
                else -> null
            } else null
        } ?: return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            digital = code
            step(code)
        } else if (digital == code) digital = null
        return true
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (observe(event)) return true
        if (!event.isFromSource(InputDevice.SOURCE_CLASS_JOYSTICK)) return super.dispatchGenericMotionEvent(event)
        val device = event.device ?: return true
        fun has(axis: Int) = ControllerHandler.getMotionRangeForJoystickAxis(device, axis) != null
        val rightY = resolveControllerPageRightStickYAxis(
            has(MotionEvent.AXIS_RX) && has(MotionEvent.AXIS_RY),
            has(MotionEvent.AXIS_Z) && has(MotionEvent.AXIS_RZ),
            device.vendorId == 0x054c && device.hasKeys(KeyEvent.KEYCODE_BUTTON_C)[0])
        val axes = listOf(
            event.getAxisValue(MotionEvent.AXIS_HAT_X) to event.getAxisValue(MotionEvent.AXIS_HAT_Y),
            event.getAxisValue(MotionEvent.AXIS_X) to event.getAxisValue(MotionEvent.AXIS_Y))
        val right = listOf(0f to (rightY?.let(event::getAxisValue) ?: 0f))
        if (controller != device.id) {
            if (navigation.isNeutral(axes) && scrolling.isNeutral(right)) return true
            if (controller != null) stopRepeating()
            controller = device.id
        }
        val nav = navigation.update(axes)
        val wheel = scrolling.update(right)
        if (nav.changed && digital == null) nav.pressedKeyCode?.let {
            step(it)
            nextStep = SystemClock.uptimeMillis() + 350
        }
        if (wheel.changed) lastScroll = SystemClock.uptimeMillis()
        scroll.removeCallbacks(repeat)
        scroll.postOnAnimation(repeat)
        return true
    }

    override fun onStart() {
        super.onStart()
        devices.registerInputDeviceListener(this, null)
    }

    override fun onStop() {
        devices.unregisterInputDeviceListener(this)
        stopRepeating()
        probe.cancel()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            stopRepeating()
            confirmTarget?.isPressed = false
            confirmTarget = null
            probe.cancel()
            refresh()
        }
    }

    override fun onInputDeviceRemoved(deviceId: Int) {
        if (controller == deviceId) stopRepeating()
        probe.cancel(deviceId)
        refresh()
    }

    override fun onInputDeviceChanged(deviceId: Int) = Unit
    override fun onInputDeviceAdded(deviceId: Int) = Unit
}
