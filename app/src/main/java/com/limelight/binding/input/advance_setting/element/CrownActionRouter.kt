package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.os.Handler
import android.view.MotionEvent
import android.widget.Toast

import com.limelight.Game
import com.limelight.LimeLog
import com.limelight.R
import com.limelight.binding.input.advance_setting.ControllerManager
import com.limelight.binding.input.advance_setting.CrownConfigChoiceFactory
import com.limelight.binding.input.advance_setting.DirectConfigAction
import com.limelight.binding.input.advance_setting.DirectConfigSwitchState
import com.limelight.binding.input.advance_setting.config.PageConfigController

import java.util.HashMap
import java.util.IdentityHashMap

internal class CrownActionRouter(
    private val context: Context,
    private val controllerManager: ControllerManager,
    private val handler: Handler,
    private val isPlaytestMode: () -> Boolean,
    private val isNormalMode: () -> Boolean,
    private val enterEditModeFromAction: () -> Unit,
    private val showToast: (String) -> Unit,
    private val currentConfigId: () -> Long = {
        controllerManager.pageConfigController?.currentConfigId ?: 0L
    },
    private val findElementById: (Long) -> Element? = { null },
    private val isElementsAttachedToWindow: () -> Boolean = { true }
) {

    private val game: Game? = context as? Game

    private var keyEventRunnableMap: MutableMap<Short, Runnable> = HashMap()
    private var mouseEventRunnableMap: MutableMap<Int, Runnable> = HashMap()
    private var mouseScrollRunnableMap: MutableMap<Int, Runnable> = HashMap()

    private val inputOwners = CrownInputOwners()
    private val legacyKeyOwners = HashMap<Short, Any>()
    private val legacyMouseOwners = HashMap<Int, Any>()
    private val legacyScrollOwners = HashMap<Int, Any>()
    private class TouchToken(val downTime: Long)
    private val activeTouchTokens = IdentityHashMap<Element, TouchToken>()
    private val preservedTerminationTokens = IdentityHashMap<Element, TouchToken>()
    private val macroTriggers = IdentityHashMap<CrownMacroExecutor, Any?>()
    private val macroExecutorsByTouch = IdentityHashMap<Any, MutableSet<CrownMacroExecutor>>()

    internal val macroExecutors = mutableSetOf<CrownMacroExecutor>()
    internal val activeKeys = mutableSetOf<Short>()
    internal val activeMouseButtons = mutableSetOf<Int>()
    internal var gamepadInputContext = ElementController.GamepadInputContext()
    internal val pendingDirectConfigSwitch = DirectConfigSwitchState()

    private var dispatchingElement: Element? = null
    private var dispatchingTouchToken: Any? = null

    fun beginElementEvent(element: Element, event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            activeTouchTokens[element] = TouchToken(event.downTime)
            preservedTerminationTokens.remove(element)
            pendingDirectConfigSwitch.begin(element)
        }
        // An old MOVE must not restart a wheel or stick after global cleanup. Android
        // can synthesize CANCEL with a new downTime when a parent intercepts the touch.
        val token = activeTouchTokens[element]
        if (token != null && matchesTouchToken(token, event, action)) {
            dispatchingElement = element
            dispatchingTouchToken = token
            return true
        }
        // After an exclusive layer switch only the initiating gesture may finish with
        // UP/CANCEL; it must not revive MOVE or other input for its element.
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            val preservedToken = preservedTerminationTokens[element]
            if (preservedToken != null && matchesTouchToken(preservedToken, event, action)) {
                dispatchingElement = element
                dispatchingTouchToken = preservedToken
                return true
            }
        }
        return false
    }

    private fun matchesTouchToken(token: TouchToken, event: MotionEvent, action: Int): Boolean =
        token.downTime == event.downTime ||
            (action == MotionEvent.ACTION_CANCEL && event.eventTime >= token.downTime)

    /** Attribute a delayed trackpad press to the gesture that is still down. */
    fun runForActiveTouch(element: Element, press: () -> Unit) {
        val token = activeTouchTokens[element] ?: return
        dispatchingElement = element
        dispatchingTouchToken = token
        try {
            press()
        } finally {
            dispatchingElement = null
            dispatchingTouchToken = null
        }
    }

    fun endElementEvent(element: Element, action: Int) {
        dispatchingElement = null
        dispatchingTouchToken = null
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            val activeToken = activeTouchTokens.remove(element)
            val preservedToken = preservedTerminationTokens.remove(element)
            val touchToken = activeToken ?: preservedToken
            if (action == MotionEvent.ACTION_CANCEL) cancelMacrosForTouch(touchToken)
            pendingDirectConfigSwitch.finish(element, action == MotionEvent.ACTION_CANCEL)
        }
    }

    fun cancelDirectConfigSwitch() {
        pendingDirectConfigSwitch.reset()
    }

    fun finishStreamTouch(action: Int) {
        if (action == MotionEvent.ACTION_CANCEL) {
            pendingDirectConfigSwitch.reset()
        } else if (action == MotionEvent.ACTION_UP) {
            val target = pendingDirectConfigSwitch.takeCompletedTarget()
            val activeGame = game
            if (target != null && !isPlaytestMode() && activeGame != null && !activeGame.isFinishing && !activeGame.isDestroyed
                && isNormalMode() && isElementsAttachedToWindow()) {
                controllerManager.pageConfigController!!.switchDirectlyToConfig(target)
            }
        }
    }

    fun cancelMacros() {
        macroExecutors.toList().forEach { it.cancel() }
    }

    private fun cancelMacrosForTouch(touchToken: Any?) {
        if (touchToken == null) return
        val executors = macroExecutorsByTouch[touchToken]?.toList() ?: return
        executors.forEach { it.cancel() }
        macroExecutorsByTouch.remove(touchToken)
    }

    private fun registerMacroExecutor(executor: CrownMacroExecutor, triggerTouch: Any?) {
        macroExecutors.add(executor)
        macroTriggers[executor] = triggerTouch
        if (triggerTouch != null) {
            macroExecutorsByTouch.getOrPut(triggerTouch) { mutableSetOf() }.add(executor)
        }
    }

    private fun unregisterMacroExecutor(executor: CrownMacroExecutor) {
        macroExecutors.remove(executor)
        val triggerTouch = macroTriggers.remove(executor)
        if (triggerTouch != null) {
            val executors = macroExecutorsByTouch[triggerTouch] ?: return
            executors.remove(executor)
            if (executors.isEmpty()) macroExecutorsByTouch.remove(triggerTouch)
        }
    }

    // 添加开始滚轮按住的方法
    fun startMouseScrollHold(scrollDirection: Int) {
        setScrollHold(legacyScrollOwner(scrollDirection), scrollDirection, true)
    }

    // 添加停止滚轮按住的方法
    fun stopMouseScrollHold(scrollDirection: Int) {
        setScrollHold(legacyScrollOwner(scrollDirection), scrollDirection, false)
    }

    private fun legacyScrollOwner(scrollDirection: Int): Any =
        legacyScrollOwners.getOrPut(scrollDirection) { Any() }

    private fun setScrollHold(owner: Any, scrollDirection: Int, down: Boolean): Boolean {
        val channel = CrownInputOwners.Channel(CrownInputOwners.Kind.SCROLL, scrollDirection)
        val changed = if (down) inputOwners.press(owner, channel) else inputOwners.release(owner, channel)
        if (!changed) return false
        if (down) startMouseScrollHoldLogical(scrollDirection) else stopMouseScrollHoldLogical(scrollDirection)
        return true
    }

    private fun startMouseScrollHoldLogical(scrollDirection: Int) {
        val activeGame = game ?: return
        // 立即发送一次滚轮事件（按下事件）
        activeGame.mouseVScroll(scrollDirection.toByte())

        // 创建持续滚动的Runnable
        val direction = scrollDirection
        val scrollRunnable = object : Runnable {
            override fun run() {
                // 发送重复的滚轮事件（按住事件）
                activeGame.mouseVScroll(direction.toByte())
                // 继续安排下一次滚动
                handler.postDelayed(this, MOUSE_SCROLL_REPEAT_INTERVAL.toLong())
            }
        }

        // 取消之前相同方向的滚动任务
        mouseScrollRunnableMap[scrollDirection]?.let { handler.removeCallbacks(it) }

        // 存储新的滚动任务
        mouseScrollRunnableMap[scrollDirection] = scrollRunnable

        // 安排首次重复滚动（延迟执行，区分按下和按住）
        handler.postDelayed(scrollRunnable, MOUSE_SCROLL_INITIAL_DELAY.toLong())
    }

    private fun stopMouseScrollHoldLogical(scrollDirection: Int) {
        mouseScrollRunnableMap[scrollDirection]?.let { handler.removeCallbacks(it) }
        mouseScrollRunnableMap.remove(scrollDirection)
    }

    // 辅助方法，创建一个什么都不做的安全处理器
    private fun createEmptyHandler(): ElementController.SendEventHandler {
        return object : ElementController.SendEventHandler {
            override fun sendEvent(down: Boolean) {
            }

            override fun sendEvent(analog1: Int, analog2: Int) {
            }
        }
    }

    private fun createKeyHandler(keyCode: Short): ElementController.SendEventHandler {
        val owner = Any()
        return object : ElementController.SendEventHandler {
            override fun sendEvent(down: Boolean) {
                applyKeyState(owner, keyCode, down)
            }

            override fun sendEvent(analog1: Int, analog2: Int) {
            }
        }
    }

    private fun createMouseHandler(mouseId: Int): ElementController.SendEventHandler {
        val owner = Any()
        return object : ElementController.SendEventHandler {
            override fun sendEvent(down: Boolean) {
                applyMouseState(owner, mouseId, down)
            }

            override fun sendEvent(analog1: Int, analog2: Int) {
            }
        }
    }

    private fun createGamepadHandler(padCode: Int): ElementController.SendEventHandler {
        val owner = Any()
        return object : ElementController.SendEventHandler {
            override fun sendEvent(down: Boolean) {
                applyGamepadState(owner, padCode, down)
            }

            override fun sendEvent(analog1: Int, analog2: Int) {
            }
        }
    }

    private fun createScrollHoldHandler(scrollDirection: Int): ElementController.SendEventHandler {
        val owner = Any()
        return object : ElementController.SendEventHandler {
            override fun sendEvent(down: Boolean) {
                setScrollHold(owner, scrollDirection, down)
            }

            override fun sendEvent(analog1: Int, analog2: Int) {
            }
        }
    }

    private fun parseBoundedTag(tag: String, prefix: Char, min: Int, max: Int): Int? {
        if (tag.length <= 1 || tag[0] != prefix) return null
        for (index in 1 until tag.length) {
            if (tag[index] !in '0'..'9') return null
        }
        val value = tag.substring(1).toIntOrNull() ?: return null
        return value.takeIf { it in min..max }
    }

    fun getSendEventHandler(key: String?): ElementController.SendEventHandler? {
        if (key == null) return createEmptyHandler()
        if (CrownBindingActions.isRetiredLayerTag(key)) return createEmptyHandler()
        if (key.startsWith(CrownBindingActions.MACRO_PREFIX)) {
            val macro = CrownBindingActions.parseMacro(key)
            if (!macro.isValid) return createEmptyHandler()
            var executor: CrownMacroExecutor? = null
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (!down) {
                        if (macro.repeat || macro.hold) executor?.cancel()
                        return
                    }
                    if (executor?.running == true) return
                    val children = CrownSourceCache<ElementController.SendEventHandler> { tag ->
                        getSendEventHandler(tag) ?: createEmptyHandler()
                    }
                    val trigger = dispatchingTouchToken
                    lateinit var run: CrownMacroExecutor
                    run = CrownMacroExecutor(
                        schedule = { runnable, delay -> handler.postDelayed(runnable, delay) },
                        remove = { runnable -> handler.removeCallbacks(runnable) },
                        send = { tag, pressed -> children.get(tag).sendEvent(pressed) },
                        onFinished = {
                            unregisterMacroExecutor(run)
                            if (executor === run) executor = null
                        }
                    )
                    executor = run
                    registerMacroExecutor(run, trigger)
                    if (!run.start(macro.steps, repeat = macro.repeat, hold = macro.hold)) {
                        unregisterMacroExecutor(run)
                        if (executor === run) executor = null
                    }
                }
                override fun sendDigitalSwitchEvent(down: Boolean, cleanup: Boolean) {
                    if (cleanup) executor?.cancel() else sendEvent(down)
                }
                override fun sendEvent(analog1: Int, analog2: Int) {}
            }
        }
        if (key.startsWith(DirectConfigAction.PREFIX)) {
            val target = DirectConfigAction.parse(key)
            if (target == null) return createEmptyHandler()
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    // A toggle button also emits false on a click. The touch transaction,
                    // not the logical button level, confirms this one-shot action.
                    if (dispatchingElement != null && target != currentConfigId()
                        && controllerManager.superConfigDatabaseHelper!!.queryAllConfigIds().contains(target)) {
                        pendingDirectConfigSwitch.request(dispatchingElement!!, target)
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        }
        val keyCode = parseBoundedTag(key, 'k', 1, Short.MAX_VALUE.toInt())
        if (keyCode != null) return createKeyHandler(keyCode.toShort())
        val mouseCode = parseBoundedTag(key, 'm', 1, MAX_MOUSE_BUTTON)
        if (mouseCode != null) return createMouseHandler(mouseCode)
        val gamepadCode = parseBoundedTag(key, 'g', 1, MAX_GAMEPAD_MASK)
        if (gamepadCode != null) return createGamepadHandler(gamepadCode)
        if (key.startsWith("gb")) {
            // 前缀是 "gb"，说明这一定是一个组按键的ID
            val idString = key.substring(2) // 从第3个字符开始截取 (跳过 "gb")
            try {
                val elementId = idString.toLong()
                val element = findElementById(elementId)

                if (element is GroupButton) {
                    val groupButton = element as GroupButton
                    return object : ElementController.SendEventHandler {
                        override fun sendEvent(down: Boolean) {
                            if (down) {
                                // 在UI线程上执行按钮的动作
                                handler.post { groupButton.triggerAction() }
                            }
                        }

                        override fun sendEvent(analog1: Int, analog2: Int) {
                            // GroupButton 不处理模拟量事件
                        }
                    }
                } else {
                    // 找到了ID，但它不是GroupButton，或者在加载期间没找到（返回null）
                    // 这是一个无效的配置，返回一个安全的空处理器
                    LimeLog.warning("EventHandler:" + "Invalid GroupButton configuration for key: " + key)
                    return createEmptyHandler()
                }
            } catch (e: NumberFormatException) {
                // ID部分无法解析为long，无效配置
                LimeLog.warning("EventHandler:" + "Failed to parse GroupButton ID for key: " + key + e)
                return createEmptyHandler()
            }
        } else if (key == SPECIAL_KEY_GAMEPAD_LEFT_STICK) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                    gamepadInputContext.leftStickX = analog1.toShort()
                    gamepadInputContext.leftStickY = analog2.toShort()
                    sendGamepadEvent()
                }
            }
        } else if (key == SPECIAL_KEY_GAMEPAD_RIGHT_STICK) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                    gamepadInputContext.rightStickX = analog1.toShort()
                    gamepadInputContext.rightStickY = analog2.toShort()
                    sendGamepadEvent()
                }
            }
        } else if (key == SPECIAL_KEY_GAMEPAD_LEFT_TRIGGER || key == SPECIAL_KEY_GAMEPAD_RIGHT_TRIGGER) {
            val left = key == SPECIAL_KEY_GAMEPAD_LEFT_TRIGGER
            val channel = CrownInputOwners.Channel(CrownInputOwners.Kind.TRIGGER, if (left) 0 else 1)
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    val changed = if (down) inputOwners.press(this, channel) else inputOwners.release(this, channel)
                    if (!changed) return
                    val value = if (down) 0xFF.toByte() else 0.toByte()
                    if (left) gamepadInputContext.leftTrigger = value else gamepadInputContext.rightTrigger = value
                    sendGamepadEvent()
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_MOUSE_SCROLL_UP) {
            return createScrollHoldHandler(1)
        } else if (key == SPECIAL_KEY_MOUSE_SCROLL_DOWN) {
            return createScrollHoldHandler(-1)
        } else if (key == SPECIAL_KEY_NULL) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_MOUSE_MODE_SWITCH) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down && !isPlaytestMode()) {
                        // 获取当前设置
                        val touchMode = java.lang.Boolean.parseBoolean(controllerManager.superConfigDatabaseHelper!!
                            .queryConfigAttribute(currentConfigId(), PageConfigController.COLUMN_BOOLEAN_TOUCH_MODE, false.toString()) as String?)
                        val enhancedTouch = java.lang.Boolean.parseBoolean(controllerManager.superConfigDatabaseHelper!!
                            .queryConfigAttribute(currentConfigId(), PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, false.toString()) as String?)

                        // 确定当前模式并切换到下一个模式
                        // 模式1: 经典鼠标模式 (touchMode=false, enhancedTouch=false)
                        // 模式2: 多点触控模式 (touchMode=false, enhancedTouch=true)
                        // 模式3: 触控板模式 (touchMode=true, enhancedTouch=false)

                        val contentValues = ContentValues()

                        if (!touchMode && !enhancedTouch) {
                            // 当前是经典鼠标模式 -> 切换到多点触控模式
                            contentValues.put(PageConfigController.COLUMN_BOOLEAN_TOUCH_MODE, false.toString())
                            contentValues.put(PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, true.toString())
                            controllerManager.touchController!!.setTouchMode(false)
                            controllerManager.touchController!!.setEnhancedTouch(true)
                            showToast(context.getString(R.string.touch_mode_multitouch))
                        } else if (!touchMode && enhancedTouch) {
                            // 当前是多点触控模式 -> 切换到触控板模式
                            contentValues.put(PageConfigController.COLUMN_BOOLEAN_TOUCH_MODE, true.toString())
                            contentValues.put(PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, false.toString())
                            controllerManager.touchController!!.setTouchMode(true)
                            controllerManager.touchController!!.setEnhancedTouch(false)
                            showToast(context.getString(R.string.touch_mode_trackpad))
                        } else {
                            // 当前是触控板模式 -> 切换到经典鼠标模式
                            contentValues.put(PageConfigController.COLUMN_BOOLEAN_TOUCH_MODE, false.toString())
                            contentValues.put(PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, false.toString())
                            controllerManager.touchController!!.setTouchMode(false)
                            controllerManager.touchController!!.setEnhancedTouch(false)
                            showToast(context.getString(R.string.touch_mode_classic_mouse))
                        }

                        // 保存到数据库中
                        controllerManager.superConfigDatabaseHelper!!.updateConfig(currentConfigId(), contentValues)
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_CLASSIC_MOUSE_SWITCH) {
            return switchMouseMode(false, false, context.getString(R.string.touch_mode_classic_mouse))
        } else if (key == SPECIAL_KEY_TRACKPAD_MODE) {
            return switchMouseMode(true, false, context.getString(R.string.touch_mode_trackpad))
        } else if (key == SPECIAL_KEY_MULTI_TOUCH_MODE) {
            return switchMouseMode(false, true, context.getString(R.string.touch_mode_multitouch))
        } else if (key == SPECIAL_KEY_DS5_TOUCHPAD_CYCLE) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        val activeGame = game ?: return
                        val enabled = activeGame.screenDs5Touchpad.toggle()
                        val toastRes = if (enabled) R.string.toast_ds5_touchpad_on
                        else R.string.toast_ds5_touchpad_off
                        showToast(context.getString(toastRes))
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_PC_KEYBOARD_SWITCH) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        game?.toggleVirtualKeyboard()
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_ANDROID_KEYBOARD_SWITCH) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        game?.toggleKeyboard()
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_CONFIG_SWITCH) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (!down || isPlaytestMode()) {
                        return
                    }

                    try {
                        val configController = controllerManager.pageConfigController!!
                        val currentConfigId = configController.currentConfigId
                        val allConfigIds = controllerManager.superConfigDatabaseHelper!!.queryAllConfigIds()
                        val choices = CrownConfigChoiceFactory.create(
                            controllerManager.superConfigDatabaseHelper!!, allConfigIds, currentConfigId)
                        game?.showCrownConfigPicker(choices, { choice ->
                            if (!choice.isSelectable || choice.configId == currentConfigId) {
                                return@showCrownConfigPicker
                            }
                            configController.switchDirectlyToConfig(choice.configId)
                            showToast(context.getString(
                                R.string.toast_switched_to_config, choice.name))
                        }, { })
                    } catch (e: Exception) {
                        Toast.makeText(context, R.string.toast_config_list_load_failed, Toast.LENGTH_SHORT).show()
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_PAN_ZOOM_MODE) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        val activeGame = game ?: return
                        Toast.makeText(activeGame,
                            if (activeGame.getisTouchOverrideEnabled()) R.string.toast_pan_zoom_disabled_short else R.string.toast_pan_zoom_enabled_short,
                            Toast.LENGTH_SHORT).show()
                        activeGame.setisTouchOverrideEnabled(!activeGame.getisTouchOverrideEnabled())
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_OPEN_GAME_MENU) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        game?.showGameMenu(null)
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_EDIT_MODE_SWITCH) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        enterEditModeFromAction()
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_MOUSE_ENABLE_SWITCH) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down && !isPlaytestMode()) {
                        val enabled = controllerManager.pageConfigController!!.toggleTouchEnabled()
                        if (enabled) {
                            showToast(context.getString(R.string.toast_touch_enabled_short))
                        } else {
                            showToast(context.getString(R.string.toast_touch_disabled_short))
                        }
                    }
                }

                override fun sendDigitalSwitchEvent(down: Boolean, cleanup: Boolean) {
                    if (!cleanup) {
                        sendEvent(true)
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_MOUSE_MOVE_ONLY) {
            return object : ElementController.SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        val activeGame = game ?: return
                        activeGame.toggleMouseMoveOnly()
                        if (activeGame.isMouseMoveOnlyEnabled) {
                            showToast(context.getString(R.string.layout_page_device_text_mmo_true_text))
                        } else {
                            showToast(context.getString(R.string.layout_page_device_text_mmo_false_text))
                        }
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        }
        return createEmptyHandler()
    }

    //鼠标模式切换
    private fun switchMouseMode(touchMode: Boolean, enhancedTouch: Boolean, toastMessage: String): ElementController.SendEventHandler {
        return object : ElementController.SendEventHandler {
            override fun sendEvent(down: Boolean) {
                if (down) {
                    controllerManager.touchController!!.setTouchMode(touchMode)
                    controllerManager.touchController!!.setEnhancedTouch(enhancedTouch)
                    showToast(toastMessage)
                    if (!isPlaytestMode()) {
                        val contentValues = ContentValues()
                        contentValues.put(PageConfigController.COLUMN_BOOLEAN_TOUCH_MODE, touchMode.toString())
                        contentValues.put(PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, enhancedTouch.toString())
                        controllerManager.superConfigDatabaseHelper!!
                            .updateConfig(currentConfigId(), contentValues)
                    }
                }
            }

            override fun sendEvent(analog1: Int, analog2: Int) {
            }
        }
    }

    private fun applyKeyState(owner: Any, keyCode: Short, down: Boolean): Boolean {
        val channel = CrownInputOwners.Channel(CrownInputOwners.Kind.KEY, keyCode.toInt())
        val changed = if (down) inputOwners.press(owner, channel) else inputOwners.release(owner, channel)
        if (changed) emitKeyEvent(down, keyCode)
        return changed
    }

    private fun emitKeyEvent(buttonDown: Boolean, keyCode: Short) {
        if (buttonDown) activeKeys.add(keyCode) else activeKeys.remove(keyCode)
        val activeGame = game ?: return
        activeGame.keyboardEvent(buttonDown, keyCode)
        //如果map中有对应按键的runnable，则删除该按键的runnable。
        keyEventRunnableMap[keyCode]?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            activeGame.keyboardEvent(buttonDown, keyCode)
        }
        //把这个按键的runnable放到map中，以便这个按键重新发送的时候，重置runnable。
        keyEventRunnableMap[keyCode] = runnable

        handler.postDelayed(runnable, 50)
        handler.postDelayed(runnable, 75)
    }

    fun sendKeyEvent(buttonDown: Boolean, keyCode: Short) {
        val owner = legacyKeyOwners.getOrPut(keyCode) { Any() }
        applyKeyState(owner, keyCode, buttonDown)
    }

    private fun applyMouseState(owner: Any, mouseId: Int, down: Boolean): Boolean {
        val channel = CrownInputOwners.Channel(CrownInputOwners.Kind.MOUSE, mouseId)
        val changed = if (down) inputOwners.press(owner, channel) else inputOwners.release(owner, channel)
        if (changed) emitMouseEvent(mouseId, down)
        return changed
    }

    private fun emitMouseEvent(mouseId: Int, down: Boolean) {
        if (down) activeMouseButtons.add(mouseId) else activeMouseButtons.remove(mouseId)
        val activeGame = game ?: return
        activeGame.mouseButtonEvent(mouseId, down)
        mouseEventRunnableMap[mouseId]?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            activeGame.mouseButtonEvent(mouseId, down)
        }
        //把这个按键的runnable放到map中，以便这个按键重新发送的时候，重置runnable。
        mouseEventRunnableMap[mouseId] = runnable

        handler.postDelayed(runnable, 50)
        handler.postDelayed(runnable, 75)
    }

    fun sendMouseEvent(mouseId: Int, down: Boolean) {
        val owner = legacyMouseOwners.getOrPut(mouseId) { Any() }
        applyMouseState(owner, mouseId, down)
    }

    private fun applyGamepadState(owner: Any, padCode: Int, down: Boolean): Boolean {
        var changed = false
        for (bitIndex in 0 until GAMEPAD_BIT_COUNT) {
            val bit = 1 shl bitIndex
            if ((padCode and bit) == 0) continue
            val channel = CrownInputOwners.Channel(CrownInputOwners.Kind.GAMEPAD, bit)
            val bitChanged = if (down) inputOwners.press(owner, channel) else inputOwners.release(owner, channel)
            if (bitChanged) changed = true
        }
        if (changed) {
            gamepadInputContext.inputMap = inputOwners.activeGamepadMask().toShort()
            sendGamepadEvent()
        }
        return changed
    }

    fun sendMouseScroll(scrollDirection: Int) {
        val activeGame = game ?: return
        activeGame.mouseVScroll(scrollDirection.toByte())
        val runnable = Runnable {
            activeGame.mouseVScroll(scrollDirection.toByte())
        }
        handler.postDelayed(runnable, 50)
        handler.postDelayed(runnable, 75)
    }

    fun sendGamepadEvent() {
        val activeGame = game ?: return
        activeGame.controllerHandler.reportOscState(
            gamepadInputContext.inputMap.toInt(),
            gamepadInputContext.leftStickX,
            gamepadInputContext.leftStickY,
            gamepadInputContext.rightStickX,
            gamepadInputContext.rightStickY,
            gamepadInputContext.leftTrigger,
            gamepadInputContext.rightTrigger
        )

        val runnable = Runnable {
            activeGame.controllerHandler.reportOscState(
                gamepadInputContext.inputMap.toInt(),
                gamepadInputContext.leftStickX,
                gamepadInputContext.leftStickY,
                gamepadInputContext.rightStickX,
                gamepadInputContext.rightStickY,
                gamepadInputContext.leftTrigger,
                gamepadInputContext.rightTrigger
            )
        }
        handler.postDelayed(runnable, 50)
        handler.postDelayed(runnable, 75)
    }

    /** The element whose touch event is being dispatched right now, if any. */
    fun currentDispatchElement(): Element? = dispatchingElement

    /**
     * Releases transient virtual input before backgrounding, switching modes, or disposing.
     *
     * [preservedSource] is the element whose press an exclusive layer switch still owes a
     * release to: the physical touch source for a slide, otherwise the pressed element itself.
     * Its own token is kept for UP/CANCEL, never another element's, which may belong to a
     * different finger. The dispatch token stays attributed to it so a macro attached to the
     * switch press registers against the token its own CANCEL cancels. Only UP/CANCEL match a
     * preserved token, so a stale MOVE cannot restart anything.
     */
    fun cancelActiveInput(preservedSource: Element? = null) {
        val token = preservedSource?.let {
            activeTouchTokens[it] ?: preservedTerminationTokens[it]
        }
        // A gesture without a token could never be terminated, so nothing may be kept.
        val preserved = preservedSource?.takeIf { token != null }
        dispatchingElement = null
        dispatchingTouchToken = if (preserved == null) null else token
        pendingDirectConfigSwitch.reset()
        cancelMacros()
        val gamepadWasActive = gamepadInputContext.inputMap.toInt() != 0 ||
            gamepadInputContext.leftTrigger.toInt() != 0 || gamepadInputContext.rightTrigger.toInt() != 0 ||
            gamepadInputContext.leftStickX.toInt() != 0 || gamepadInputContext.leftStickY.toInt() != 0 ||
            gamepadInputContext.rightStickX.toInt() != 0 || gamepadInputContext.rightStickY.toInt() != 0
        val activeChannels = inputOwners.clear()
        for (channel in activeChannels) {
            when (channel.kind) {
                CrownInputOwners.Kind.KEY -> emitKeyEvent(false, channel.value.toShort())
                CrownInputOwners.Kind.MOUSE -> emitMouseEvent(channel.value, false)
                CrownInputOwners.Kind.SCROLL -> stopMouseScrollHoldLogical(channel.value)
                CrownInputOwners.Kind.GAMEPAD, CrownInputOwners.Kind.TRIGGER -> Unit
            }
        }
        keyEventRunnableMap.values.forEach { handler.removeCallbacks(it) }
        mouseEventRunnableMap.values.forEach { handler.removeCallbacks(it) }
        mouseScrollRunnableMap.values.forEach { handler.removeCallbacks(it) }
        keyEventRunnableMap.clear()
        mouseEventRunnableMap.clear()
        mouseScrollRunnableMap.clear()
        activeTouchTokens.clear()
        preservedTerminationTokens.clear()
        if (preserved != null && token != null) {
            preservedTerminationTokens[preserved] = token
        }
        activeKeys.clear()
        activeMouseButtons.clear()
        gamepadInputContext = ElementController.GamepadInputContext()
        if (gamepadWasActive) sendGamepadEvent()
    }

    companion object {
        // 空按键
        private const val SPECIAL_KEY_NULL = "null"
        // 手柄左摇杆
        private const val SPECIAL_KEY_GAMEPAD_LEFT_STICK = "LS"
        // 手柄右摇杆
        private const val SPECIAL_KEY_GAMEPAD_RIGHT_STICK = "RS"
        // 手柄左触发器
        private const val SPECIAL_KEY_GAMEPAD_LEFT_TRIGGER = "lt"
        // 手柄右触发器
        private const val SPECIAL_KEY_GAMEPAD_RIGHT_TRIGGER = "rt"
        // 滚轮上滚
        private const val SPECIAL_KEY_MOUSE_SCROLL_UP = "SU"
        // 滚轮下滚
        private const val SPECIAL_KEY_MOUSE_SCROLL_DOWN = "SD"
        private const val SPECIAL_KEY_MOUSE_MODE_SWITCH = "MMS"
        private const val SPECIAL_KEY_CLASSIC_MOUSE_SWITCH = "CMS" // 经典鼠标
        private const val SPECIAL_KEY_TRACKPAD_MODE = "TPM"         // 触控板
        private const val SPECIAL_KEY_MULTI_TOUCH_MODE = "MTM"      // 多点触控
        private const val SPECIAL_KEY_MOUSE_ENABLE_SWITCH = "MES"
        private const val SPECIAL_KEY_PC_KEYBOARD_SWITCH = "PKS"
        private const val SPECIAL_KEY_ANDROID_KEYBOARD_SWITCH = "AKS"
        // 切换配置
        private const val SPECIAL_KEY_CONFIG_SWITCH = "CSW"
        private const val SPECIAL_KEY_PAN_ZOOM_MODE = "PZM"
        private const val SPECIAL_KEY_OPEN_GAME_MENU = "OGM"
        private const val SPECIAL_KEY_EDIT_MODE_SWITCH = "EMS" // 编辑模式
        private const val SPECIAL_KEY_MOUSE_MOVE_ONLY = "MMO" // 仅鼠标移动
        private const val SPECIAL_KEY_DS5_TOUCHPAD_CYCLE = "DSC" // DS5 触摸板 开/关

        private const val MAX_MOUSE_BUTTON = 5
        private const val MAX_GAMEPAD_MASK = 0xFFFF
        private const val GAMEPAD_BIT_COUNT = 16

        private const val MOUSE_SCROLL_INITIAL_DELAY = 150 // 初始延迟（毫秒）
        private var MOUSE_SCROLL_REPEAT_INTERVAL = 100 // 重复间隔（毫秒）

        @JvmStatic
        fun setMouseScrollRepeatInterval(interval: Int) {
            MOUSE_SCROLL_REPEAT_INTERVAL = interval
        }
    }
}
