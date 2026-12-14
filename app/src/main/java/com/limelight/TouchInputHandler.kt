@file:Suppress("DEPRECATION")
package com.limelight

import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Toast
import androidx.annotation.RequiresApi
import com.limelight.binding.input.DesktopMousePosition
import com.limelight.binding.input.touch.AbsoluteTouchContext
import com.limelight.binding.input.touch.EnhancedTouchGestureRouteOwner
import com.limelight.binding.input.touch.NativeTouchContext
import com.limelight.binding.input.touch.RelativeTouchContext
import com.limelight.binding.input.touch.TouchContext
import com.limelight.binding.input.touch.TouchpadScrollScaler
import com.limelight.binding.input.touchpad.NonRootTouchpadHandler
import com.limelight.binding.input.touchpad.HardwareTouchpadGesture
import com.limelight.binding.input.touchpad.TouchpadPointerSpeed
import com.limelight.binding.input.touchpad.ScreenDs5PressureClickDetector
import com.limelight.binding.input.touchpad.ScreenDs5ClickGestureDetector
import com.limelight.binding.input.touchpad.TouchpadZoneGeometry
import com.limelight.binding.input.virtual_controller.VirtualController
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.input.MouseButtonPacket
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.preferences.ExternalMouseMode
import com.limelight.ui.StreamView
import com.limelight.utils.PanZoomTouchRouter
import kotlin.math.*

internal inline fun containsStylusTool(pointerCount: Int, toolTypeAt: (Int) -> Int): Boolean {
    for (i in 0 until pointerCount) {
        when (toolTypeAt(i)) {
            MotionEvent.TOOL_TYPE_STYLUS,
            MotionEvent.TOOL_TYPE_ERASER -> return true
        }
    }
    return false
}

internal inline fun pointerZeroIsStylus(pointerCount: Int, toolTypeAt: (Int) -> Int): Boolean =
    pointerCount > 0 && when (toolTypeAt(0)) {
        MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_ERASER -> true
        else -> false
    }

internal const val CURRENT_MOTION_SAMPLE = -1

/** Track downs delivered to the host independently of Android's last button snapshot. */
internal class MouseNavigationButtons(private val send: (Byte, Boolean) -> Unit) {
    private var observed = 0
    private var forwarded = 0

    fun update(buttonState: Int, allowNewPresses: Boolean = false) {
        val held = buttonState and (MotionEvent.BUTTON_BACK or MotionEvent.BUTTON_FORWARD)
        val pressed = if (allowNewPresses) held and observed.inv() else 0
        observed = held
        sendChanges((held and forwarded) or pressed)
    }

    fun releaseAll() = sendChanges(0)

    private fun sendChanges(next: Int) {
        val changed = forwarded xor next
        forwarded = next
        if (changed and MotionEvent.BUTTON_BACK != 0) {
            send(MouseButtonPacket.BUTTON_X1, next and MotionEvent.BUTTON_BACK != 0)
        }
        if (changed and MotionEvent.BUTTON_FORWARD != 0) {
            send(MouseButtonPacket.BUTTON_X2, next and MotionEvent.BUTTON_FORWARD != 0)
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
internal fun allowsAbsoluteMouseFallback(mode: ExternalMouseMode, source: Int, toolType: Int): Boolean {
    if (mode != ExternalMouseMode.RELATIVE_CAPTURE) return true
    return when (toolType) {
        MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_ERASER -> true
        MotionEvent.TOOL_TYPE_MOUSE -> false
        // Some pads report a finger on SOURCE_MOUSE, including the mouse + stylus source 0x3002.
        else -> (source and InputDevice.SOURCE_MOUSE) != InputDevice.SOURCE_MOUSE &&
            source != InputDevice.SOURCE_MOUSE_RELATIVE && source != InputDevice.SOURCE_TOUCHPAD
    }
}

internal inline fun visitMotionEventSamples(
    historySize: Int,
    pointerCount: Int,
    visitor: (pointerIndex: Int, historyPosition: Int) -> Boolean
): Boolean {
    for (historyPosition in 0 until historySize) {
        for (pointerIndex in 0 until pointerCount) {
            if (!visitor(pointerIndex, historyPosition)) return false
        }
    }
    for (pointerIndex in 0 until pointerCount) {
        if (!visitor(pointerIndex, CURRENT_MOTION_SAMPLE)) return false
    }
    return true
}

/**
 * 处理所有触控/鼠标/触控笔 MotionEvent 逻辑。
 * 从 Game.java 提取，保持行为完全一致。
 */
class TouchInputHandler(private val game: Game) {

    // ---- 触控上下文 (Game 初始化后赋值) ----
    var touchContextMap = arrayOfNulls<TouchContext>(TOUCH_CONTEXT_LENGTH)
    val absoluteTouchContextMap = arrayOfNulls<TouchContext>(TOUCH_CONTEXT_LENGTH)
    val relativeTouchContextMap = arrayOfNulls<TouchContext>(TOUCH_CONTEXT_LENGTH)

    // ---- 触控私有状态 ----
    // Mouse-only baseline. Pen packets carry their full button state independently.
    private var lastButtonState = 0
    private val absolutePointerButtons = AbsolutePointerButtons()
    private var penContactActive = false
    private var ignoredPenContact = false
    private var desktopMousePosition = DesktopMousePosition()
    private val navigationButtons = MouseNavigationButtons { button, down ->
        if (down) game.conn?.sendMouseButtonDown(button) else game.conn?.sendMouseButtonUp(button)
    }
    private var keyboardGestureDownTime: Long? = null

    // 双指右键检测
    private var twoFingerDownTime = 0L
    private var twoFingerTapPending = false
    private var twoFingerMoved = false
    private var twoFingerTapConsumed = false
    private val twoFingerIds = IntArray(2)
    private val twoFingerStartX = FloatArray(2)
    private val twoFingerStartY = FloatArray(2)
    private val twoFingerPreviousX = FloatArray(2)
    private val twoFingerPreviousY = FloatArray(2)
    private val twoFingerDistance = FloatArray(2)

    private var lastAbsTouchUpTime = 0L
    private var lastAbsTouchDownTime = 0L
    private var lastAbsTouchUpX = 0f
    private var lastAbsTouchUpY = 0f
    private var lastAbsTouchDownX = 0f
    private var lastAbsTouchDownY = 0f

    val nativeTouchPointerMap = HashMap<Int, NativeTouchContext.Pointer>()
    private val enhancedTouchRouteOwner = EnhancedTouchGestureRouteOwner()
    private val panZoomTouchRouter = PanZoomTouchRouter { cancelRemoteTouchGesture() }
    private var pendingPointDown: MotionEvent? = null
    private var pendingPointView: View? = null
    private var pendingNativeFirstPointer: NativeTouchContext.Pointer? = null
    private var pendingNativeSecondDown: MotionEvent? = null
    private var pendingNativeView: View? = null

    // 华为鼠标滚轮/中键模拟
    private var fakeScrollInitialY = -1f
    private var scrollTotal = 0f
    var lastMouseHoverTime = 0L          // 键盘处理也会读
    private var waitRelease = false
    private var detectScrolling = false
    var detectMouseMiddle = false         // 键盘处理也会读写
    var detectMouseMiddleDown = false     // 键盘处理也会读写
    private var relativeTouchpadRemainderX = 0f
    private var relativeTouchpadRemainderY = 0f
    private lateinit var nonRootTouchpadHandler: NonRootTouchpadHandler
    private lateinit var hardwareTouchpadGesture: HardwareTouchpadGesture
    private val systemScrollX = TouchpadScrollScaler()
    private val systemScrollY = TouchpadScrollScaler()
    private val penPointerCoords = MotionEvent.PointerCoords()
    private val screenDs5PressureClickDetector = ScreenDs5PressureClickDetector()
    private var screenDs5PressurePointerId = MotionEvent.INVALID_POINTER_ID
    private val screenDs5ClickGestureDetector = ScreenDs5ClickGestureDetector(
        movementThresholdPx = SCREEN_DS5_TAP_MOVEMENT_DP * game.resources.displayMetrics.density,
        doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong(),
    )
    private val screenDs5ClickHandler = Handler(Looper.getMainLooper())
    private var screenDs5ClickReleaseCallback: Runnable? = null
    // ---- 公共入口 ----

    @RequiresApi(Build.VERSION_CODES.O)
    fun handleMotionEvent(view: View?, event: MotionEvent): Boolean {
        if (!game.grabbedInput) return false

        val eventSource = event.source
        val hasStylusTool = eventHasStylusTool(event)

        if (hasStylusTool && !allowPenEvent(view, event)) return true

        if (view != null && hasStylusTool && trySendPenEvent(view, event)) {
            return true
        }

        if (Build.VERSION.SDK_INT >= 34 && game.prefConfig.usesSystemMousePointer &&
            event.isFromSource(InputDevice.SOURCE_MOUSE) &&
            event.classification == MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE) {
            handleSystemTouchpadScroll(view, event)
            return true
        }

        if (!BuildConfig.ROOT_BUILD && game.prefConfig.optimizeHardwareTouchpad &&
            !hasStylusTool &&
            NonRootTouchpadHandler.isHardwareTouchpadEvent(event)) {
            if (game.absoluteMouseLocked && game.inputCaptureProvider.eventHasRelativeMouseAxes(event)) {
                updateLockedMousePosition(event)
            }
            hardwareTouchpadGesture.dispatch(
                event.deviceId, event.actionMasked, game.prefConfig.usesSystemMousePointer && !game.absoluteMouseLocked,
                game.inputCaptureProvider.isCapturingActive(),
                primaryButtonDown = event.buttonState and MotionEvent.BUTTON_PRIMARY != 0,
                sendContacts = { nonRootTouchpadHandler.handleMotionEvent(event, game.conn) },
                sendScroll = { sendMouseScroll(event) },
                sendCancel = { nonRootTouchpadHandler.cancelAll(game.conn) }
            )
            game.cursorServiceManager.hideTouchCursor()
            return true
        }

        // 华为平板原生鼠标下的滚动逻辑
        if (game.prefConfig.fixMouseWheel && game.cursorVisible &&
            eventSource == InputDevice.SOURCE_MOUSE &&
            (event.actionMasked == MotionEvent.ACTION_HOVER_MOVE ||
                event.actionMasked == MotionEvent.ACTION_MOVE ||
                event.actionMasked == MotionEvent.ACTION_DOWN ||
                event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS)
        ) {
            lastMouseHoverTime = android.os.SystemClock.uptimeMillis()
            detectScrolling = true
        } else if (detectScrolling) {
            if (eventSource == InputDevice.SOURCE_TOUCHSCREEN && event.pointerCount == 1) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_CANCEL -> waitRelease = true
                    MotionEvent.ACTION_DOWN -> {
                        val timeDiff = android.os.SystemClock.uptimeMillis() - lastMouseHoverTime
                        if (timeDiff <= 40 || waitRelease) {
                            fakeScrollInitialY = event.y
                            if (isInsideStream(view, event.x, event.y)) updateMousePosition(view, event)
                            return true
                        } else {
                            detectScrolling = false
                            waitRelease = false
                            scrollTotal = 0f
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val deltaY = event.y - fakeScrollInitialY
                        fakeScrollInitialY = event.y
                        scrollTotal += deltaY
                        if (scrollTotal > 127.99f) {
                            scrollTotal -= 128f
                            game.conn?.sendMouseHighResScroll(120)
                        } else if (scrollTotal < -127.99f) {
                            scrollTotal += 128f
                            game.conn?.sendMouseHighResScroll(-120)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        while (scrollTotal > 127.99f || scrollTotal < -127.99f) {
                            if (scrollTotal > 127.99f) {
                                scrollTotal -= 128f
                                game.conn?.sendMouseHighResScroll(120)
                            } else {
                                scrollTotal += 128f
                                game.conn?.sendMouseHighResScroll(-120)
                            }
                        }
                        if (!waitRelease) detectScrolling = false
                        fakeScrollInitialY = -1f
                        scrollTotal = 0f
                        return true
                    }
                    else -> {
                        detectScrolling = false
                        waitRelease = false
                        scrollTotal = 0f
                    }
                }
            } else if (waitRelease && eventSource == InputDevice.SOURCE_MOUSE &&
                event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE
            ) {
                waitRelease = false
            } else if (!waitRelease) {
                detectScrolling = false
                scrollTotal = 0f
            }
        }

        // 华为鼠标中键
        if (game.prefConfig.fixMouseMiddle) {
            if (game.cursorVisible) {
                if (eventSource == InputDevice.SOURCE_MOUSE &&
                    event.actionMasked == MotionEvent.ACTION_HOVER_MOVE
                ) {
                    lastMouseHoverTime = android.os.SystemClock.uptimeMillis()
                    detectMouseMiddle = true
                }
            } else if (eventSource == InputDevice.SOURCE_MOUSE_RELATIVE &&
                event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE
            ) {
                lastMouseHoverTime = android.os.SystemClock.uptimeMillis()
                detectMouseMiddle = true
            }
        }

        val deviceSources = event.device?.sources ?: 0

        // 本地鼠标指针模式
        val capturedDesktopMouse = game.absoluteMouseLocked &&
                game.inputCaptureProvider.eventHasRelativeMouseAxes(event)
        if (game.prefConfig.usesSystemMousePointer &&
            ((eventSource and InputDevice.SOURCE_CLASS_POINTER) != 0 || capturedDesktopMouse)) {
            val isActualMouse = eventSource == InputDevice.SOURCE_MOUSE ||
                eventSource == InputDevice.SOURCE_MOUSE_RELATIVE ||
                (event.pointerCount >= 1 && event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) ||
                eventSource == 12290

            if (isActualMouse || capturedDesktopMouse) {
                if (capturedDesktopMouse && event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    releaseDesktopMouseButtons()
                    return true
                }
                LimeLog.info(
                    "Native mouse event (processing): ${event.actionMasked}" +
                        ", source: $eventSource, x: ${event.x}, y: ${event.y}" +
                        ", buttons: ${event.buttonState}"
                )
                // Some touchpads also report mouse events while the host is processing their contacts.
                val touchpadOwnsMotion = hardwareTouchpadGesture.ownsContacts(event.deviceId)
                val insideStream = isInsideStream(view, event.x, event.y)
                val buttonState = absolutePointerButtons.update(
                    if (event.actionMasked == MotionEvent.ACTION_CANCEL) 0 else event.buttonState,
                    allowNewPresses = capturedDesktopMouse || insideStream
                )
                if (!touchpadOwnsMotion &&
                    (capturedDesktopMouse || insideStream || buttonState != 0 || lastButtonState != 0)) {
                    if (capturedDesktopMouse) updateLockedMousePosition(event)
                    else updateMousePosition(view, event)
                }
                val changedButtons = buttonState xor lastButtonState

                if (changedButtons and MotionEvent.BUTTON_PRIMARY != 0) {
                    if (buttonState and MotionEvent.BUTTON_PRIMARY != 0) {
                        game.conn?.sendMouseButtonDown(MouseButtonPacket.BUTTON_LEFT)
                    } else {
                        game.conn?.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT)
                    }
                }
                if (changedButtons and MotionEvent.BUTTON_SECONDARY != 0) {
                    if (buttonState and MotionEvent.BUTTON_SECONDARY != 0) {
                        game.conn?.sendMouseButtonDown(MouseButtonPacket.BUTTON_RIGHT)
                    } else {
                        game.conn?.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT)
                    }
                }
                if (changedButtons and MotionEvent.BUTTON_TERTIARY != 0) {
                    if (buttonState and MotionEvent.BUTTON_TERTIARY != 0) {
                        game.conn?.sendMouseButtonDown(MouseButtonPacket.BUTTON_MIDDLE)
                    } else {
                        game.conn?.sendMouseButtonUp(MouseButtonPacket.BUTTON_MIDDLE)
                    }
                }

                if (!touchpadOwnsMotion && (capturedDesktopMouse || insideStream) &&
                    event.actionMasked == MotionEvent.ACTION_SCROLL) {
                    sendMouseScroll(event)
                }

                navigationButtons.update(buttonState)
                lastButtonState = buttonState
                if (!capturedDesktopMouse) game.cursorServiceManager.hideTouchCursor()
                return true
            }
        }

        if (eventSource and InputDevice.SOURCE_CLASS_JOYSTICK != 0) {
            return game.controllerHandler.handleMotionEvent(event)
        } else if (deviceSources and InputDevice.SOURCE_CLASS_JOYSTICK != 0 && game.controllerHandler.tryHandleTouchpadEvent(event)
        ) {
            return true
        } else if ((eventSource and InputDevice.SOURCE_CLASS_POINTER != 0) ||
            (eventSource and InputDevice.SOURCE_CLASS_POSITION != 0) ||
            eventSource == InputDevice.SOURCE_MOUSE_RELATIVE
        ) {
            if (eventSource == InputDevice.SOURCE_MOUSE ||
                (eventSource and InputDevice.SOURCE_CLASS_POSITION) != 0 ||
                eventSource == InputDevice.SOURCE_MOUSE_RELATIVE ||
                (event.pointerCount >= 1 &&
                    (event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE ||
                        event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS ||
                        event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER)) ||
                eventSource == 12290
            ) {
                var buttonState = event.buttonState

                if (eventSource == 12290) {
                    buttonState = when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> buttonState or MotionEvent.BUTTON_PRIMARY
                        MotionEvent.ACTION_UP -> buttonState and MotionEvent.BUTTON_PRIMARY.inv()
                        else -> buttonState or (lastButtonState and MotionEvent.BUTTON_PRIMARY)
                    }
                }

                if (!game.inputCaptureProvider.isCapturingActive()) {
                    navigationButtons.update(buttonState)
                    return true
                }

                val eventHasRelativeMouseAxes = game.inputCaptureProvider.eventHasRelativeMouseAxes(event)
                val usesViewCoordinates = !eventHasRelativeMouseAxes &&
                    (eventSource and InputDevice.SOURCE_CLASS_POSITION) == 0
                val insideStream = !usesViewCoordinates || isInsideStream(view, event.x, event.y)
                buttonState = absolutePointerButtons.update(
                    if (event.actionMasked == MotionEvent.ACTION_CANCEL) 0 else buttonState,
                    allowNewPresses = insideStream
                )
                val changedButtons = buttonState xor lastButtonState
                if (eventHasRelativeMouseAxes) {
                    val rawDeltaX = game.inputCaptureProvider.getRelativeAxisX(event)
                    val rawDeltaY = game.inputCaptureProvider.getRelativeAxisY(event)
                    val (correctedDeltaX, correctedDeltaY) = game.prefConfig.mouseAxisCorrection.apply(
                        rawDeltaX,
                        rawDeltaY
                    )
                    val (deltaX, deltaY) = scaleRelativeTouchpadDelta(
                        event,
                        correctedDeltaX,
                        correctedDeltaY
                    )
                    if (deltaX.toInt() != 0 || deltaY.toInt() != 0) {
                        if (game.prefConfig.absoluteMouseMode) {
                            val activeStreamView = game.activeStreamView!!
                            game.conn?.sendMouseMoveAsMousePosition(
                                deltaX, deltaY,
                                activeStreamView.width.toShort(), activeStreamView.height.toShort()
                            )
                        } else {
                            game.conn?.sendMouseMove(deltaX, deltaY)
                        }
                    }
                } else if (allowsAbsoluteMouseFallback(game.prefConfig.externalMouseMode, eventSource, event.getToolType(0))) {
                    if ((eventSource and InputDevice.SOURCE_CLASS_POSITION) != 0) {
                        val device = event.device
                        if (device != null) {
                            val xRange = device.getMotionRange(MotionEvent.AXIS_X, eventSource)
                            val yRange = device.getMotionRange(MotionEvent.AXIS_Y, eventSource)
                            if (xRange != null && yRange != null && xRange.min == 0f && yRange.min == 0f) {
                                val xMax = xRange.max.toInt()
                                val yMax = yRange.max.toInt()
                                if (xMax <= Short.MAX_VALUE && yMax <= Short.MAX_VALUE) {
                                    game.conn?.sendMousePosition(
                                        event.x.toInt().toShort(), event.y.toInt().toShort(),
                                        xMax.toShort(), yMax.toShort()
                                    )
                                }
                            }
                        }
                    } else if (view != null && (insideStream || buttonState != 0 || lastButtonState != 0 || hasStylusTool)) {
                        updateMousePosition(view, event)
                    }
                }

                if (insideStream && event.actionMasked == MotionEvent.ACTION_SCROLL) {
                    sendMouseScroll(event)
                }

                if (changedButtons and MotionEvent.BUTTON_PRIMARY != 0) {
                    if (buttonState and MotionEvent.BUTTON_PRIMARY != 0) {
                        game.conn?.sendMouseButtonDown(MouseButtonPacket.BUTTON_LEFT)
                    } else {
                        game.conn?.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT)
                    }
                }

                if (changedButtons and (MotionEvent.BUTTON_SECONDARY or MotionEvent.BUTTON_STYLUS_PRIMARY) != 0) {
                    if (buttonState and (MotionEvent.BUTTON_SECONDARY or MotionEvent.BUTTON_STYLUS_PRIMARY) != 0) {
                        game.conn?.sendMouseButtonDown(MouseButtonPacket.BUTTON_RIGHT)
                    } else {
                        game.conn?.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT)
                    }
                }

                if (changedButtons and (MotionEvent.BUTTON_TERTIARY or MotionEvent.BUTTON_STYLUS_SECONDARY) != 0) {
                    if (buttonState and (MotionEvent.BUTTON_TERTIARY or MotionEvent.BUTTON_STYLUS_SECONDARY) != 0) {
                        game.conn?.sendMouseButtonDown(MouseButtonPacket.BUTTON_MIDDLE)
                    } else {
                        game.conn?.sendMouseButtonUp(MouseButtonPacket.BUTTON_MIDDLE)
                    }
                }

                navigationButtons.update(buttonState, allowNewPresses = game.prefConfig.mouseNavButtons)

                // 触控笔按下/抬起
                if (event.pointerCount == 1 && event.actionIndex == 0) {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            when (event.getToolType(0)) {
                                MotionEvent.TOOL_TYPE_STYLUS -> {
                                    lastAbsTouchDownTime = event.eventTime
                                    lastAbsTouchDownX = event.getX(0)
                                    lastAbsTouchDownY = event.getY(0)
                                    game.conn?.sendMouseButtonDown(MouseButtonPacket.BUTTON_LEFT)
                                }
                                MotionEvent.TOOL_TYPE_ERASER -> {
                                    lastAbsTouchDownTime = event.eventTime
                                    lastAbsTouchDownX = event.getX(0)
                                    lastAbsTouchDownY = event.getY(0)
                                    game.conn?.sendMouseButtonDown(MouseButtonPacket.BUTTON_RIGHT)
                                }

                                MotionEvent.TOOL_TYPE_FINGER -> {
                                    logIgnoredStylusBranchToolType(event, 0, "down")
                                }

                                MotionEvent.TOOL_TYPE_MOUSE -> {
                                    logIgnoredStylusBranchToolType(event, 0, "down")
                                }

                                MotionEvent.TOOL_TYPE_UNKNOWN -> {
                                    logIgnoredStylusBranchToolType(event, 0, "down")
                                }
                            }
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            when (event.getToolType(0)) {
                                MotionEvent.TOOL_TYPE_STYLUS -> {
                                    lastAbsTouchUpTime = event.eventTime
                                    lastAbsTouchUpX = event.getX(0)
                                    lastAbsTouchUpY = event.getY(0)
                                    game.conn?.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT)
                                }
                                MotionEvent.TOOL_TYPE_ERASER -> {
                                    lastAbsTouchUpTime = event.eventTime
                                    lastAbsTouchUpX = event.getX(0)
                                    lastAbsTouchUpY = event.getY(0)
                                    game.conn?.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT)
                                }

                                MotionEvent.TOOL_TYPE_FINGER -> {
                                    logIgnoredStylusBranchToolType(event, 0, "up")
                                }

                                MotionEvent.TOOL_TYPE_MOUSE -> {
                                    logIgnoredStylusBranchToolType(event, 0, "up")
                                }

                                MotionEvent.TOOL_TYPE_UNKNOWN -> {
                                    logIgnoredStylusBranchToolType(event, 0, "up")
                                }
                            }
                        }
                    }
                }

                lastButtonState = buttonState
            } else {
                // This case is for fingers
                if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    keyboardGestureDownTime = null
                }
                val zoomEnabled = game.getisTouchOverrideEnabled() && game.activeStreamView == game.streamView
                val canStartRemote = game.prefConfig.touchscreenTrackpad ||
                    isInsideStream(view, event.getX(0), event.getY(0))
                updateScreenDs5TouchpadGestureRoute(view, event, canStartRemote)
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    clearPendingNativeDowns()
                    enhancedTouchRouteOwner.finish()
                    nativeTouchPointerMap.clear()
                }

                when (ds5Route) {
                    Ds5Route.PAD -> {
                        trySendScreenDs5TouchpadEvent(view, event)
                        // Deliver the final UP/CANCEL to the pad first, then release
                        // the route so the last contact and tap-click still land.
                        if (event.actionMasked == MotionEvent.ACTION_UP ||
                            event.actionMasked == MotionEvent.ACTION_CANCEL
                        ) {
                            ds5Route = Ds5Route.NONE
                        }
                        return true
                    }
                    Ds5Route.RESIZE -> {
                        handleScreenDs5Resize(view, event)
                        return true
                    }
                    // A menu or lifecycle cancellation can leave the original finger
                    // down. Ignore its remaining events until a fresh DOWN chooses
                    // a route, including a late UP after the window received CANCEL.
                    Ds5Route.CANCELED -> return true
                    Ds5Route.NONE -> {}
                }

                if (game.isPanningViewport()) return true
                val route = routePanZoomTouch(view, event, zoomEnabled, canStartRemote)
                if (route != PanZoomTouchRouter.Route.REMOTE) {
                    clearPendingPointDown()
                    return true
                }

                if (handleTwoFingerTap(view, event)) return true
                if (deferNativeHold(view, event)) return true

                if (enhancedTouchRouteOwner.ownsContinuation()) {
                    trySendTouchEvent(view, event)
                    if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        clearPendingNativeDowns()
                        enhancedTouchRouteOwner.finish()
                    }
                    return true
                }

                val inputContexts = touchContextMap
                val relativeInput = game.prefConfig.touchscreenTrackpad

                if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                    !game.prefConfig.touchscreenTrackpad &&
                    game.prefConfig.enableEnhancedTouch
                ) {
                    enhancedTouchRouteOwner.begin(NativeTouchContext.capturePointerConfig())
                    if (trySendTouchEvent(view, event)) {
                        return true
                    }
                    enhancedTouchRouteOwner.finish()
                    nativeTouchPointerMap.clear()
                }

                if (game.virtualController != null &&
                    (game.virtualController?.controllerMode == VirtualController.ControllerMode.MoveButtons ||
                        game.virtualController?.controllerMode == VirtualController.ControllerMode.ResizeButtons)
                ) {
                    return true
                }

                if (deferPointClick(view, event, zoomEnabled)) return true

                val actionIndex = event.actionIndex

                if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 3) {
                    // Three contacts should not turn into a two-finger right click as they lift.
                    twoFingerTapPending = false
                    twoFingerMoved = true
                    if (game.prefConfig.nativeTouchFingersToToggleKeyboard > 0) {
                        keyboardGestureDownTime = event.eventTime
                        for (ctx in inputContexts) ctx?.cancelTouch()
                        return true
                    }
                }

                val context = inputContexts.getOrNull(actionIndex)
                if (context == null) {
                    // Keep the tracked fingers' counts accurate even when the extra
                    // contact has no context of its own. This prevents a spurious tap.
                    val remaining = when (event.actionMasked) {
                        MotionEvent.ACTION_POINTER_DOWN -> event.pointerCount
                        MotionEvent.ACTION_POINTER_UP -> event.pointerCount - 1
                        else -> return false
                    }
                    for (tc in inputContexts) tc?.setPointerCount(remaining)
                    return true
                }

                when (event.actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_DOWN -> {
                        val coords = getNormalizedCoordinates(view, event.getX(actionIndex), event.getY(actionIndex), relativeInput)
                        for (tc in inputContexts) tc?.setPointerCount(event.pointerCount)

                        context.touchDownEvent(coords[0].toInt(), coords[1].toInt(), event.eventTime, true)
                        if (event.pointerCount == 1) {
                            showTouchCursorForFinger(event, actionIndex, coords)
                        }
                    }
                    MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                        val coords = getNormalizedCoordinates(view, event.getX(actionIndex), event.getY(actionIndex), relativeInput)

                        if (event.pointerCount == 1 &&
                            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                                (event.flags and MotionEvent.FLAG_CANCELED) == 0)
                        ) {
                            if (takeKeyboardGesture(event)) {
                                game.toggleKeyboard()
                                return true
                            }
                        }

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            (event.flags and MotionEvent.FLAG_CANCELED) != 0
                        ) {
                            context.cancelTouch()
                        } else {
                            context.touchUpEvent(coords[0].toInt(), coords[1].toInt(), event.eventTime)
                        }

                        if (event.pointerCount == 1 &&
                            event.actionIndex == 0 &&
                            event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
                        ) {
                            showTouchCursorForFinger(event, 0, coords)
                        }

                        for (tc in inputContexts) tc?.setPointerCount(event.pointerCount - 1)
                        if (actionIndex == 0 && event.pointerCount > 1 && !context.isCancelled()) {
                            val secondCoords = getNormalizedCoordinates(view, event.getX(1), event.getY(1), relativeInput)
                            context.touchDownEvent(secondCoords[0].toInt(), secondCoords[1].toInt(), event.eventTime, false)
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        for (i in 0 until event.historySize) {
                            for (tc in inputContexts) {
                                if (tc != null && tc.getActionIndex() < event.pointerCount) {
                                    val hc = getNormalizedCoordinates(view, event.getHistoricalX(tc.getActionIndex(), i), event.getHistoricalY(tc.getActionIndex(), i), relativeInput)
                                    tc.touchMoveEvent(hc[0].toInt(), hc[1].toInt(), event.getHistoricalEventTime(i))
                                }
                            }
                        }
                        for (tc in inputContexts) {
                            if (tc != null && tc.getActionIndex() < event.pointerCount) {
                                val cc = getNormalizedCoordinates(view, event.getX(tc.getActionIndex()), event.getY(tc.getActionIndex()), relativeInput)
                                tc.touchMoveEvent(cc[0].toInt(), cc[1].toInt(), event.eventTime)
                            }
                        }
                        if (event.pointerCount == 1) {
                            showTouchCursorForFinger(event, 0, getNormalizedCoordinates(view, event.getX(0), event.getY(0), relativeInput))
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        for (tc in inputContexts) {
                            tc?.cancelTouch()
                            tc?.setPointerCount(0)
                        }
                    }
                    else -> return false
                }
            }
            return true
        }
        return false
    }

    private fun handleTouchInput(
        event: MotionEvent,
        inputContextMap: Array<TouchContext?>,
        isTouchScreen: Boolean,
        invertAxis: Boolean = false,
        eventAction: Int = event.actionMasked,
        actionIndex: Int = event.actionIndex,
        pointerCount: Int = event.pointerCount,
        eventView: View? = null
    ): Boolean {
        val context = if (actionIndex < inputContextMap.size) inputContextMap[actionIndex] else null
        if (context == null) {
            return false
        }

        val actualPointerCount = event.pointerCount
        val shouldDuplicateMovement = actualPointerCount < pointerCount

        if (eventAction == MotionEvent.ACTION_MOVE) {
            for (i in 0 until event.historySize) {
                for (touchContext in inputContextMap) {
                    if (touchContext != null && touchContext.getActionIndex() < pointerCount) {
                        val actualActionIndex = if (shouldDuplicateMovement) 0 else touchContext.getActionIndex()
                        if (actualActionIndex >= actualPointerCount) continue

                        var historicalX = event.getHistoricalX(actualActionIndex, i).toInt()
                        var historicalY = event.getHistoricalY(actualActionIndex, i).toInt()
                        if (isTouchScreen) {
                            val normalizedCoords = getNormalizedCoordinates(eventView, historicalX.toFloat(), historicalY.toFloat())
                            historicalX = normalizedCoords[0].toInt()
                            historicalY = normalizedCoords[1].toInt()
                        }

                        if (invertAxis) {
                            touchContext.touchMoveEvent(historicalY, historicalX, event.getHistoricalEventTime(i))
                        } else {
                            touchContext.touchMoveEvent(historicalX, historicalY, event.getHistoricalEventTime(i))
                        }
                    }
                }
            }

            for (touchContext in inputContextMap) {
                if (touchContext != null && touchContext.getActionIndex() < pointerCount) {
                    val actualActionIndex = if (shouldDuplicateMovement) 0 else touchContext.getActionIndex()
                    if (actualActionIndex >= actualPointerCount) continue

                    var currentX = event.getX(actualActionIndex).toInt()
                    var currentY = event.getY(actualActionIndex).toInt()
                    if (isTouchScreen) {
                        val normalizedCoords = getNormalizedCoordinates(eventView, currentX.toFloat(), currentY.toFloat())
                        currentX = normalizedCoords[0].toInt()
                        currentY = normalizedCoords[1].toInt()
                    }

                    if (invertAxis) {
                        touchContext.touchMoveEvent(currentY, currentX, event.eventTime)
                    } else {
                        touchContext.touchMoveEvent(currentX, currentY, event.eventTime)
                    }
                }
            }

            return true
        }

        val actualActionIndex = event.actionIndex.coerceAtMost((actualPointerCount - 1).coerceAtLeast(0))
        var eventX = event.getX(actualActionIndex).toInt()
        var eventY = event.getY(actualActionIndex).toInt()

        if (isTouchScreen) {
            val normalizedCoords = getNormalizedCoordinates(eventView, eventX.toFloat(), eventY.toFloat())
            eventX = normalizedCoords[0].toInt()
            eventY = normalizedCoords[1].toInt()
        }

        when (eventAction) {
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_DOWN -> {
                for (touchContext in inputContextMap) touchContext?.setPointerCount(pointerCount)
                context.touchDownEvent(eventX, eventY, event.eventTime, true)
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    (event.flags and MotionEvent.FLAG_CANCELED) != 0
                ) {
                    context.cancelTouch()
                } else {
                    context.touchUpEvent(eventX, eventY, event.eventTime)
                }

                for (touchContext in inputContextMap) touchContext?.setPointerCount(pointerCount - 1)
                if (actionIndex == 0 && pointerCount > 1 && !context.isCancelled()) {
                    val secondaryIndex = if (actualPointerCount > 1) 1 else 0
                    var secondX = event.getX(secondaryIndex).toInt()
                    var secondY = event.getY(secondaryIndex).toInt()
                    if (isTouchScreen) {
                        val normalizedCoords = getNormalizedCoordinates(eventView, secondX.toFloat(), secondY.toFloat())
                        secondX = normalizedCoords[0].toInt()
                        secondY = normalizedCoords[1].toInt()
                    }
                    context.touchDownEvent(secondX, secondY, event.eventTime, false)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                for (touchContext in inputContextMap) {
                    touchContext?.cancelTouch()
                    touchContext?.setPointerCount(0)
                }
            }
            else -> return false
        }

        return true
    }

    // ---- updateMousePosition ----

    private fun updateMousePosition(touchedView: View?, event: MotionEvent) {
        val activeStreamView = game.activeStreamView ?: return

        val position = getNormalizedCoordinates(touchedView, event.getX(0), event.getY(0))
        val eventX = position[0]
        val eventY = position[1]

        val isStylus = pointerZeroIsStylus(event.pointerCount) { event.getToolType(it) }
        // Pan/zoom must not delay a fallback pen stroke after a local transform.
        if (isStylus && event.pointerCount == 1 && event.actionIndex == 0 &&
            !game.getisTouchOverrideEnabled()) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_HOVER_ENTER,
                MotionEvent.ACTION_HOVER_EXIT, MotionEvent.ACTION_HOVER_MOVE -> {
                    if (event.eventTime - lastAbsTouchUpTime <= STYLUS_UP_DEAD_ZONE_DELAY &&
                        sqrt((event.getX(0) - lastAbsTouchUpX).pow(2) + (event.getY(0) - lastAbsTouchUpY).pow(2)) <= STYLUS_UP_DEAD_ZONE_RADIUS
                    ) return
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    if (event.eventTime - lastAbsTouchDownTime <= STYLUS_DOWN_DEAD_ZONE_DELAY &&
                        sqrt((event.getX(0) - lastAbsTouchDownX).pow(2) + (event.getY(0) - lastAbsTouchDownY).pow(2)) <= STYLUS_DOWN_DEAD_ZONE_RADIUS
                    ) return
                }
            }
        }

        if (game.prefConfig.usesSystemMousePointer) {
            desktopMousePosition.remember(eventX, eventY, activeStreamView.width, activeStreamView.height)
            if (game.absoluteMouseLocked) showLockedMousePosition()
        }
        game.conn?.sendMousePosition(eventX.toInt().toShort(), eventY.toInt().toShort(), activeStreamView.width.toShort(), activeStreamView.height.toShort())
    }

    // ---- Touch/Pen 事件发送 ----

    private fun getLiTouchTypeFromEvent(event: MotionEvent): Byte = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> MoonBridge.LI_TOUCH_EVENT_DOWN
        MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
            if (event.flags and MotionEvent.FLAG_CANCELED != 0) MoonBridge.LI_TOUCH_EVENT_CANCEL
            else MoonBridge.LI_TOUCH_EVENT_UP
        MotionEvent.ACTION_MOVE -> MoonBridge.LI_TOUCH_EVENT_MOVE
        MotionEvent.ACTION_CANCEL -> MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL
        MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> MoonBridge.LI_TOUCH_EVENT_HOVER
        MotionEvent.ACTION_HOVER_EXIT -> MoonBridge.LI_TOUCH_EVENT_HOVER_LEAVE
        MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> MoonBridge.LI_TOUCH_EVENT_BUTTON_ONLY
        else -> -1
    }

    private fun getStreamViewRelativeNormalizedXY(view: View?, event: MotionEvent, pointerIndex: Int): FloatArray {
        val rawX = event.getX(pointerIndex)
        val rawY = event.getY(pointerIndex)
        return getStreamViewRelativeNormalizedXY(view, rawX, rawY)
    }

    private fun getStreamViewRelativeNormalizedXY(
        view: View?, rawX: Float, rawY: Float, clampToBounds: Boolean = true
    ): FloatArray {
        val activeStreamView = game.activeStreamView ?: return floatArrayOf(0f, 0f)

        if (game.externalDisplayManager != null && game.externalDisplayManager?.isUsingExternalDisplay() == true) {
            val size = getExternalDisplayTouchSize(view)
            if (size.x <= 0 || size.y <= 0) return floatArrayOf(0f, 0f)
            return normalizeStreamPosition(rawX, rawY, 0f, 0f, 1f, 1f,
                size.x, size.y, clampToBounds = clampToBounds)
        }

        val inStream = view == activeStreamView
        var offsetX = activeStreamView.x
        var offsetY = activeStreamView.y
        if (view != null && !inStream) {
            if (view.parent == activeStreamView.parent) {
                offsetX -= view.x
                offsetY -= view.y
            } else {
                // Activity-level generic events use decor coordinates rather
                // than the video parent's coordinates (including window insets).
                val sourceLocation = IntArray(2)
                val streamLocation = IntArray(2)
                view.getLocationOnScreen(sourceLocation)
                activeStreamView.getLocationOnScreen(streamLocation)
                offsetX = (streamLocation[0] - sourceLocation[0]).toFloat()
                offsetY = (streamLocation[1] - sourceLocation[1]).toFloat()
            }
        }
        return normalizeStreamPosition(
            rawX, rawY, offsetX, offsetY,
            activeStreamView.scaleX, activeStreamView.scaleY,
            activeStreamView.width, activeStreamView.height,
            coordinatesInStream = inStream, clampToBounds = clampToBounds
        )
    }

    private fun isInsideStream(view: View?, x: Float, y: Float): Boolean {
        val stream = game.activeStreamView ?: return false
        if (stream.width <= 0 || stream.height <= 0 || stream.scaleX <= 0f || stream.scaleY <= 0f) return false
        val position = getStreamViewRelativeNormalizedXY(view, x, y, clampToBounds = false)
        return position[0] >= 0f && position[0] < 1f && position[1] >= 0f && position[1] < 1f
    }

    private fun allowPenEvent(view: View?, event: MotionEvent): Boolean {
        val actionTool = event.getToolType(event.actionIndex)
        val actionIsPen = actionTool == MotionEvent.TOOL_TYPE_STYLUS || actionTool == MotionEvent.TOOL_TYPE_ERASER
        if (!actionIsPen && event.actionMasked != MotionEvent.ACTION_MOVE && event.actionMasked != MotionEvent.ACTION_CANCEL) {
            return true
        }
        val index = (0 until event.pointerCount).firstOrNull {
            event.getToolType(it) == MotionEvent.TOOL_TYPE_STYLUS || event.getToolType(it) == MotionEvent.TOOL_TYPE_ERASER
        } ?: return true
        val inside = isInsideStream(view, event.getX(index), event.getY(index))
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                penContactActive = inside
                ignoredPenContact = !inside
                inside
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                val allowed = !ignoredPenContact && (penContactActive || inside)
                penContactActive = false
                ignoredPenContact = false
                allowed
            }
            else -> !ignoredPenContact && (penContactActive || inside)
        }
    }

    private fun getStreamViewNormalizedContactArea(event: MotionEvent, pointerIndex: Int): FloatArray {
        val orientation = if (event.device == null || event.device.getMotionRange(MotionEvent.AXIS_ORIENTATION, event.source) == null) {
            (Math.PI / 4).toFloat()
        } else {
            event.getOrientation(pointerIndex)
        }

        val contactAreaMajor: Float
        val contactAreaMinor: Float
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_EXIT -> {
                contactAreaMajor = event.getToolMajor(pointerIndex)
                contactAreaMinor = event.getToolMinor(pointerIndex)
            }
            else -> {
                contactAreaMajor = event.getTouchMajor(pointerIndex)
                contactAreaMinor = event.getTouchMinor(pointerIndex)
            }
        }

        return getStreamViewNormalizedContactArea(contactAreaMajor, contactAreaMinor, orientation)
    }

    private fun getStreamViewNormalizedContactArea(event: MotionEvent, pointerCoords: MotionEvent.PointerCoords): FloatArray {
        val orientation = if (event.device == null || event.device.getMotionRange(MotionEvent.AXIS_ORIENTATION, event.source) == null) {
            (Math.PI / 4).toFloat()
        } else {
            pointerCoords.orientation
        }
        val isHover = event.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
            event.actionMasked == MotionEvent.ACTION_HOVER_MOVE ||
            event.actionMasked == MotionEvent.ACTION_HOVER_EXIT
        val contactAreaMajor = if (isHover) pointerCoords.toolMajor else pointerCoords.touchMajor
        val contactAreaMinor = if (isHover) pointerCoords.toolMinor else pointerCoords.touchMinor
        return getStreamViewNormalizedContactArea(contactAreaMajor, contactAreaMinor, orientation)
    }

    private fun getStreamViewNormalizedContactArea(contactAreaMajor: Float, contactAreaMinor: Float, orientation: Float): FloatArray {
        val majorCart = polarToCartesian(contactAreaMajor, orientation)
        val minorCart = polarToCartesian(contactAreaMinor, (orientation + (Math.PI / 2).toFloat()))

        val refView = game.activeStreamView
        val refWidth = if (refView != null && refView.width > 0) refView.width else game.streamView.width.coerceAtLeast(1)
        val refHeight = if (refView != null && refView.height > 0) refView.height else game.streamView.height.coerceAtLeast(1)

        majorCart[0] = abs(majorCart[0]).coerceAtMost(refWidth.toFloat()) / refWidth
        minorCart[0] = abs(minorCart[0]).coerceAtMost(refWidth.toFloat()) / refWidth
        majorCart[1] = abs(majorCart[1]).coerceAtMost(refHeight.toFloat()) / refHeight
        minorCart[1] = abs(minorCart[1]).coerceAtMost(refHeight.toFloat()) / refHeight

        return floatArrayOf(cartesianToR(majorCart), cartesianToR(minorCart))
    }

    private fun getPressureOrDistance(event: MotionEvent, pointerCoords: MotionEvent.PointerCoords): Float {
        return when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_EXIT -> {
                val distanceRange = event.device?.getMotionRange(MotionEvent.AXIS_DISTANCE, event.source)
                if (distanceRange != null) {
                    normalizeValueInRange(pointerCoords.getAxisValue(MotionEvent.AXIS_DISTANCE), distanceRange)
                } else {
                    0f
                }
            }
            else -> pointerCoords.pressure
        }
    }

    private fun getRotationDegrees(event: MotionEvent, pointerCoords: MotionEvent.PointerCoords): Short {
        if (event.device?.getMotionRange(MotionEvent.AXIS_ORIENTATION, event.source) != null) {
            var rotationDegrees = Math.toDegrees(pointerCoords.orientation.toDouble()).toInt().toShort()
            if (rotationDegrees < 0) rotationDegrees = (rotationDegrees + 360).toShort()
            return rotationDegrees
        }
        return MoonBridge.LI_ROT_UNKNOWN
    }

    private fun sendPenEventForPointer(
        view: View,
        event: MotionEvent,
        eventType: Byte,
        toolType: Byte,
        pointerIndex: Int,
        historyPosition: Int = CURRENT_MOTION_SAMPLE
    ): Boolean {
        val pointerCoords = penPointerCoords
        if (historyPosition == CURRENT_MOTION_SAMPLE) {
            event.getPointerCoords(pointerIndex, pointerCoords)
        } else {
            event.getHistoricalPointerCoords(pointerIndex, historyPosition, pointerCoords)
        }

        var penButtons: Byte = 0
        if (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY != 0) {
            penButtons = (penButtons.toInt() or MoonBridge.LI_PEN_BUTTON_PRIMARY.toInt()).toByte()
        }
        if (event.buttonState and MotionEvent.BUTTON_STYLUS_SECONDARY != 0) {
            penButtons = (penButtons.toInt() or MoonBridge.LI_PEN_BUTTON_SECONDARY.toInt()).toByte()
        }

        var tiltDegrees = MoonBridge.LI_TILT_UNKNOWN
        val dev = event.device
        if (dev?.getMotionRange(MotionEvent.AXIS_TILT, event.source) != null) {
            tiltDegrees = Math.toDegrees(pointerCoords.getAxisValue(MotionEvent.AXIS_TILT).toDouble()).toInt().toByte()
        }

        val normalizedCoords = getStreamViewRelativeNormalizedXY(view, pointerCoords.x, pointerCoords.y)
        val normalizedContactArea = getStreamViewNormalizedContactArea(event, pointerCoords)
        return game.conn?.sendPenEvent(
            eventType, toolType, penButtons,
            normalizedCoords[0], normalizedCoords[1],
            getPressureOrDistance(event, pointerCoords),
            normalizedContactArea[0], normalizedContactArea[1],
            getRotationDegrees(event, pointerCoords), tiltDegrees
        ) != MoonBridge.LI_ERR_UNSUPPORTED
    }

    private fun trySendPenEvent(view: View, event: MotionEvent): Boolean {
        val eventType = getLiTouchTypeFromEvent(event)
        if (eventType < 0) return false

        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            var handledStylusEvent = false
            val sentAllSamples = visitMotionEventSamples(event.historySize, event.pointerCount) { pointerIndex, historyPosition ->
                val toolType = convertToolTypeToStylusToolType(event, pointerIndex)
                if (toolType == MoonBridge.LI_TOOL_TYPE_UNKNOWN) {
                    true
                } else {
                    handledStylusEvent = true
                    if (historyPosition == CURRENT_MOTION_SAMPLE && game.prefConfig.enableEnhancedTouch) {
                        nativeTouchPointerMap[event.getPointerId(pointerIndex)]?.updatePointerCoords(event, pointerIndex)
                    }
                    sendPenEventForPointer(view, event, eventType, toolType, pointerIndex, historyPosition)
                }
            }
            return sentAllSamples && handledStylusEvent
        } else if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            return game.conn?.sendPenEvent(
                MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, MoonBridge.LI_TOOL_TYPE_UNKNOWN, 0,
                0f, 0f, 0f, 0f, 0f,
                MoonBridge.LI_ROT_UNKNOWN, MoonBridge.LI_TILT_UNKNOWN
            ) != MoonBridge.LI_ERR_UNSUPPORTED
        } else {
            val toolType = convertToolTypeToStylusToolType(event, event.actionIndex)
            if (toolType == MoonBridge.LI_TOOL_TYPE_UNKNOWN) return false

            if (game.prefConfig.enableEnhancedTouch) {
                val actionIndex = event.actionIndex
                when (event.actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_DOWN, MotionEvent.ACTION_HOVER_ENTER -> {
                        val pointer = NativeTouchContext.Pointer(event)
                        nativeTouchPointerMap[pointer.pointerId] = pointer
                    }
                    MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_HOVER_EXIT -> {
                        nativeTouchPointerMap.remove(event.getPointerId(actionIndex))
                    }
                    MotionEvent.ACTION_HOVER_MOVE -> {
                        nativeTouchPointerMap[event.getPointerId(actionIndex)]?.updatePointerCoords(event, actionIndex)
                    }
                }
            }
            return sendPenEventForPointer(view, event, eventType, toolType, event.actionIndex)
        }
    }

    private fun sendTouchEventForPointer(view: View?, event: MotionEvent, eventType: Byte, pointerIndex: Int): Boolean {
        val normalizedCoords = getEnhancedPointerNormalizedXY(view, event, pointerIndex)
        val normalizedContactArea = getStreamViewNormalizedContactArea(event, pointerIndex)
        val result = game.conn?.sendTouchEvent(
            eventType, event.getPointerId(pointerIndex),
            normalizedCoords[0], normalizedCoords[1],
            getPressureOrDistance(event, pointerIndex),
            normalizedContactArea[0], normalizedContactArea[1],
            getRotationDegrees(event, pointerIndex)
        )
        return result != null && result != MoonBridge.LI_ERR_UNSUPPORTED
    }

    private fun trySendTouchEvent(view: View?, event: MotionEvent): Boolean {
        val eventType = getLiTouchTypeFromEvent(event)
        if (eventType < 0) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    nativeTouchPointerMap[event.getPointerId(i)]?.updatePointerCoords(event, i)
                    if (!sendTouchEventForPointer(view, event, eventType, i)) return false
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                val sendResult = game.conn?.sendTouchEvent(
                    MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0,
                    0f, 0f, 0f, 0f, 0f,
                    MoonBridge.LI_ROT_UNKNOWN
                )
                val result = sendResult != null && sendResult != MoonBridge.LI_ERR_UNSUPPORTED
                nativeTouchPointerMap.clear()
                return result
            }
            else -> {
                val actionIndex = event.actionIndex
                when (event.actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        if (event.pointerCount == game.prefConfig.nativeTouchFingersToToggleKeyboard) {
                            keyboardGestureDownTime = event.eventTime
                        }
                        enhancedTouchRouteOwner.currentPointerConfig()?.let { config ->
                            val pointer = NativeTouchContext.Pointer(event, config)
                            nativeTouchPointerMap[pointer.pointerId] = pointer
                        }
                    }

                    MotionEvent.ACTION_DOWN -> {
                        nativeTouchPointerMap.clear()
                        enhancedTouchRouteOwner.currentPointerConfig()?.let { config ->
                            val pointer = NativeTouchContext.Pointer(event, config)
                            nativeTouchPointerMap[pointer.pointerId] = pointer
                        }
                    }

                    MotionEvent.ACTION_UP -> {
                        if (takeKeyboardGesture(event)) {
                            game.toggleKeyboard()
                        }
                    }
                }
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP ||
                    event.actionMasked == MotionEvent.ACTION_UP
                ) {
                    nativeTouchPointerMap[event.getPointerId(actionIndex)]
                        ?.updatePointerCoords(event, actionIndex)
                }
                val result = sendTouchEventForPointer(view, event, eventType, actionIndex)
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP ||
                    event.actionMasked == MotionEvent.ACTION_UP
                ) {
                    nativeTouchPointerMap.remove(event.getPointerId(actionIndex))
                }
                return result
            }
        }
    }

    /**
     * Returns the enhanced coordinate for an active pointer when the enhanced
     * touch path owns it. Down/up events use the same coordinate source as move
     * events so a release cannot jump back to the raw touchscreen position.
     */
    private fun getEnhancedPointerNormalizedXY(
        view: View?,
        event: MotionEvent,
        pointerIndex: Int
    ): FloatArray {
        val pointer = nativeTouchPointerMap[event.getPointerId(pointerIndex)]
        if (pointer != null) {
            return getStreamViewRelativeNormalizedXY(
                view,
                pointer.getSelectedX(),
                pointer.getSelectedY()
            )
        }
        return getStreamViewRelativeNormalizedXY(view, event, pointerIndex)
    }

    /** Route of the current gesture over the screen DS5 pad. */
    private enum class Ds5Route { NONE, PAD, RESIZE, CANCELED }

    private var ds5Route = Ds5Route.NONE
    private var ds5ResizeEdges: TouchpadZoneGeometry.EdgeSet? = null
    private var ds5ResizePointerId = MotionEvent.INVALID_POINTER_ID
    private var ds5ResizeWorkingRect: TouchpadZoneGeometry.NormalizedRect? = null

    /** Phone input dimensions shared by external-display touch coordinates and edge bands. */
    private fun getExternalDisplayTouchSize(view: View?): Point {
        if (view != null && view.width > 0 && view.height > 0) return Point(view.width, view.height)
        return Point().also { game.windowManager.defaultDisplay.getRealSize(it) }
    }

    /** Half-width of the edge resize band, in content-normalized units. Capped at a
     *  quarter of the zone dimension so the interior stays usable as a pad. */
    private fun screenDs5ResizeBand(view: View?, axis: Int, zone: TouchpadZoneGeometry.NormalizedRect): Float {
        val size = if (game.externalDisplayManager?.isUsingExternalDisplay() == true) {
            getExternalDisplayTouchSize(view)
        } else {
            val content = game.activeStreamView ?: view ?: return 0f
            Point(content.width, content.height)
        }
        if (size.x <= 0 || size.y <= 0) return 0f
        val bandPx = SCREEN_DS5_RESIZE_BAND_DP * game.resources.displayMetrics.density
        val bandNormalized = if (axis == 0) bandPx / size.x else bandPx / size.y
        val zoneDimension = if (axis == 0) zone.width else zone.height
        return bandNormalized.coerceAtMost(zoneDimension * RESIZE_BAND_ZONE_FRACTION)
    }

    /**
     * Decide gesture ownership for the screen DS5 pad. The first finger decides for the
     * whole gesture (until every finger lifts), so pad contacts, zone resizing and the
     * surrounding multi-touch never split mid-gesture:
     * - on already-visible zone borders -> resize: flagged borders follow the finger
     * - inside the zone -> pad contacts
     * - outside -> falls through to the selected touch mode pipeline
     */
    private fun updateScreenDs5TouchpadGestureRoute(view: View?, event: MotionEvent, canStartRemote: Boolean) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finishScreenDs5Resize(persist = true)
                ds5Route = Ds5Route.NONE
                // Do not clamp a black-border DOWN into a DS5 pad on the edge.
                if (!canStartRemote || !game.prefConfig.screenDs5Touchpad ||
                    game.screenDs5TouchpadHostSupport == Game.ScreenDs5HostSupport.UNSUPPORTED
                ) {
                    return
                }
                val position = getStreamViewRelativeNormalizedXY(view, event, event.actionIndex)
                val zone = TouchpadZoneGeometry.parseZoneRect(
                    game.prefConfig.screenDs5TouchpadZoneRect
                )
                val edges = if (game.screenDs5Touchpad.overlay?.canStartResize() == true) {
                    TouchpadZoneGeometry.edgeHitTest(
                        zone, position[0], position[1],
                        screenDs5ResizeBand(view, 0, zone), screenDs5ResizeBand(view, 1, zone),
                    )
                } else null
                if (edges != null) {
                    applyScreenDs5ClickAction(view ?: game.streamView, screenDs5ClickGestureDetector.cancel())
                    ds5Route = Ds5Route.RESIZE
                    ds5ResizeEdges = edges
                    ds5ResizePointerId = event.getPointerId(event.actionIndex)
                    ds5ResizeWorkingRect = zone
                    game.screenDs5Touchpad.overlay?.setResizing(true)
                    return
                }
                if (TouchpadZoneGeometry.hitTest(zone, position[0], position[1])) {
                    ds5Route = Ds5Route.PAD
                } else {
                    applyScreenDs5ClickAction(view ?: game.streamView, screenDs5ClickGestureDetector.cancel())
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (ds5Route == Ds5Route.RESIZE &&
                    event.getPointerId(event.actionIndex) == ds5ResizePointerId
                ) {
                    // The resizing finger lifted: persist now, but keep RESIZE
                    // ownership until the gesture ends so leftover fingers (whose
                    // DOWN this route already consumed) never leak into the
                    // touch-mode pipeline without a matching DOWN.
                    finishScreenDs5Resize(persist = true)
                    ds5ResizePointerId = MotionEvent.INVALID_POINTER_ID
                }
            }
            // PAD gestures keep their route here so the final UP/CANCEL still
            // reaches the pad (contact release + tap-click) before clearing.
            // RESIZE keeps ownership too: its terminal UP/CANCEL is consumed and
            // finished inside handleScreenDs5Resize, after which it clears the
            // route itself.
        }
    }

    /** Drive the working zone from the resizing finger; consumes the gesture's
     *  terminal UP/CANCEL (persist on lift, discarded on cancel) and clears the
     *  route once the gesture ends. */
    private fun handleScreenDs5Resize(view: View?, event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val edges = ds5ResizeEdges ?: return
                val pointerIndex = event.findPointerIndex(ds5ResizePointerId)
                if (pointerIndex < 0) return
                val working = ds5ResizeWorkingRect ?: return
                val position = getStreamViewRelativeNormalizedXY(view, event, pointerIndex)
                val next = TouchpadZoneGeometry.resizeEdges(working, edges, position[0], position[1])
                if (next != working) {
                    ds5ResizeWorkingRect = next
                    game.screenDs5Touchpad.overlay?.setZoneRect(next)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                finishScreenDs5Resize(persist = event.actionMasked == MotionEvent.ACTION_UP)
                ds5Route = Ds5Route.NONE
            }
        }
    }

    private fun finishScreenDs5Resize(persist: Boolean) {
        if (ds5Route != Ds5Route.RESIZE) {
            ds5ResizeEdges = null
            return
        }
        val working = ds5ResizeWorkingRect
        if (persist && working != null) {
            game.screenDs5Touchpad.persistZoneRect(working)
            game.screenDs5Touchpad.overlay?.showZoneReveal()
        }
        // Discard a canceled preview and keep the outline aligned with hit-testing.
        game.screenDs5Touchpad.overlay?.setZoneRect(
            TouchpadZoneGeometry.parseZoneRect(game.prefConfig.screenDs5TouchpadZoneRect)
        )
        game.screenDs5Touchpad.overlay?.setResizing(false)
        ds5ResizeEdges = null
        ds5ResizePointerId = MotionEvent.INVALID_POINTER_ID
        ds5ResizeWorkingRect = null
    }

    /** Drop any in-flight screen DS5 gesture and clear pad state on the host. */
    fun cancelScreenDs5TouchpadGesture() {
        if (ds5Route == Ds5Route.RESIZE) {
            finishScreenDs5Resize(persist = false)
        }
        if (ds5Route != Ds5Route.NONE) ds5Route = Ds5Route.CANCELED
        screenDs5ClickGestureDetector.cancel()
        screenDs5PressurePointerId = MotionEvent.INVALID_POINTER_ID
        screenDs5PressureClickDetector.end()
        releaseScreenDs5Click()
        game.conn?.sendControllerTouchEvent(
            0, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0f, 0f, 0f
        )
        game.screenDs5Touchpad.overlay?.cancelAllContacts()
    }

    /** Forward touchscreen contacts through controller 0 as DualSense touchpad contacts. */
    private fun trySendScreenDs5TouchpadEvent(view: View?, event: MotionEvent): Boolean {
        val eventType = getLiTouchTypeFromEvent(event)
        if (eventType < 0 || eventType == MoonBridge.LI_TOUCH_EVENT_BUTTON_ONLY) return false

        fun sendPointer(pointerIndex: Int): Boolean {
            val position = getStreamViewRelativeNormalizedXY(view, event, pointerIndex)
            // Linux's DS5 backend currently uses pressure to distinguish contact/release.
            val pressure = when (eventType) {
                MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_MOVE -> 1f
                else -> 0f
            }
            val result = game.conn?.sendControllerTouchEvent(
                0, eventType, event.getPointerId(pointerIndex),
                position[0], position[1], pressure
            ) ?: return false
            val supported = result == 0
            noteScreenDs5HostSupport(result)
            if (supported) {
                game.screenDs5Touchpad.overlay?.updateContact(
                    eventType,
                    event.getPointerId(pointerIndex),
                    position[0],
                    position[1],
                )
            }
            return supported
        }

        val supported = when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> (0 until event.pointerCount).all(::sendPointer)
            MotionEvent.ACTION_CANCEL -> {
                val result = game.conn?.sendControllerTouchEvent(
                    0, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0f, 0f, 0f
                )
                if (result != null) {
                    noteScreenDs5HostSupport(result)
                }
                // Clear local feedback even if the send failed, so recorded contacts
                // don't linger on screen.
                game.screenDs5Touchpad.overlay?.cancelAllContacts()
                result == 0
            }
            else -> sendPointer(event.actionIndex)
        }
        if (supported || event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            updateScreenDs5TouchpadPress(view ?: game.streamView, event)
        }
        if (supported && event.actionMasked == MotionEvent.ACTION_DOWN) {
            // KEYBOARD_TAP/VIRTUAL_KEY map to the touch vibration channel; CLOCK_TICK and
            // CONTEXT_CLICK map to hardware feedback, which many ROMs ship disabled.
            (view ?: game.streamView).performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        return supported
    }

    /** Record the first definitive host answer for controller touch and surface a one-time hint. */
    private fun noteScreenDs5HostSupport(result: Int) {
        if (game.screenDs5TouchpadHostSupport != Game.ScreenDs5HostSupport.UNKNOWN) return
        when (result) {
            0 -> game.setScreenDs5TouchpadHostSupport(true)
            MoonBridge.LI_ERR_UNSUPPORTED -> {
                LimeLog.warning("ScreenDs5 pad: host rejected controller touch")
                game.setScreenDs5TouchpadHostSupport(false)
                Toast.makeText(
                    game,
                    R.string.toast_ds5_touchpad_unsupported,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun updateScreenDs5TouchpadPress(view: View, event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pointerId = event.getPointerId(event.actionIndex)
                screenDs5PressurePointerId = pointerId
                applyScreenDs5ClickAction(view, screenDs5ClickGestureDetector.onDown(
                    pointerId,
                    event.getX(event.actionIndex),
                    event.getY(event.actionIndex),
                    event.eventTime,
                    game.prefConfig.screenDs5SingleTapToClick,
                ))
                screenDs5PressureClickDetector.begin(
                    event.getPressure(event.actionIndex),
                    event.getSize(event.actionIndex),
                    event.isDeepPress(),
                )?.let { onFirmPressTransition(view, it) }
            }
            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = event.findPointerIndex(screenDs5PressurePointerId)
                if (pointerIndex >= 0) {
                    screenDs5ClickGestureDetector.onMove(
                        screenDs5PressurePointerId,
                        event.getX(pointerIndex),
                        event.getY(pointerIndex),
                    )
                }
                updateTrackedScreenPressure(event)?.let { onFirmPressTransition(view, it) }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                screenDs5ClickGestureDetector.onPointerDown()
                updateTrackedScreenPressure(event)?.let { onFirmPressTransition(view, it) }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == screenDs5PressurePointerId) {
                    screenDs5PressurePointerId = MotionEvent.INVALID_POINTER_ID
                    applyScreenDs5ClickAction(view, screenDs5ClickGestureDetector.onPointerUp(
                        event.getPointerId(event.actionIndex)
                    ))
                    screenDs5PressureClickDetector.end()?.let { onFirmPressTransition(view, it) }
                } else {
                    updateTrackedScreenPressure(event)?.let { onFirmPressTransition(view, it) }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (event.flags and MotionEvent.FLAG_CANCELED != 0) {
                    // A system-canceled final lift (palm rejection etc.) must not tap-click.
                    screenDs5ClickGestureDetector.cancel()
                    releaseScreenDs5Click()
                    screenDs5PressurePointerId = MotionEvent.INVALID_POINTER_ID
                    screenDs5PressureClickDetector.end()?.let { onFirmPressTransition(view, it) }
                    return
                }
                screenDs5PressurePointerId = MotionEvent.INVALID_POINTER_ID
                screenDs5PressureClickDetector.end()?.let { onFirmPressTransition(view, it) }
                applyScreenDs5ClickAction(view, screenDs5ClickGestureDetector.onUp(
                    event.getPointerId(event.actionIndex),
                    event.getX(event.actionIndex),
                    event.getY(event.actionIndex),
                    event.eventTime,
                ))
            }
            MotionEvent.ACTION_CANCEL -> {
                screenDs5ClickGestureDetector.cancel()
                releaseScreenDs5Click()
                screenDs5PressurePointerId = MotionEvent.INVALID_POINTER_ID
                screenDs5PressureClickDetector.end()?.let { onFirmPressTransition(view, it) }
            }
        }
    }

    private fun onFirmPressTransition(view: View, pressed: Boolean) {
        applyScreenDs5ClickAction(view, screenDs5ClickGestureDetector.onPressureChanged(pressed))
    }

    private fun applyScreenDs5ClickAction(view: View, action: ScreenDs5ClickGestureDetector.Action) {
        when (action) {
            ScreenDs5ClickGestureDetector.Action.PRESS -> pressScreenDs5Click(view, autoRelease = false)
            ScreenDs5ClickGestureDetector.Action.RELEASE -> releaseScreenDs5Click()
            ScreenDs5ClickGestureDetector.Action.TAP -> pressScreenDs5Click(view, autoRelease = true)
            ScreenDs5ClickGestureDetector.Action.NONE -> {}
        }
    }

    /** Single owner of the clickpad button state shared by tap and firm-press triggers. */
    private fun pressScreenDs5Click(view: View, autoRelease: Boolean) {
        releaseScreenDs5Click()
        game.controllerHandler.setScreenDs5TouchpadPressed(true)
        game.screenDs5Touchpad.overlay?.setPadPressed(true)
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (autoRelease) {
            screenDs5ClickReleaseCallback = Runnable {
                screenDs5ClickReleaseCallback = null
                releaseScreenDs5Click()
            }.also { screenDs5ClickHandler.postDelayed(it, SCREEN_DS5_CLICK_RELEASE_MS) }
        }
    }

    private fun releaseScreenDs5Click() {
        screenDs5ClickReleaseCallback?.let { screenDs5ClickHandler.removeCallbacks(it) }
        screenDs5ClickReleaseCallback = null
        game.controllerHandler.setScreenDs5TouchpadPressed(false)
        game.screenDs5Touchpad.overlay?.setPadPressed(false)
    }

    private fun updateTrackedScreenPressure(event: MotionEvent): Boolean? {
        val pointerIndex = event.findPointerIndex(screenDs5PressurePointerId)
        if (pointerIndex < 0) return screenDs5PressureClickDetector.end()
        return screenDs5PressureClickDetector.update(
            event.getPressure(pointerIndex),
            event.getSize(pointerIndex),
            event.isDeepPress(),
        )
    }

    private fun MotionEvent.isDeepPress(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            classification == MotionEvent.CLASSIFICATION_DEEP_PRESS

    private fun takeKeyboardGesture(event: MotionEvent): Boolean {
        val downTime = keyboardGestureDownTime ?: return false
        keyboardGestureDownTime = null
        return game.prefConfig.nativeTouchFingersToToggleKeyboard > 0 &&
            event.eventTime - downTime in 0 until MULTI_FINGER_TAP_THRESHOLD &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                (event.flags and MotionEvent.FLAG_CANCELED) == 0)
    }

    // ---- 坐标归一化 ----

    private fun getNormalizedCoordinates(
        eventView: View?, rawX: Float, rawY: Float, relativeInput: Boolean = false
    ): FloatArray {
        val stream = game.activeStreamView ?: return floatArrayOf(rawX, rawY)
        if (relativeInput && game.externalDisplayManager?.isUsingExternalDisplay() != true) {
            // Touchpad deltas are measured in screen pixels. Zooming the video
            // must not change pointer speed or clamp motion at the video edge.
            return if (eventView == stream) floatArrayOf(rawX * stream.scaleX, rawY * stream.scaleY)
                else floatArrayOf(rawX, rawY)
        }
        val normalized = getStreamViewRelativeNormalizedXY(eventView, rawX, rawY)
        return floatArrayOf(normalized[0] * stream.width, normalized[1] * stream.height)
    }

    // ---- 工具方法 ----

    /** Recognize right-click before either native touch or mouse contexts handle a release. */
    private fun handleTwoFingerTap(view: View?, event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            twoFingerTapConsumed = false
            twoFingerTapPending = false
            twoFingerMoved = false
            keyboardGestureDownTime = null
        }
        if (twoFingerTapConsumed) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount != 2) {
                    twoFingerTapPending = false
                    twoFingerMoved = true
                } else if (!twoFingerMoved) {
                    twoFingerDownTime = event.eventTime
                    twoFingerTapPending = true
                    for (i in 0..1) {
                        twoFingerIds[i] = event.getPointerId(i)
                        val coords = getNormalizedCoordinates(view, event.getX(i), event.getY(i), true)
                        twoFingerStartX[i] = coords[0]
                        twoFingerStartY[i] = coords[1]
                        twoFingerPreviousX[i] = coords[0]
                        twoFingerPreviousY[i] = coords[1]
                        twoFingerDistance[i] = 0f
                    }
                }
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_UP -> {
                if (!twoFingerTapPending) return false
                for (sample in 0..event.historySize) {
                    for (i in 0..1) {
                        val index = event.findPointerIndex(twoFingerIds[i])
                        if (index < 0) {
                            twoFingerMoved = true
                            continue
                        }
                        val historical = sample < event.historySize
                        val x = if (historical) event.getHistoricalX(index, sample) else event.getX(index)
                        val y = if (historical) event.getHistoricalY(index, sample) else event.getY(index)
                        val coords = getNormalizedCoordinates(view, x, y, true)
                        val dx = coords[0] - twoFingerStartX[i]
                        val dy = coords[1] - twoFingerStartY[i]
                        val stepX = coords[0] - twoFingerPreviousX[i]
                        val stepY = coords[1] - twoFingerPreviousY[i]
                        twoFingerDistance[i] += sqrt(stepX * stepX + stepY * stepY)
                        twoFingerPreviousX[i] = coords[0]
                        twoFingerPreviousY[i] = coords[1]
                        if (dx * dx + dy * dy > TWO_FINGER_MOVE_THRESHOLD * TWO_FINGER_MOVE_THRESHOLD ||
                            twoFingerDistance[i] > TWO_FINGER_MOVE_THRESHOLD) twoFingerMoved = true
                    }
                }
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                    val tap = !twoFingerMoved && event.pointerCount == 2 &&
                        event.eventTime - twoFingerDownTime < TWO_FINGER_TAP_THRESHOLD &&
                        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                            (event.flags and MotionEvent.FLAG_CANCELED) == 0)
                    twoFingerTapPending = false
                    twoFingerMoved = true
                    if (tap) {
                        val coords = getNormalizedCoordinates(view, event.getX(0), event.getY(0))
                        cancelRemoteTouchGesture()
                        twoFingerTapConsumed = true
                        if (!game.isMouseMoveOnlyEnabled) {
                            if (!game.prefConfig.touchscreenTrackpad) {
                                val stream = game.activeStreamView ?: game.streamView
                                game.conn?.sendMousePosition(coords[0].toInt().toShort(), coords[1].toInt().toShort(),
                                    stream.width.toShort(), stream.height.toShort())
                            }
                            game.conn?.sendMouseButtonDown(MouseButtonPacket.BUTTON_RIGHT)
                            game.conn?.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT)
                        }
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                twoFingerTapPending = false
                twoFingerMoved = true
            }
        }
        return false
    }

    private fun routePanZoomTouch(
        view: View?, event: MotionEvent, zoomEnabled: Boolean, canStartRemote: Boolean
    ): PanZoomTouchRouter.Route {
        val observeTransform = zoomEnabled && panZoomTouchRouter.canObservePinch(event.actionMasked)
        // The handler claims only the pan gesture assigned to this mode, or a pinch.
        val route = panZoomTouchRouter.route(event.actionMasked, zoomEnabled, canStartRemote)
        val transformDetected = observeTransform &&
            game.panZoomHandler.handleTouchEvent(view, event,
                onPointHold = { startPointDrag() },
                onTransformClaimed = { panZoomTouchRouter.claimTransform() })
        return if (transformDetected) PanZoomTouchRouter.Route.TRANSFORM else route
    }

    private fun startPointDrag(): Boolean {
        val down = pendingPointDown ?: return false
        val context = touchContextMap[0] ?: return false
        if (!game.grabbedInput) return false
        val view = pendingPointView
        val coords = getNormalizedCoordinates(view, down.x, down.y)
        context.setPointerCount(1)
        context.touchDownEvent(coords[0].toInt(), coords[1].toInt(), down.eventTime, true)
        if (context is AbsoluteTouchContext) context.startDrag()
        showTouchCursorForFinger(down, 0, coords)
        clearPendingPointDown()
        twoFingerTapPending = false
        twoFingerMoved = true
        keyboardGestureDownTime = null
        (view ?: game.streamView).performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        return true
    }

    private fun cancelRemoteTouchGesture() {
        clearPendingPointDown()
        clearPendingNativeDowns()
        for (contexts in arrayOf(absoluteTouchContextMap, relativeTouchContextMap)) {
            for (context in contexts) {
                if (context is RelativeTouchContext) context.cancelForModeChange() else context?.cancelTouch()
                context?.setPointerCount(0)
            }
        }
        if (enhancedTouchRouteOwner.ownsContinuation() && nativeTouchPointerMap.isNotEmpty()) {
            game.conn?.sendTouchEvent(MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0,
                0f, 0f, 0f, 0f, 0f, MoonBridge.LI_ROT_UNKNOWN)
        }
        enhancedTouchRouteOwner.finish()
        nativeTouchPointerMap.clear()
        twoFingerTapPending = false
        twoFingerMoved = false
        twoFingerTapConsumed = false
        keyboardGestureDownTime = null
    }

    private fun clearPendingPointDown() {
        pendingPointDown?.recycle()
        pendingPointDown = null
        pendingPointView = null
    }

    private fun clearPendingNativeDowns() {
        pendingNativeSecondDown?.recycle()
        pendingNativeFirstPointer = null
        pendingNativeSecondDown = null
        pendingNativeView = null
    }

    /** Keep native host long-press recognition out of the local two-finger hold window. */
    private fun deferNativeHold(view: View?, event: MotionEvent): Boolean {
        val secondDown = pendingNativeSecondDown
        if (secondDown != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (game.panZoomHandler.isWaitingForTwoFingerHold()) return true
                    // Early movement belongs to the host. Recreate both contacts before
                    // forwarding its historical/current samples, using the captured zone config.
                    pendingNativeFirstPointer?.let { pointer ->
                        nativeTouchPointerMap[pointer.pointerId] = pointer
                        sendTouchEventForPointer(pendingNativeView, secondDown, MoonBridge.LI_TOUCH_EVENT_DOWN, 0)
                    }
                    trySendTouchEvent(pendingNativeView, secondDown)
                    twoFingerTapPending = false
                    twoFingerMoved = true
                    clearPendingNativeDowns()
                    return false
                }
                MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    clearPendingNativeDowns()
                    enhancedTouchRouteOwner.finish()
                    twoFingerTapConsumed = true
                    return true
                }
                else -> return true
            }
        }
        if (!enhancedTouchRouteOwner.ownsContinuation() ||
            event.actionMasked != MotionEvent.ACTION_POINTER_DOWN || event.pointerCount != 2 ||
            !game.panZoomHandler.isWaitingForTwoFingerHold()) return false
        val pointer = nativeTouchPointerMap[event.getPointerId(0)] ?: return false
        pointer.updatePointerCoords(event, 0)
        pendingNativeFirstPointer = pointer
        pendingNativeSecondDown = MotionEvent.obtain(event)
        pendingNativeView = view
        game.conn?.sendTouchEvent(MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0,
            0f, 0f, 0f, 0f, 0f, MoonBridge.LI_ROT_UNKNOWN)
        nativeTouchPointerMap.clear()
        return true
    }

    private fun deferPointClick(view: View?, event: MotionEvent, zoomEnabled: Boolean): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && zoomEnabled &&
            !game.prefConfig.touchscreenTrackpad && !game.prefConfig.enableEnhancedTouch) {
            clearPendingPointDown()
            pendingPointDown = MotionEvent.obtain(event)
            pendingPointView = view
            return true
        }
        val down = pendingPointDown ?: return false
        if (event.actionMasked == MotionEvent.ACTION_MOVE) return true
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            // A tap needs its original DOWN; a second finger needs the usual scroll context.
            // A stationary hold is dispatched by startPointDrag(); short taps
            // and two-finger scrolling still use the original mouse contexts.
            val coords = getNormalizedCoordinates(pendingPointView, down.x, down.y)
            val context = touchContextMap[0]
            context?.setPointerCount(1)
            keyboardGestureDownTime = null
            context?.touchDownEvent(coords[0].toInt(), coords[1].toInt(), down.eventTime, true)
        }
        clearPendingPointDown()
        return false
    }

    fun cancelTouchGestureForViewportChange() {
        panZoomTouchRouter.cancel()
        game.panZoomHandler.cancelTouchGesture()
    }

    private fun showTouchCursorForFinger(
        event: MotionEvent,
        actionIndex: Int,
        coords: FloatArray
    ) {
        if (event.getToolType(actionIndex) != MotionEvent.TOOL_TYPE_FINGER) return
        if (game.absoluteMouseLocked) {
            val target = game.activeStreamView ?: return
            // Trackpad contacts are relative: their screen coordinates are not the desktop position.
            if (!game.prefConfig.touchscreenTrackpad) {
                desktopMousePosition.remember(coords[0], coords[1], target.width, target.height)
            }
            showLockedMousePosition()
            return
        }
        if (!game.cursorVisible) return
        game.cursorServiceManager.showTouchCursorAt(coords[0], coords[1])
    }

    private fun logIgnoredStylusBranchToolType(event: MotionEvent, pointerIndex: Int, phase: String) {
        LimeLog.warning(
            "Ignoring non-stylus tool type in stylus branch: phase=$phase" +
                ", toolType=${event.getToolType(pointerIndex)}" +
                ", source=${event.source}" +
                ", action=${event.actionMasked}"
        )
    }

    private fun eventHasStylusTool(event: MotionEvent): Boolean =
        containsStylusTool(event.pointerCount) { event.getToolType(it) }

    fun getRelativeTouchContextMap(): Array<RelativeTouchContext?> =
        Array(relativeTouchContextMap.size) { i ->
            relativeTouchContextMap[i] as? RelativeTouchContext
        }

    fun setTouchMode(enableRelativeTouch: Boolean) {
        cancelTouchGestureForViewportChange()
        game.panZoomHandler.cancelTouchGesture()
        if (ds5Route != Ds5Route.NONE) {
            cancelScreenDs5TouchpadGesture()
        } else {
            // A completed first tap can still be waiting for its second contact.
            screenDs5ClickGestureDetector.cancel()
        }
        game.prefConfig.touchscreenTrackpad = enableRelativeTouch
        if (enableRelativeTouch) game.prefConfig.enableNativeMousePointer = false
        touchContextMap = if (enableRelativeTouch) relativeTouchContextMap else absoluteTouchContextMap
        game.cursorServiceManager.refreshCursorMode()
    }

    fun setEnhancedTouch(enableRelativeTouch: Boolean) {
        cancelTouchGestureForViewportChange()
        game.panZoomHandler.cancelTouchGesture()
        game.prefConfig.enableEnhancedTouch = enableRelativeTouch
        if (game.prefConfig.enableEnhancedTouch) {
            game.prefConfig.enableNativeMousePointer = false
        }
    }

    private fun scaleRelativeTouchpadDelta(event: MotionEvent, deltaX: Float, deltaY: Float): Pair<Short, Short> {
        if ((event.source and InputDevice.SOURCE_TOUCHPAD) != InputDevice.SOURCE_TOUCHPAD) {
            relativeTouchpadRemainderX = 0f
            relativeTouchpadRemainderY = 0f
            return deltaX.toInt().toShort() to deltaY.toInt().toShort()
        }

        val speedPercent = game.prefConfig.hardwareTouchpadPointerSpeedPercent
        val (scaledX, remainderX) = TouchpadPointerSpeed.scaleRelativeDelta(
            deltaX,
            relativeTouchpadRemainderX,
            speedPercent
        )
        val (scaledY, remainderY) = TouchpadPointerSpeed.scaleRelativeDelta(
            deltaY,
            relativeTouchpadRemainderY,
            speedPercent
        )
        relativeTouchpadRemainderX = remainderX
        relativeTouchpadRemainderY = remainderY
        return scaledX.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort() to
            scaledY.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }

    @RequiresApi(34)
    private fun handleSystemTouchpadScroll(view: View?, event: MotionEvent) {
        val ownsContacts = hardwareTouchpadGesture.ownsContacts(event.deviceId)
        if (event.actionMasked != MotionEvent.ACTION_MOVE || ownsContacts) {
            systemScrollX.reset()
            systemScrollY.reset()
            if (!ownsContacts && event.actionMasked == MotionEvent.ACTION_SCROLL) {
                sendMouseScroll(event)
            }
            return
        }
        val conn = game.conn ?: return
        val config = ViewConfiguration.get(view?.context ?: game)
        // Gesture distances are in display pixels. One wheel notch is 120 units;
        // positive vertical wheel movement scrolls up, positive horizontal scrolls right.
        val xUnits = 120.0 / config.scaledHorizontalScrollFactor
        val yUnits = -120.0 / config.scaledVerticalScrollFactor
        val xAxis = MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE
        val yAxis = MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE
        for (i in 0 until event.historySize) {
            systemScrollX.sendWheelUnits(event.getHistoricalAxisValue(xAxis, 0, i) * xUnits, conn::sendMouseHighResHScroll)
            systemScrollY.sendWheelUnits(event.getHistoricalAxisValue(yAxis, 0, i) * yUnits, conn::sendMouseHighResScroll)
        }
        systemScrollX.sendWheelUnits(event.getAxisValue(xAxis) * xUnits, conn::sendMouseHighResHScroll)
        systemScrollY.sendWheelUnits(event.getAxisValue(yAxis) * yUnits, conn::sendMouseHighResScroll)
    }

    private fun sendMouseScroll(event: MotionEvent) {
        game.conn?.sendMouseHighResScroll((event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 120).toInt().toShort())
        game.conn?.sendMouseHighResHScroll((event.getAxisValue(MotionEvent.AXIS_HSCROLL) * 120).toInt().toShort())
    }

    fun cancelNonRootTouchpad() {
        systemScrollX.reset()
        systemScrollY.reset()
        hardwareTouchpadGesture.cancel { nonRootTouchpadHandler.cancelAll(game.conn) }
    }

    private fun updateLockedMousePosition(event: MotionEvent) {
        val target = game.activeStreamView ?: return
        if (target.width <= 1 || target.height <= 1) return
        val correction = game.prefConfig.mouseAxisCorrection
        // Touchpad counts follow the hardware touchpad speed; mouse counts are sent as reported.
        val speedPercent = if (event.isFromSource(InputDevice.SOURCE_TOUCHPAD)) {
            game.prefConfig.hardwareTouchpadPointerSpeedPercent
        } else PreferenceConfiguration.DEFAULT_HARDWARE_TOUCHPAD_POINTER_SPEED
        // Clamp every sample in order. Summing first would drop a reversal after an edge hit.
        game.inputCaptureProvider.getRelativeAxisSamples(event).forEach { (rawDx, rawDy) ->
            val (dx, dy) = correction.apply(
                TouchpadPointerSpeed.scaleFractionalDelta(rawDx, speedPercent),
                TouchpadPointerSpeed.scaleFractionalDelta(rawDy, speedPercent)
            )
            desktopMousePosition.move(dx, dy, target.width, target.height)
        }
        val x = desktopMousePosition.pixelX(target.width)
        val y = desktopMousePosition.pixelY(target.height)
        game.cursorServiceManager.positionDesktopCursor(x, y)
        game.conn?.sendMousePosition(x.toShort(), y.toShort(), target.width.toShort(), target.height.toShort())
    }

    internal fun showLockedMousePosition() {
        val target = game.activeStreamView ?: return
        game.cursorServiceManager.positionDesktopCursor(
            desktopMousePosition.pixelX(target.width), desktopMousePosition.pixelY(target.height)
        )
    }

    internal fun releaseDesktopMouseButtons() {
        if (lastButtonState and MotionEvent.BUTTON_PRIMARY != 0) game.conn?.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT)
        if (lastButtonState and MotionEvent.BUTTON_SECONDARY != 0) game.conn?.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT)
        if (lastButtonState and MotionEvent.BUTTON_TERTIARY != 0) game.conn?.sendMouseButtonUp(MouseButtonPacket.BUTTON_MIDDLE)
        lastButtonState = 0
        absolutePointerButtons.update(0, allowNewPresses = false)
        navigationButtons.releaseAll()
    }

    fun releaseMouseNavigationButtons() {
        navigationButtons.releaseAll()
    }

    /**
     * 初始化触控上下文（由 Game 在 onCreate / prepareConnection 中调用）
     */
    fun initTouchContexts(conn: NvConnection, streamView: StreamView, prefConfig: PreferenceConfiguration) {
        desktopMousePosition = DesktopMousePosition()
        keyboardGestureDownTime = null
        // Contact ownership and the negotiated touchpad protocol belong to this connection.
        hardwareTouchpadGesture = HardwareTouchpadGesture()
        nonRootTouchpadHandler = NonRootTouchpadHandler { game.prefConfig.hardwareTouchpadPointerSpeedPercent }
        systemScrollX.reset()
        systemScrollY.reset()
        for (i in 0 until TOUCH_CONTEXT_LENGTH) {
            absoluteTouchContextMap[i] = AbsoluteTouchContext(conn, i, streamView)
            relativeTouchContextMap[i] = RelativeTouchContext(conn, i, streamView, prefConfig)
        }
        touchContextMap = if (!prefConfig.touchscreenTrackpad) absoluteTouchContextMap else relativeTouchContextMap
        game.touchpadInputSettings.apply()
    }

    companion object {
        const val TOUCH_CONTEXT_LENGTH = 2
        private const val TWO_FINGER_TAP_THRESHOLD = 250L
        private const val TWO_FINGER_MOVE_THRESHOLD = 40f
        // Matches the verified HarmonyOS DS5 touchpad behavior (24vp tap slop,
        // 50ms clickpad hold).
        private const val SCREEN_DS5_TAP_MOVEMENT_DP = 24f
        private const val SCREEN_DS5_CLICK_RELEASE_MS = 50L
        private const val SCREEN_DS5_RESIZE_BAND_DP = 24f
        private const val RESIZE_BAND_ZONE_FRACTION = 0.25f
        private const val STYLUS_DOWN_DEAD_ZONE_DELAY = 100L
        private const val STYLUS_DOWN_DEAD_ZONE_RADIUS = 20f
        private const val STYLUS_UP_DEAD_ZONE_DELAY = 150L
        private const val STYLUS_UP_DEAD_ZONE_RADIUS = 50f
        private const val MULTI_FINGER_TAP_THRESHOLD = 300L

        private fun normalizeValueInRange(value: Float, range: InputDevice.MotionRange): Float =
            (value - range.min) / range.range

        private fun getPressureOrDistance(event: MotionEvent, pointerIndex: Int): Float {
            return when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_EXIT -> {
                    val dev = event.device
                    if (dev != null) {
                        val distanceRange = dev.getMotionRange(MotionEvent.AXIS_DISTANCE, event.source)
                        if (distanceRange != null) {
                            return normalizeValueInRange(event.getAxisValue(MotionEvent.AXIS_DISTANCE, pointerIndex), distanceRange)
                        }
                    }
                    0f
                }
                else -> event.getPressure(pointerIndex)
            }
        }

        private fun getRotationDegrees(event: MotionEvent, pointerIndex: Int): Short {
            val dev = event.device
            if (dev?.getMotionRange(MotionEvent.AXIS_ORIENTATION, event.source) != null) {
                var rotationDegrees = Math.toDegrees(event.getOrientation(pointerIndex).toDouble()).toInt().toShort()
                if (rotationDegrees < 0) rotationDegrees = (rotationDegrees + 360).toShort()
                return rotationDegrees
            }
            return MoonBridge.LI_ROT_UNKNOWN
        }

        private fun polarToCartesian(r: Float, theta: Float): FloatArray =
            floatArrayOf((r * cos(theta)), (r * sin(theta)))

        private fun cartesianToR(point: FloatArray): Float =
            sqrt(point[0].pow(2) + point[1].pow(2))

        private fun convertToolTypeToStylusToolType(event: MotionEvent, pointerIndex: Int): Byte =
            when (event.getToolType(pointerIndex)) {
                MotionEvent.TOOL_TYPE_ERASER -> MoonBridge.LI_TOOL_TYPE_ERASER
                MotionEvent.TOOL_TYPE_STYLUS -> MoonBridge.LI_TOOL_TYPE_PEN
                else -> MoonBridge.LI_TOOL_TYPE_UNKNOWN
            }
    }
}
