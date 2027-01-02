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
import com.limelight.binding.input.PanZoomTouchCancellation
import com.limelight.binding.input.StylusInterceptResult
import com.limelight.binding.input.StylusMappingController
import com.limelight.binding.input.StylusMappingMode
import com.limelight.binding.input.computePanZoomTouchCancellation
import com.limelight.binding.input.dispatchFilteredFingerEvent
import com.limelight.binding.input.touch.AbsoluteTouchContext
import com.limelight.binding.input.touch.EnhancedTouchGestureRouteOwner
import com.limelight.binding.input.touch.NativeTouchContext
import com.limelight.binding.input.touch.RelativeTouchContext
import com.limelight.binding.input.touch.TouchContext
import com.limelight.binding.input.touch.ThreeFingerPanZoomGesture
import com.limelight.binding.input.touch.TouchpadScrollScaler
import com.limelight.binding.input.touchpad.NonRootTouchpadHandler
import com.limelight.binding.input.touchpad.HardwareTouchpadGesture
import com.limelight.binding.input.touchpad.TouchpadPointerSpeed
import com.limelight.binding.input.touchpad.TouchpadRole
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

internal class PointerButton(private val send: (Boolean) -> Unit) {
    private val pointers = mutableSetOf<Int>()
    private val toolTips = mutableSetOf<Int>()
    private val touches = mutableSetOf<Any>()
    private var touchpad = false
    private var pendingTap: Runnable? = null
    private var down = false

    fun tap() {
        if (down) return
        send(true)
        send(false)
    }

    fun beginTimedTap(): Runnable? {
        if (down) return null
        val release = object : Runnable {
            override fun run() {
                if (pendingTap !== this) return
                pendingTap = null
                sync()
            }
        }
        pendingTap = release
        sync()
        return release
    }

    fun updateTouchpad(held: Boolean) {
        touchpad = held
        sync()
    }

    fun isPointerHeld(deviceId: Int) = deviceId in pointers

    fun updatePointer(deviceId: Int, held: Boolean, tip: Boolean? = null) {
        if (held) pointers.add(deviceId) else pointers.remove(deviceId)
        if (tip == true) toolTips.add(deviceId) else if (tip == false) toolTips.remove(deviceId)
        sync()
    }

    fun updateTouch(source: Any, held: Boolean) {
        if (held) touches.add(source) else touches.remove(source)
        sync()
    }

    fun releasePointers() {
        pointers.clear()
        toolTips.clear()
        touches.clear()
        pendingTap = null
        sync()
    }

    private fun sync() {
        val held = touchpad || pendingTap != null || pointers.isNotEmpty() || toolTips.isNotEmpty() || touches.isNotEmpty()
        if (held == down) return
        down = held
        send(held)
    }
}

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

internal fun normalizeStreamPosition(
    x: Float, y: Float, offsetX: Float, offsetY: Float,
    scaleX: Float, scaleY: Float, width: Int, height: Int
): FloatArray {
    if (scaleX == 0f || scaleY == 0f || width <= 0 || height <= 0) return floatArrayOf(0f, 0f)
    return floatArrayOf(
        ((x - offsetX) / scaleX / width).coerceIn(0f, 1f),
        ((y - offsetY) / scaleY / height).coerceIn(0f, 1f)
    )
}

internal fun scalePositionBetweenViewports(
    x: Float,
    y: Float,
    sourceWidth: Int,
    sourceHeight: Int,
    targetWidth: Int,
    targetHeight: Int
): FloatArray {
    if (sourceWidth <= 0 || sourceHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) {
        return floatArrayOf(0f, 0f)
    }
    return floatArrayOf(
        x * targetWidth / sourceWidth,
        y * targetHeight / sourceHeight
    )
}

internal fun isPointInsideTransformedStream(
    x: Float,
    y: Float,
    streamLeft: Float,
    streamTop: Float,
    scaleX: Float,
    scaleY: Float,
    streamWidth: Int,
    streamHeight: Int,
    edgeTolerancePx: Float = 0f
): Boolean {
    if (streamWidth <= 0 || streamHeight <= 0 ||
        !x.isFinite() || !y.isFinite() ||
        !streamLeft.isFinite() || !streamTop.isFinite() ||
        !scaleX.isFinite() || !scaleY.isFinite() || scaleX <= 0f || scaleY <= 0f ||
        !edgeTolerancePx.isFinite() || edgeTolerancePx < 0f
    ) {
        return false
    }

    val renderedWidth = streamWidth * scaleX
    val renderedHeight = streamHeight * scaleY
    return x in (streamLeft - edgeTolerancePx)..(streamLeft + renderedWidth + edgeTolerancePx) &&
        y in (streamTop - edgeTolerancePx)..(streamTop + renderedHeight + edgeTolerancePx)
}

internal fun shouldSuppressAbsoluteTouchOutsideStream(
    isTouchscreenInput: Boolean,
    isTrackpadMode: Boolean,
    touchOutsideStream: Boolean,
    localInputOwnsTouch: Boolean
): Boolean = isTouchscreenInput && !isTrackpadMode && !localInputOwnsTouch && touchOutsideStream

internal fun shouldSendTouchPositionForWheelScroll(
    usesInternalStreamTransform: Boolean,
    touchInsideStream: Boolean
): Boolean = !usesInternalStreamTransform || touchInsideStream

internal data class OutsideStreamTouchDecision(
    val shouldSuppress: Boolean,
    val suppressionStarted: Boolean
)

internal class OutsideStreamTouchSequenceGuard {
    private var suppressingSequence = false

    fun beginSequence() {
        suppressingSequence = false
    }

    fun evaluate(
        actionMasked: Int,
        boundsCheckEnabled: Boolean,
        touchOutsideStream: Boolean
    ): OutsideStreamTouchDecision {
        if (actionMasked == MotionEvent.ACTION_DOWN) beginSequence()

        val wasSuppressing = suppressingSequence
        if (boundsCheckEnabled && touchOutsideStream) suppressingSequence = true
        val decision = OutsideStreamTouchDecision(
            shouldSuppress = suppressingSequence,
            suppressionStarted = !wasSuppressing && suppressingSequence
        )

        if (actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_CANCEL) {
            suppressingSequence = false
        }
        return decision
    }
}

internal inline fun hasOutsideMotionEventSample(
    historySize: Int,
    pointerCount: Int,
    isOutside: (pointerIndex: Int, historyPosition: Int) -> Boolean
): Boolean {
    var foundOutsideSample = false
    visitMotionEventSamples(historySize, pointerCount) { pointerIndex, historyPosition ->
        if (isOutside(pointerIndex, historyPosition)) {
            foundOutsideSample = true
            false
        } else {
            true
        }
    }
    return foundOutsideSample
}

/** Tracks only the secondary touchscreen contact used for absolute-mode two-finger scrolling. */
internal class SecondaryTouchScrollTracker {
    private var lastY: Float? = null

    fun reset() {
        lastY = null
    }

    fun begin(y: Float) {
        lastY = y
    }

    fun move(
        historySize: Int,
        historicalY: (Int) -> Float,
        currentY: Float,
        emitScroll: Boolean,
        sendScroll: (Float) -> Unit
    ) {
        for (historyPosition in 0 until historySize) {
            update(historicalY(historyPosition), emitScroll, sendScroll)
        }
        update(currentY, emitScroll, sendScroll)
    }

    private fun update(y: Float, emitScroll: Boolean, sendScroll: (Float) -> Unit) {
        val previousY = lastY
        if (previousY != null && emitScroll) sendScroll(y - previousY)
        lastY = y
    }
}

internal fun routeLocalGestureBeforeOutsideStreamSuppression(
    shouldSuppressOutsideStreamTouch: Boolean,
    tryStartLocalGesture: () -> Boolean,
    suppressTouchSequence: () -> Unit
): Boolean {
    if (tryStartLocalGesture()) return true
    if (!shouldSuppressOutsideStreamTouch) return false
    suppressTouchSequence()
    return true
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
    private val leftButton = PointerButton { sendMouseButton(MouseButtonPacket.BUTTON_LEFT, it) }
    private val rightButton = PointerButton { sendMouseButton(MouseButtonPacket.BUTTON_RIGHT, it) }
    private val middleButton = PointerButton { sendMouseButton(MouseButtonPacket.BUTTON_MIDDLE, it) }
    private var desktopMousePosition = DesktopMousePosition()
    private val navigationButtons = MouseNavigationButtons(::sendMouseButton)
    private var keyboardGestureDownTime: Long? = null

    // 双指右键检测
    private var twoFingerDownTime = 0L
    private var firstFingerUpTime = 0L
    private var twoFingerTapPending = false
    private var twoFingerMoved = false
    private var twoFingerStartX = 0f
    private var twoFingerStartY = 0f

    private val threeFingerPanZoom = ThreeFingerPanZoomGesture(
        movementThreshold = ViewConfiguration.get(game).scaledTouchSlop.toFloat(),
        cancelHostTouches = ::cancelTouchesForPanZoom,
        panZoom = { game.panZoomHandler.handleTouchEvent(it) },
        toggleKeyboard = { game.toggleKeyboard() }
    )

    private var lastAbsTouchUpTime = 0L
    private var lastAbsTouchDownTime = 0L
    private var lastAbsTouchUpX = 0f
    private var lastAbsTouchUpY = 0f
    private var lastAbsTouchDownX = 0f
    private var lastAbsTouchDownY = 0f

    val nativeTouchPointerMap = HashMap<Int, NativeTouchContext.Pointer>()
    private val enhancedTouchRouteOwner = EnhancedTouchGestureRouteOwner()

    // 华为鼠标滚轮/中键模拟
    private var fakeScrollInitialY = -1f
    private var scrollTotal = 0f
    var lastMouseHoverTime = 0L          // 键盘处理也会读
    private var waitRelease = false
    private var detectScrolling = false
    private val outsideStreamTouchSequenceGuard = OutsideStreamTouchSequenceGuard()
    private val outsideStreamScrollTracker = SecondaryTouchScrollTracker()
    private val outsideStreamScrollScaler = TouchpadScrollScaler()
    var detectMouseMiddle = false         // 键盘处理也会读写
    var detectMouseMiddleDown = false     // 键盘处理也会读写
    private var relativeTouchpadRemainderX = 0f
    private var relativeTouchpadRemainderY = 0f
    private lateinit var nonRootTouchpadHandler: NonRootTouchpadHandler
    private lateinit var hardwareTouchpadGesture: HardwareTouchpadGesture
    private val systemScrollX = TouchpadScrollScaler()
    private val systemScrollY = TouchpadScrollScaler()
    private val penPointerCoords = MotionEvent.PointerCoords()
    internal val penStream = PenStream(game, ::getStreamViewRelativeNormalizedXY, ::releasePointerButtons)
    private val screenDs5PressureClickDetector = ScreenDs5PressureClickDetector()
    private var screenDs5PressurePointerId = MotionEvent.INVALID_POINTER_ID
    private val screenDs5ClickGestureDetector = ScreenDs5ClickGestureDetector(
        movementThresholdPx = SCREEN_DS5_TAP_MOVEMENT_DP * game.resources.displayMetrics.density,
        doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong(),
    )
    private val screenDs5ClickHandler = Handler(Looper.getMainLooper())
    private var screenDs5ClickReleaseCallback: Runnable? = null
    private val stylusMappingController: StylusMappingController by lazy {
        StylusMappingController(game, this)
    }
    // ---- 公共入口 ----

    /** Stylus mapping mode is applied live without reconnecting. */
    fun setStylusMappingMode(mode: StylusMappingMode) {
        stylusMappingController.setMode(mode)
    }

    /** Cancel any active stylus timers/buttons/contacts on focus loss, menus and lifecycle pause. */
    fun releaseStylusMapping(reason: String) {
        stylusMappingController.releaseAll(reason)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun handleMotionEvent(view: View?, event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                outsideStreamTouchSequenceGuard.beginSequence()
            }
            if (event.actionMasked == MotionEvent.ACTION_DOWN || game.getisTouchOverrideEnabled()) {
                resetOutsideStreamTouchScroll()
            }
        }
        val hasStylusTool = eventHasStylusTool(event)
        // One physical edge per batch, shared by native pen, stylus mapping and mouse fallback.
        val pointerButtons = if (hasStylusTool) {
            penStream.motion(view, event) ?: run {
                // A locally owned pen must not swallow another pointer's release.
                // Only finger pointers enter this second pass, so no pen edge can repeat.
                val fingers = event.fingerContacts()
                if (fingers != null) {
                    try {
                        handleMotionEvent(view, fingers)
                    } finally {
                        fingers.recycle()
                    }
                }
                return true
            }
        } else event.buttonState
        if (!game.grabbedInput) {
            if (threeFingerPanZoom.handleOwnedEvent(event)) return true
            return threeFingerPanZoom.isDrainingSequence(event)
        }

        when (val intercept = stylusMappingController.handleMotionEvent(view, event)) {
            StylusInterceptResult.NotApplicable -> {
                if (threeFingerPanZoom.handleOwnedEvent(event)) return true
            }
            StylusInterceptResult.Consumed -> return true
            is StylusInterceptResult.FingerOnly -> {
                return try {
                    // Forward the same finger-only event to an owned three-finger pan/zoom
                    // gesture so a mixed pen event does not cancel or drain it.
                    dispatchFilteredFingerEvent(
                        intercept.event,
                        handleOwnedGesture = { filtered ->
                            threeFingerPanZoom.handleOwnedEvent(filtered)
                        },
                        handleCore = { filtered ->
                            handleMotionEventCore(
                                view,
                                filtered,
                                hasStylusTool = false,
                                pointerButtons = filtered.buttonState
                            )
                        }
                    )
                } finally {
                    intercept.event.recycle()
                }
            }
        }
        return handleMotionEventCore(view, event, hasStylusTool, pointerButtons)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun handleMotionEventCore(
        view: View?,
        event: MotionEvent,
        hasStylusTool: Boolean,
        pointerButtons: Int
    ): Boolean {
        val eventSource = event.source

        if (view != null && hasStylusTool && trySendPenEvent(view, event, pointerButtons)) {
            return true
        }
        if (threeFingerPanZoom.isDrainingSequence(event)) return true

        val rawTouchpad = event.isFromSource(InputDevice.SOURCE_TOUCHPAD)
        val relativeMouse = eventSource == InputDevice.SOURCE_MOUSE_RELATIVE
        val padRole = if (!hasStylusTool && (rawTouchpad || relativeMouse || event.isFromSource(InputDevice.SOURCE_MOUSE))) {
            event.device?.let { TouchpadRole.of(it, rawTouchpad) } ?: TouchpadRole.NONE
        } else TouchpadRole.NONE
        val gamepadAsMouse = game.prefConfig.gamepadTouchpadAsMouse
        val controllerHandled = padRole.routeControllerInput(gamepadAsMouse, relativeMouse) {
            game.controllerHandler.tryHandleTouchpadEvent(event)
        }
        if (controllerHandled) return true

        if (Build.VERSION.SDK_INT >= 34 && game.prefConfig.usesSystemMousePointer &&
            event.isFromSource(InputDevice.SOURCE_MOUSE) &&
            event.classification == MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE) {
            handleSystemTouchpadScroll(view, event)
            return true
        }

        if (!BuildConfig.ROOT_BUILD && game.prefConfig.optimizeHardwareTouchpad &&
            rawTouchpad && padRole == TouchpadRole.TABLET) {
            val action = event.actionMasked
            hardwareTouchpadGesture.dispatch(
                event.deviceId, action, game.prefConfig.usesSystemMousePointer && !game.absoluteMouseLocked,
                game.inputCaptureProvider.isCapturingActive(), event.buttonState, event.pointerCount,
                isRightCorner = { nonRootTouchpadHandler.isRightClickCorner(event) },
                sendContacts = { primaryDown ->
                    if (game.absoluteMouseLocked && action == MotionEvent.ACTION_MOVE && event.pointerCount == 1 &&
                        !hardwareTouchpadGesture.ownsMultiFingerGesture(event.deviceId) &&
                        game.inputCaptureProvider.eventHasRelativeMouseAxes(event)) {
                        updateLockedMousePosition(event)
                    }
                    nonRootTouchpadHandler.handleMotionEvent(event, game.conn, primaryDown)
                },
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
                            sendTouchMousePositionForWheelScroll(event)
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
                    releaseDesktopMouseButtons(event.deviceId)
                    return true
                }
                // Some touchpads also report mouse events while the host is processing their contacts.
                val touchpadOwnsMotion = hardwareTouchpadGesture.ownsContacts(event.deviceId)
                if (!touchpadOwnsMotion) {
                    if (capturedDesktopMouse) updateLockedMousePosition(event)
                    else updateMousePosition(view, event)
                }

                val buttonState = hardwareTouchpadGesture.mouseButtons(event.deviceId, pointerButtons)
                updateMouseButtons(event, buttonState)
                if (!touchpadOwnsMotion && event.actionMasked == MotionEvent.ACTION_SCROLL) {
                    sendMouseScroll(event)
                }

                navigationButtons.update(buttonState)
                if (!capturedDesktopMouse) game.cursorServiceManager.hideTouchCursor()
                return true
            }
        }

        if (eventSource and InputDevice.SOURCE_CLASS_JOYSTICK != 0) {
            game.recoverControllerWindowFocus()
            return game.controllerHandler.handleMotionEvent(event)
        } else if (!relativeMouse && padRole != TouchpadRole.TABLET &&
            (padRole != TouchpadRole.CONTROLLER || gamepadAsMouse) &&
            deviceSources and InputDevice.SOURCE_CLASS_JOYSTICK != 0 && game.controllerHandler.tryHandleTouchpadEvent(event)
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
                var buttonState = hardwareTouchpadGesture.mouseButtons(event.deviceId, pointerButtons)

                if (eventSource == 12290) {
                    buttonState = when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> buttonState or MotionEvent.BUTTON_PRIMARY
                        MotionEvent.ACTION_UP -> buttonState and MotionEvent.BUTTON_PRIMARY.inv()
                        else -> if (leftButton.isPointerHeld(event.deviceId)) {
                            buttonState or MotionEvent.BUTTON_PRIMARY
                        } else buttonState
                    }
                }

                if (!game.inputCaptureProvider.isCapturingActive()) {
                    navigationButtons.update(buttonState)
                    return true
                }

                val touchpadOwnsMotion = (relativeMouse || event.isFromSource(InputDevice.SOURCE_MOUSE)) &&
                    hardwareTouchpadGesture.ownsContacts(event.deviceId)
                if (!touchpadOwnsMotion && game.inputCaptureProvider.eventHasRelativeMouseAxes(event)) {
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
                } else if (!touchpadOwnsMotion &&
                    allowsAbsoluteMouseFallback(game.prefConfig.externalMouseMode, eventSource, event.getToolType(0))) {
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
                    } else if (view != null) {
                        updateMousePosition(view, event)
                    }
                }

                if (!touchpadOwnsMotion && event.actionMasked == MotionEvent.ACTION_SCROLL) {
                    sendMouseScroll(event)
                }

                updateMouseButtons(
                    event, buttonState,
                    right = MotionEvent.BUTTON_SECONDARY or MotionEvent.BUTTON_STYLUS_PRIMARY,
                    middle = MotionEvent.BUTTON_TERTIARY or MotionEvent.BUTTON_STYLUS_SECONDARY
                )
                navigationButtons.update(buttonState, allowNewPresses = game.prefConfig.mouseNavButtons)
                if (hasStylusTool && event.pointerCount == 1 && event.actionIndex == 0) {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            lastAbsTouchDownTime = event.eventTime
                            lastAbsTouchDownX = event.x
                            lastAbsTouchDownY = event.y
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            lastAbsTouchUpTime = event.eventTime
                            lastAbsTouchUpX = event.x
                            lastAbsTouchUpY = event.y
                        }
                    }
                }
            } else {
                // This case is for fingers
                if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    keyboardGestureDownTime = null
                }
                updateScreenDs5TouchpadGestureRoute(view, event)
                val editingController = game.virtualController?.controllerMode.let {
                    it == VirtualController.ControllerMode.MoveButtons ||
                        it == VirtualController.ControllerMode.ResizeButtons
                }
                // Existing owners (DS5/manual pan/zoom/controller editor) keep their input.
                // Once claimed, a three-finger gesture consumes its entire tail even if settings change.
                // Enhanced touch keeps the configured minimum for the keyboard shortcut.
                // Compatibility touch and the touchscreen trackpad use a minimum of three.
                val keyboardTapFingers = game.prefConfig.nativeTouchFingersToToggleKeyboard
                    .takeIf { it > 0 }
                    ?.let { (if (enhancedTouchRouteOwner.ownsContinuation()) it else 3)..Int.MAX_VALUE }
                val isTouchscreenInput = event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                val localInputOwnsTouch = game.getisTouchOverrideEnabled() ||
                    ds5Route == Ds5Route.PAD || ds5Route == Ds5Route.RESIZE
                val shouldCheckStreamBounds = isTouchscreenInput &&
                    !game.prefConfig.touchscreenTrackpad &&
                    !localInputOwnsTouch
                val touchOutsideStream = shouldCheckStreamBounds && hasOutsideMotionEventSample(
                    event.historySize,
                    event.pointerCount
                ) { pointerIndex, historyPosition ->
                    isTouchPointerOutsideStream(event, pointerIndex, historyPosition)
                }
                val outsideStreamDecision = if (isTouchscreenInput) {
                    outsideStreamTouchSequenceGuard.evaluate(
                        event.actionMasked,
                        boundsCheckEnabled = shouldCheckStreamBounds,
                        touchOutsideStream = touchOutsideStream
                    )
                } else {
                    OutsideStreamTouchDecision(false, false)
                }
                if (!outsideStreamDecision.shouldSuppress && shouldCheckStreamBounds) {
                    updateOutsideStreamScroll(event, emitScroll = false)
                }
                if (routeLocalGestureBeforeOutsideStreamSuppression(
                        shouldSuppressOutsideStreamTouch = shouldSuppressAbsoluteTouchOutsideStream(
                            isTouchscreenInput = isTouchscreenInput,
                            isTrackpadMode = game.prefConfig.touchscreenTrackpad,
                            touchOutsideStream = outsideStreamDecision.shouldSuppress,
                            localInputOwnsTouch = localInputOwnsTouch
                        ),
                        tryStartLocalGesture = {
                            game.prefConfig.enableThreeFingerPanZoom && !game.prefConfig.screenDs5Touchpad &&
                                !game.getisTouchOverrideEnabled() && !editingController &&
                                threeFingerPanZoom.tryStart(
                                    event,
                                    keyboardTapFingers,
                                    ds5RouteCanceled = ds5Route == Ds5Route.CANCELED
                                )
                        },
                        suppressTouchSequence = {
                            if (outsideStreamDecision.suppressionStarted) cancelTouchesForPanZoom()
                            updateOutsideStreamScroll(event, emitScroll = true)
                        }
                    )
                ) {
                    return true
                }

                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    enhancedTouchRouteOwner.finish()
                    nativeTouchPointerMap.clear()
                } else if (enhancedTouchRouteOwner.ownsContinuation()) {
                    trySendTouchEvent(view, event)
                    if (event.actionMasked == MotionEvent.ACTION_UP ||
                        event.actionMasked == MotionEvent.ACTION_CANCEL
                    ) {
                        enhancedTouchRouteOwner.finish()
                    }
                    return true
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

                if (game.getisTouchOverrideEnabled()) {
                    game.panZoomHandler.handleTouchEvent(event)
                    return true
                }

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

                val actionIndex = event.actionIndex

                // Keep the legacy shortcut below DS5 and enhanced-touch routing when disabled.
                if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 3) {
                    // Three contacts should not turn into a two-finger right click as they lift.
                    twoFingerTapPending = false
                    twoFingerMoved = true
                    if (game.prefConfig.nativeTouchFingersToToggleKeyboard > 0) {
                        keyboardGestureDownTime = event.eventTime
                        for (ctx in touchContextMap) ctx?.cancelTouch()
                        return true
                    }
                }

                val context = getTouchContext(actionIndex)
                if (context == null) {
                    // Keep the tracked fingers' counts accurate even when the extra
                    // contact has no context of its own. This prevents a spurious tap.
                    val remaining = when (event.actionMasked) {
                        MotionEvent.ACTION_POINTER_DOWN -> event.pointerCount
                        MotionEvent.ACTION_POINTER_UP -> event.pointerCount - 1
                        else -> return false
                    }
                    for (tc in touchContextMap) tc?.setPointerCount(remaining)
                    return true
                }

                when (event.actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_DOWN -> {
                        val coords = getNormalizedCoordinates(game.streamView, event.getX(actionIndex), event.getY(actionIndex))
                        for (tc in touchContextMap) tc?.setPointerCount(event.pointerCount)

                        if (event.pointerCount == 2 && game.prefConfig.touchscreenTrackpad) {
                            twoFingerDownTime = event.eventTime
                            twoFingerStartX = event.getX(0)
                            twoFingerStartY = event.getY(0)
                            twoFingerMoved = false
                            twoFingerTapPending = false
                        }
                        context.touchDownEvent(coords[0].toInt(), coords[1].toInt(), event.eventTime, true)
                        if (event.pointerCount == 1) {
                            showTouchCursorForFinger(event, actionIndex, coords)
                        }
                    }
                    MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                        val coords = getNormalizedCoordinates(game.streamView, event.getX(actionIndex), event.getY(actionIndex))

                        if (event.pointerCount == 2 && !twoFingerMoved && game.prefConfig.touchscreenTrackpad) {
                            if (event.eventTime - twoFingerDownTime < TWO_FINGER_TAP_THRESHOLD) {
                                if (!game.isMouseMoveOnlyEnabled) rightButton.tap()
                                twoFingerTapPending = false
                                twoFingerMoved = true
                                context.cancelTouch()
                                for (tc in touchContextMap) tc?.setPointerCount(event.pointerCount - 1)
                                return true
                            } else {
                                firstFingerUpTime = event.eventTime
                                twoFingerTapPending = true
                            }
                        }

                        if (event.pointerCount == 1 &&
                            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                                (event.flags and MotionEvent.FLAG_CANCELED) == 0)
                        ) {
                            if (twoFingerTapPending && !twoFingerMoved && game.prefConfig.touchscreenTrackpad) {
                                if (event.eventTime - firstFingerUpTime < TWO_FINGER_TAP_THRESHOLD) {
                                    if (!game.isMouseMoveOnlyEnabled) rightButton.tap()
                                    twoFingerTapPending = false
                                    for (tc in touchContextMap) {
                                        tc?.cancelTouch()
                                        tc?.setPointerCount(0)
                                    }
                                    return true
                                }
                            }
                            twoFingerTapPending = false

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

                        for (tc in touchContextMap) tc?.setPointerCount(event.pointerCount - 1)
                        if (actionIndex == 0 && event.pointerCount > 1 && !context.isCancelled()) {
                            val secondCoords = getNormalizedCoordinates(game.streamView, event.getX(1), event.getY(1))
                            context.touchDownEvent(secondCoords[0].toInt(), secondCoords[1].toInt(), event.eventTime, false)
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (event.pointerCount == 2 && !twoFingerMoved && game.prefConfig.touchscreenTrackpad) {
                            val dx = event.getX(0) - twoFingerStartX
                            val dy = event.getY(0) - twoFingerStartY
                            if (sqrt(dx * dx + dy * dy) > TWO_FINGER_MOVE_THRESHOLD) {
                                twoFingerMoved = true
                            }
                        }
                        for (i in 0 until event.historySize) {
                            for (tc in touchContextMap) {
                                if (tc != null && tc.getActionIndex() < event.pointerCount) {
                                    val hc = getNormalizedCoordinates(game.streamView, event.getHistoricalX(tc.getActionIndex(), i), event.getHistoricalY(tc.getActionIndex(), i))
                                    tc.touchMoveEvent(hc[0].toInt(), hc[1].toInt(), event.getHistoricalEventTime(i))
                                }
                            }
                        }
                        for (tc in touchContextMap) {
                            if (tc != null && tc.getActionIndex() < event.pointerCount) {
                                val cc = getNormalizedCoordinates(game.streamView, event.getX(tc.getActionIndex()), event.getY(tc.getActionIndex()))
                                tc.touchMoveEvent(cc[0].toInt(), cc[1].toInt(), event.eventTime)
                            }
                        }
                        if (event.pointerCount == 1) {
                            showTouchCursorForFinger(event, 0, getNormalizedCoordinates(game.streamView, event.getX(0), event.getY(0)))
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        for (tc in touchContextMap) {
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
        pointerCount: Int = event.pointerCount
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
                            val normalizedCoords = getNormalizedCoordinates(game.streamView, historicalX.toFloat(), historicalY.toFloat())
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
                        val normalizedCoords = getNormalizedCoordinates(game.streamView, currentX.toFloat(), currentY.toFloat())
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
            val normalizedCoords = getNormalizedCoordinates(game.streamView, eventX.toFloat(), eventY.toFloat())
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
                        val normalizedCoords = getNormalizedCoordinates(game.streamView, secondX.toFloat(), secondY.toFloat())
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

        var eventX: Float
        var eventY: Float

        if (touchedView == activeStreamView) {
            eventX = event.getX(0)
            eventY = event.getY(0)
        } else if (game.externalDisplayManager != null && game.externalDisplayManager?.isUsingExternalDisplay() == true) {
            eventX = event.getX(0)
            eventY = event.getY(0)
        } else {
            eventX = event.getX(0) - activeStreamView.x
            eventY = event.getY(0) - activeStreamView.y
        }

        val isStylus = pointerZeroIsStylus(event.pointerCount) { event.getToolType(it) }
        // Pan/zoom must not delay a fallback pen stroke after a local transform.
        if (isStylus && event.pointerCount == 1 && event.actionIndex == 0 &&
            !game.getisTouchOverrideEnabled()) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_HOVER_ENTER,
                MotionEvent.ACTION_HOVER_EXIT, MotionEvent.ACTION_HOVER_MOVE -> {
                    if (event.eventTime - lastAbsTouchUpTime <= STYLUS_UP_DEAD_ZONE_DELAY &&
                        sqrt((eventX - lastAbsTouchUpX).pow(2) + (eventY - lastAbsTouchUpY).pow(2)) <= STYLUS_UP_DEAD_ZONE_RADIUS
                    ) return
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    if (event.eventTime - lastAbsTouchDownTime <= STYLUS_DOWN_DEAD_ZONE_DELAY &&
                        sqrt((eventX - lastAbsTouchDownX).pow(2) + (eventY - lastAbsTouchDownY).pow(2)) <= STYLUS_DOWN_DEAD_ZONE_RADIUS
                    ) return
                }
            }
        }

        if (isStylus && game.externalDisplayManager?.isUsingExternalDisplay() != true) {
            val normalized = getStreamViewRelativeNormalizedXY(touchedView, event, 0)
            eventX = normalized[0] * activeStreamView.width
            eventY = normalized[1] * activeStreamView.height
        }

        if (game.externalDisplayManager != null && game.externalDisplayManager?.isUsingExternalDisplay() == true) {
            val streamViewWidth = activeStreamView.width
            val streamViewHeight = activeStreamView.height
            val size = Point()
            game.windowManager.defaultDisplay.getRealSize(size)
            val scaleX = streamViewWidth.toFloat() / size.x
            val scaleY = streamViewHeight.toFloat() / size.y
            eventX = (eventX * scaleX).coerceIn(0f, streamViewWidth.toFloat())
            eventY = (eventY * scaleY).coerceIn(0f, streamViewHeight.toFloat())
        } else {
            eventX = eventX.coerceIn(0f, activeStreamView.width.toFloat())
            eventY = eventY.coerceIn(0f, activeStreamView.height.toFloat())
        }

        if (game.prefConfig.usesSystemMousePointer) {
            desktopMousePosition.remember(eventX, eventY, activeStreamView.width, activeStreamView.height)
            if (game.absoluteMouseLocked) showLockedMousePosition()
        }
        game.conn?.sendMousePosition(eventX.toInt().toShort(), eventY.toInt().toShort(), activeStreamView.width.toShort(), activeStreamView.height.toShort())
    }

    /** Keeps the touch-to-wheel gesture available over blank space without moving the host cursor there. */
    private fun sendTouchMousePositionForWheelScroll(event: MotionEvent) {
        val activeStreamView = game.activeStreamView ?: return
        val internalStreamTransform = activeStreamView === game.streamView &&
            game.externalDisplayManager?.isUsingExternalDisplay() != true
        val touchInsideStream = !internalStreamTransform || !isTouchPointerOutsideStream(event, 0)
        if (!shouldSendTouchPositionForWheelScroll(internalStreamTransform, touchInsideStream)) return

        val position = if (internalStreamTransform) {
            getNormalizedCoordinates(game.streamView, event.x, event.y)
        } else if (game.externalDisplayManager?.isUsingExternalDisplay() == true ||
            activeStreamView !== game.streamView
        ) {
            val phoneDisplaySize = Point()
            game.windowManager.defaultDisplay.getRealSize(phoneDisplaySize)
            scalePositionBetweenViewports(
                event.x,
                event.y,
                phoneDisplaySize.x,
                phoneDisplaySize.y,
                activeStreamView.width,
                activeStreamView.height
            )
        } else {
            floatArrayOf(event.x, event.y)
        }

        if (activeStreamView.width <= 0 || activeStreamView.height <= 0) return
        game.conn?.sendMousePosition(
            position[0].coerceIn(0f, activeStreamView.width.toFloat()).toInt().toShort(),
            position[1].coerceIn(0f, activeStreamView.height.toFloat()).toInt().toShort(),
            activeStreamView.width.toShort(),
            activeStreamView.height.toShort()
        )
    }

    private fun isTouchPointerOutsideStream(
        event: MotionEvent,
        pointerIndex: Int,
        historyPosition: Int = CURRENT_MOTION_SAMPLE
    ): Boolean {
        if (game.externalDisplayManager?.isUsingExternalDisplay() == true ||
            game.activeStreamView !== game.streamView
        ) {
            return false
        }

        val streamView = game.streamView
        val x = if (historyPosition == CURRENT_MOTION_SAMPLE) {
            event.getX(pointerIndex)
        } else {
            event.getHistoricalX(pointerIndex, historyPosition)
        }
        val y = if (historyPosition == CURRENT_MOTION_SAMPLE) {
            event.getY(pointerIndex)
        } else {
            event.getHistoricalY(pointerIndex, historyPosition)
        }
        return !isPointInsideTransformedStream(
            x,
            y,
            streamView.x,
            streamView.y,
            streamView.scaleX,
            streamView.scaleY,
            streamView.width,
            streamView.height,
            TOUCH_EDGE_TOLERANCE_DP * game.resources.displayMetrics.density
        )
    }

    private fun updateOutsideStreamScroll(event: MotionEvent, emitScroll: Boolean) {
        fun streamRelativeY(rawY: Float): Float =
            getNormalizedCoordinates(game.streamView, 0f, rawY)[1]

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                outsideStreamScrollTracker.reset()
                outsideStreamScrollScaler.reset()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2 && event.actionIndex == 1) {
                    outsideStreamScrollTracker.begin(streamRelativeY(event.getY(1)))
                    outsideStreamScrollScaler.reset()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    outsideStreamScrollTracker.move(
                        historySize = event.historySize,
                        historicalY = { historyPosition ->
                            streamRelativeY(event.getHistoricalY(1, historyPosition))
                        },
                        currentY = streamRelativeY(event.getY(1)),
                        emitScroll = emitScroll
                    ) { deltaY ->
                        outsideStreamScrollScaler.sendWheelUnits(
                            deltaY.toDouble() * ABSOLUTE_TOUCH_SCROLL_SPEED
                        ) { scroll ->
                            game.conn?.sendMouseHighResScroll(scroll)
                        }
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.actionIndex <= 1) {
                    outsideStreamScrollTracker.reset()
                    outsideStreamScrollScaler.reset()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                outsideStreamScrollTracker.reset()
                outsideStreamScrollScaler.reset()
            }
        }
    }

    private fun resetOutsideStreamTouchScroll() {
        outsideStreamScrollTracker.reset()
        outsideStreamScrollScaler.reset()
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

    internal fun getStreamViewRelativeNormalizedXY(view: View?, rawX: Float, rawY: Float): FloatArray {
        val activeStreamView = game.activeStreamView ?: return floatArrayOf(0f, 0f)

        if (game.externalDisplayManager != null && game.externalDisplayManager?.isUsingExternalDisplay() == true) {
            val size = getExternalDisplayTouchSize(view)
            if (size.x <= 0 || size.y <= 0) return floatArrayOf(0f, 0f)
            return floatArrayOf(
                (rawX / size.x).coerceIn(0f, 1f),
                (rawY / size.y).coerceIn(0f, 1f)
            )
        }

        val inStream = view == activeStreamView
        return normalizeStreamPosition(
            rawX, rawY,
            if (inStream) 0f else activeStreamView.x,
            if (inStream) 0f else activeStreamView.y,
            if (inStream) 1f else activeStreamView.scaleX,
            if (inStream) 1f else activeStreamView.scaleY,
            activeStreamView.width, activeStreamView.height
        )
    }

    internal fun getStreamViewRelativeNormalizedXYForPointer(view: View?, event: MotionEvent, pointerIndex: Int): FloatArray =
        getStreamViewRelativeNormalizedXY(view, event, pointerIndex)

    internal fun getRotationDegreesForPointer(event: MotionEvent, pointerIndex: Int): Short =
        TouchInputHandler.getRotationDegrees(event, pointerIndex)

    internal fun getStreamViewNormalizedContactArea(event: MotionEvent, pointerIndex: Int): FloatArray {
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
        buttonState: Int,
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
        if (buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY != 0) {
            penButtons = (penButtons.toInt() or MoonBridge.LI_PEN_BUTTON_PRIMARY.toInt()).toByte()
        }
        if (buttonState and MotionEvent.BUTTON_STYLUS_SECONDARY != 0) {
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

    private fun trySendPenEvent(view: View, event: MotionEvent, buttonState: Int): Boolean {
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
                    sendPenEventForPointer(view, event, eventType, toolType, buttonState, pointerIndex, historyPosition)
                }
            }
            return sentAllSamples && handledStylusEvent
        } else if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            return penStream.cancelHostPens(event.deviceId)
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
            return sendPenEventForPointer(view, event, eventType, toolType, buttonState, event.actionIndex)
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
    private fun updateScreenDs5TouchpadGestureRoute(view: View?, event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finishScreenDs5Resize(persist = true)
                ds5Route = Ds5Route.NONE
                if (!game.prefConfig.screenDs5Touchpad ||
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

    private fun getNormalizedCoordinates(streamView: View?, rawX: Float, rawY: Float): FloatArray {
        if (streamView == null) return floatArrayOf(rawX, rawY)

        if (game.externalDisplayManager != null && game.externalDisplayManager?.isUsingExternalDisplay() == true) {
            val active = game.activeStreamView
            if (active != null && active.width > 0 && active.height > 0) {
                val size = Point()
                game.windowManager.defaultDisplay.getRealSize(size)
                val scaleX = active.width.toFloat() / size.x
                val scaleY = active.height.toFloat() / size.y
                return floatArrayOf(rawX * scaleX, rawY * scaleY)
            }
            return floatArrayOf(rawX, rawY)
        }

        val scaleX = streamView.scaleX
        val scaleY = streamView.scaleY
        if (scaleX == 0f || scaleY == 0f) return floatArrayOf(rawX, rawY)

        return floatArrayOf(
            (rawX - streamView.x) / scaleX,
            (rawY - streamView.y) / scaleY
        )
    }

    // ---- 工具方法 ----

    private fun getTouchContext(actionIndex: Int): TouchContext? =
        if (actionIndex < touchContextMap.size) touchContextMap[actionIndex] else null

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

    private fun eventHasStylusTool(event: MotionEvent): Boolean =
        containsStylusTool(event.pointerCount) { event.getToolType(it) }

    fun getRelativeTouchContextMap(): Array<RelativeTouchContext?> =
        Array(relativeTouchContextMap.size) { i ->
            relativeTouchContextMap[i] as? RelativeTouchContext
        }

    fun setTouchMode(enableRelativeTouch: Boolean) {
        if (ds5Route != Ds5Route.NONE) {
            cancelScreenDs5TouchpadGesture()
        } else {
            // A completed first tap can still be waiting for its second contact.
            screenDs5ClickGestureDetector.cancel()
        }
        for (i in touchContextMap.indices) {
            if (enableRelativeTouch) {
                game.prefConfig.touchscreenTrackpad = true
                game.prefConfig.enableNativeMousePointer = false
                touchContextMap = relativeTouchContextMap
                game.cursorServiceManager.refreshCursorMode()
            } else {
                game.prefConfig.touchscreenTrackpad = false
                touchContextMap = absoluteTouchContextMap
                game.cursorServiceManager.refreshCursorMode()
            }
        }
    }

    fun setEnhancedTouch(enableRelativeTouch: Boolean) {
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

    internal fun onPointerDeviceRemoved(deviceId: Int) {
        penStream.cancel(deviceId)
        releasePointerButtons(deviceId)
        if (::hardwareTouchpadGesture.isInitialized && hardwareTouchpadGesture.ownsDevice(deviceId)) {
            cancelNonRootTouchpad()
        }
    }

    fun cancelNonRootTouchpad() {
        if (!::hardwareTouchpadGesture.isInitialized) return
        systemScrollX.reset()
        systemScrollY.reset()
        hardwareTouchpadGesture.cancel { nonRootTouchpadHandler.cancelAll(game.conn) }
    }

    private fun updateLockedMousePosition(event: MotionEvent) {
        val target = game.activeStreamView ?: return
        if (target.width <= 1 || target.height <= 1) return
        val correction = game.prefConfig.mouseAxisCorrection
        val speedPercent = if (event.isFromSource(InputDevice.SOURCE_TOUCHPAD)) {
            game.prefConfig.hardwareTouchpadPointerSpeedPercent
        } else game.prefConfig.desktopMouseSpeedPercent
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

    private fun sendMouseButton(button: Byte, down: Boolean) {
        if (down) game.conn?.sendMouseButtonDown(button) else game.conn?.sendMouseButtonUp(button)
    }

    private fun updateMouseButtons(
        event: MotionEvent,
        buttonState: Int,
        right: Int = MotionEvent.BUTTON_SECONDARY,
        middle: Int = MotionEvent.BUTTON_TERTIARY
    ) {
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            releasePointerButtons(event.deviceId)
            return
        }
        val tool = if (event.pointerCount == 1) event.getToolType(0) else MotionEvent.TOOL_TYPE_UNKNOWN
        val tip = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> true
            MotionEvent.ACTION_UP -> false
            else -> null
        }
        leftButton.updatePointer(event.deviceId, buttonState and MotionEvent.BUTTON_PRIMARY != 0,
            if (tool == MotionEvent.TOOL_TYPE_STYLUS) tip else null)
        rightButton.updatePointer(event.deviceId, buttonState and right != 0,
            if (tool == MotionEvent.TOOL_TYPE_ERASER) tip else null)
        middleButton.updatePointer(event.deviceId, buttonState and middle != 0)
    }

    private fun releasePointerButtons(deviceId: Int?) {
        if (deviceId == null) {
            leftButton.releasePointers()
            rightButton.releasePointers()
            middleButton.releasePointers()
        } else {
            leftButton.updatePointer(deviceId, held = false, tip = false)
            rightButton.updatePointer(deviceId, held = false, tip = false)
            middleButton.updatePointer(deviceId, held = false)
        }
    }

    internal fun releaseDesktopMouseButtons(deviceId: Int? = null) {
        releasePointerButtons(deviceId)
        navigationButtons.releaseAll()
    }

    fun releasePointerInput(offline: Boolean = false) {
        penStream.cancel(offline = offline)
        cancelNonRootTouchpad()
        releaseDesktopMouseButtons()
    }

    fun cancelThreeFingerPanZoom() {
        threeFingerPanZoom.cancel()
    }

    private fun cancelTouchesForPanZoom() {
        keyboardGestureDownTime = null
        twoFingerTapPending = false
        twoFingerMoved = true
        for (context in touchContextMap) {
            context?.cancelTouch()
            context?.setPointerCount(0)
        }
        if (enhancedTouchRouteOwner.ownsContinuation()) {
            when (val cancellation = computePanZoomTouchCancellation(
                fingerPointerIds = nativeTouchPointerMap.keys,
                stylusHostPointerIds = stylusMappingController.activeNativeTouchHostPointerIds()
            )) {
                PanZoomTouchCancellation.CancelAll -> {
                    game.conn?.sendTouchEvent(
                        MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0,
                        0f, 0f, 0f, 0f, 0f, MoonBridge.LI_ROT_UNKNOWN
                    )
                }
                is PanZoomTouchCancellation.CancelPointers -> {
                    // Active stylus touch pointers share the host touch channel; cancel only
                    // finger-owned pointers so the pen contact stays alive.
                    val conn = game.conn
                    for (hostPointerId in cancellation.pointerIds) {
                        conn?.sendTouchEvent(
                            MoonBridge.LI_TOUCH_EVENT_CANCEL, hostPointerId,
                            0f, 0f, 0f, 0f, 0f, MoonBridge.LI_ROT_UNKNOWN
                        )
                    }
                }
            }
        }
        enhancedTouchRouteOwner.finish()
        nativeTouchPointerMap.clear()
    }

    internal fun createTouchButtonSender(conn: NvConnection): (Byte, Boolean) -> Unit {
        val source = Any()
        return { button, down ->
            if (game.conn === conn) {
                when (button) {
                    MouseButtonPacket.BUTTON_LEFT -> leftButton.updateTouch(source, down)
                    MouseButtonPacket.BUTTON_RIGHT -> rightButton.updateTouch(source, down)
                }
            }
        }
    }

    /**
     * 初始化触控上下文（由 Game 在 onCreate / prepareConnection 中调用）
     */
    fun initTouchContexts(conn: NvConnection, streamView: StreamView, prefConfig: PreferenceConfiguration) {
        desktopMousePosition = DesktopMousePosition()
        keyboardGestureDownTime = null
        // Contact ownership and the negotiated touchpad protocol belong to this connection.
        releasePointerInput(offline = true)
        hardwareTouchpadGesture = HardwareTouchpadGesture(rightButton::updateTouchpad)
        nonRootTouchpadHandler = NonRootTouchpadHandler(
            pointerSpeedPercent = { game.prefConfig.hardwareTouchpadPointerSpeedPercent },
            swapAxes = prefConfig.hardwareTouchpadAxisCorrection
        )
        systemScrollX.reset()
        systemScrollY.reset()
        for (i in 0 until TOUCH_CONTEXT_LENGTH) {
            absoluteTouchContextMap[i] = AbsoluteTouchContext(conn, i, streamView, createTouchButtonSender(conn))
            relativeTouchContextMap[i] = RelativeTouchContext(
                conn, i, streamView, prefConfig, rightButton::beginTimedTap, createTouchButtonSender(conn)
            )
        }
        touchContextMap = if (!prefConfig.touchscreenTrackpad) absoluteTouchContextMap else relativeTouchContextMap
        game.touchpadInputSettings.apply()
        stylusMappingController.resetForConnection(prefConfig.stylusMappingMode)
    }

    companion object {
        const val TOUCH_CONTEXT_LENGTH = 2
        private const val TWO_FINGER_TAP_THRESHOLD = 100L
        private const val TWO_FINGER_MOVE_THRESHOLD = 40f
        private const val TOUCH_EDGE_TOLERANCE_DP = 24f
        private const val ABSOLUTE_TOUCH_SCROLL_SPEED = 3f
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

    internal fun getRotationDegrees(event: MotionEvent, pointerIndex: Int): Short {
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
