package com.limelight.binding.input

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.limelight.Game
import com.limelight.TouchInputHandler
import com.limelight.binding.input.touch.AbsoluteTouchContext
import com.limelight.nvstream.input.MouseButtonPacket
import com.limelight.nvstream.jni.MoonBridge

sealed class StylusInterceptResult {
    /** Event is not a stylus event, or stylus mapping is in NATIVE mode: use original flow. */
    object NotApplicable : StylusInterceptResult()
    /** Stylus portion (and possibly a single-tool event) was fully handled. */
    object Consumed : StylusInterceptResult()
    /** Mixed event: stylus pointers handled, remaining finger pointers forwarded via this event. */
    class FingerOnly(val event: MotionEvent) : StylusInterceptResult()
}

/**
 * Intercepts MotionEvent for TOOL_TYPE_STYLUS / TOOL_TYPE_ERASER only.
 * Finger, physical mouse and controller events are never intercepted.
 */
class StylusMappingController(
    private val game: Game,
    private val touchInputHandler: TouchInputHandler
) {
    private enum class NativeTouchSupport { UNKNOWN, SUPPORTED, UNSUPPORTED }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var mode: StylusMappingMode = StylusMappingMode.NATIVE
    private val touchSlopPx = ViewConfiguration.get(game).scaledTouchSlop.toFloat()

    private val scheduler = object : StylusTimerScheduler {
        private val runnables = HashMap<String, Runnable>()
        override fun schedule(token: String, delayMs: Long, action: () -> Unit) {
            cancel(token)
            val runnable = Runnable {
                runnables.remove(token)
                action()
            }
            runnables[token] = runnable
            mainHandler.postDelayed(runnable, delayMs)
        }

        override fun cancel(token: String) {
            runnables.remove(token)?.let { mainHandler.removeCallbacks(it) }
        }
    }

    private val mouseSink = object : StylusMouseSink {
        override fun moveMouse(x: Int, y: Int) = sendMousePosition(x, y)

        override fun setButton(button: StylusMouseButton, down: Boolean) {
            val conn = game.conn ?: return
            when (button) {
                StylusMouseButton.PRIMARY ->
                    if (down) conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_LEFT)
                    else conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT)
                StylusMouseButton.SECONDARY ->
                    if (down) conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_RIGHT)
                    else conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT)
            }
        }

        override fun hapticFeedback() = performHapticFeedback()
    }

    private val mouseGesture = StylusMouseGesture(
        sink = mouseSink,
        scheduler = scheduler,
        touchSlopPx = touchSlopPx,
        log = { event -> Log.i(TAG, event) }
    )

    private val pointerIdAllocator = StylusPointerIdAllocator()
    private var nativeTouchSupport = NativeTouchSupport.UNKNOWN
    private var touchChannel: String? = null
    private var absoluteFallback: AbsoluteTouchContext? = null
    private var fallbackTouchActive = false

    val currentMode: StylusMappingMode get() = mode

    /** Called when a new stream connection initializes touch contexts. */
    fun resetForConnection(initialMode: StylusMappingMode) {
        releaseAll("new_connection")
        pointerIdAllocator.reset()
        absoluteFallback = null
        fallbackTouchActive = false
        nativeTouchSupport = NativeTouchSupport.UNKNOWN
        touchChannel = null
        mode = initialMode
        Log.i(TAG, "mode=${initialMode.prefValue}")
    }

    /** Live mode switch without reconnecting; always releases old state first. */
    fun setMode(newMode: StylusMappingMode) {
        if (newMode == mode) return
        val previous = mode
        releaseAll("mode_switch")
        mode = newMode
        Log.i(TAG, "mode switched: ${previous.prefValue} -> ${newMode.prefValue}")
    }

    /** Release pending mouse pulses, held buttons and active touch contacts. */
    fun releaseAll(reason: String) {
        mouseGesture.releaseAll(reason)
        cancelActiveTouchContacts(reason)
    }

    private fun cancelActiveTouchContacts(reason: String) {
        val nativeIds = pointerIdAllocator.clear()
        if (nativeIds.isNotEmpty()) {
            val conn = game.conn
            for (hostPointerId in nativeIds) {
                conn?.sendTouchEvent(
                    MoonBridge.LI_TOUCH_EVENT_CANCEL, hostPointerId,
                    0f, 0f, 0f, 0f, 0f, MoonBridge.LI_ROT_UNKNOWN
                )
            }
            Log.i(TAG, "touch cancel: native pointers=$nativeIds reason=$reason")
        }
        if (fallbackTouchActive) {
            absoluteFallback?.cancelTouch()
            fallbackTouchActive = false
            Log.i(TAG, "touch cancel: absolute fallback reason=$reason")
        }
    }

    fun handleMotionEvent(view: View?, event: MotionEvent): StylusInterceptResult {
        if (mode == StylusMappingMode.NATIVE) return StylusInterceptResult.NotApplicable
        if (event.pointerCount <= 0) return StylusInterceptResult.NotApplicable
        var hasStylus = false
        for (i in 0 until event.pointerCount) {
            if (isStylusTool(event.getToolType(i))) {
                hasStylus = true
                break
            }
        }
        if (!hasStylus) return StylusInterceptResult.NotApplicable
        if (game.conn == null) return StylusInterceptResult.NotApplicable

        return when (mode) {
            StylusMappingMode.MOUSE -> handleMouseMode(view, event)
            StylusMappingMode.TOUCH -> handleTouchMode(view, event)
            StylusMappingMode.NATIVE -> StylusInterceptResult.NotApplicable
        }
    }

    // ---- MOUSE mode ----

    private fun handleMouseMode(view: View?, event: MotionEvent): StylusInterceptResult {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val index = firstStylusPointerIndex(event)
                if (index >= 0) {
                    val pixel = streamPixel(view, event, index)
                    if (pixel != null) mouseGesture.onHover(pixel[0], pixel[1])
                }
                return StylusInterceptResult.Consumed
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                // Ignore HOVER_EXIT so the hover->contact transition never disturbs the gesture.
                return StylusInterceptResult.Consumed
            }
            MotionEvent.ACTION_DOWN -> {
                val index = event.actionIndex
                if (isStylusTool(event.getToolType(index))) {
                    val pixel = streamPixel(view, event, index)
                    if (pixel != null) mouseGesture.onDown(pixel[0], pixel[1])
                }
                return StylusInterceptResult.Consumed
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                if (isStylusTool(event.getToolType(index))) {
                    val pixel = streamPixel(view, event, index)
                    if (pixel != null) mouseGesture.onDown(pixel[0], pixel[1])
                }
                return fingerOnlyOrConsumed(event)
            }
            MotionEvent.ACTION_MOVE -> {
                val index = firstStylusPointerIndex(event)
                if (index >= 0) {
                    val pixel = streamPixel(view, event, index)
                    if (pixel != null) mouseGesture.onMove(pixel[0], pixel[1])
                }
                return fingerOnlyOrConsumed(event)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                if (isStylusTool(event.getToolType(index))) {
                    val pixel = streamPixel(view, event, index)
                    if (pixel != null) mouseGesture.onUp(pixel[0], pixel[1])
                }
                return fingerOnlyOrConsumed(event)
            }
            MotionEvent.ACTION_CANCEL -> {
                mouseGesture.onCancel()
                return fingerOnlyOrConsumed(event)
            }
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                // Stylus side buttons are not part of the mapping modes; consume to avoid double events.
                return StylusInterceptResult.Consumed
            }
            else -> return StylusInterceptResult.Consumed
        }
    }

    // ---- TOUCH mode ----

    private fun handleTouchMode(view: View?, event: MotionEvent): StylusInterceptResult {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_EXIT -> {
                // Hover is silently consumed: no touch contact and no cursor movement.
                return StylusInterceptResult.Consumed
            }
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                if (isStylusTool(event.getToolType(index))) {
                    touchDown(view, event, index)
                }
                return fingerOnlyOrConsumed(event)
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    if (isStylusTool(event.getToolType(i))) touchMove(view, event, i)
                }
                return fingerOnlyOrConsumed(event)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                if (isStylusTool(event.getToolType(index))) {
                    touchUp(view, event, index)
                }
                return fingerOnlyOrConsumed(event)
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelActiveTouchContacts("action_cancel")
                return fingerOnlyOrConsumed(event)
            }
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> return StylusInterceptResult.Consumed
            else -> return StylusInterceptResult.Consumed
        }
    }

    private fun touchDown(view: View?, event: MotionEvent, pointerIndex: Int) {
        val androidPointerId = event.getPointerId(pointerIndex)
        if (nativeTouchSupport == NativeTouchSupport.UNSUPPORTED) {
            fallbackDown(view, event, pointerIndex)
            return
        }
        val hostPointerId = pointerIdAllocator.acquire(androidPointerId)
        if (sendNativeTouch(view, event, MoonBridge.LI_TOUCH_EVENT_DOWN, pointerIndex, hostPointerId)) {
            return
        }
        pointerIdAllocator.release(androidPointerId)
        fallbackDown(view, event, pointerIndex)
    }

    private fun touchMove(view: View?, event: MotionEvent, pointerIndex: Int) {
        val androidPointerId = event.getPointerId(pointerIndex)
        if (nativeTouchSupport == NativeTouchSupport.UNSUPPORTED) {
            fallbackMove(view, event, pointerIndex)
            return
        }
        val hostPointerId = pointerIdAllocator.activeFor(androidPointerId)
        if (hostPointerId == null) {
            // Pen was already contacting before the mode switch/connection state existed.
            touchDown(view, event, pointerIndex)
            return
        }
        if (!sendNativeTouch(view, event, MoonBridge.LI_TOUCH_EVENT_MOVE, pointerIndex, hostPointerId)) {
            pointerIdAllocator.release(androidPointerId)
            fallbackDown(view, event, pointerIndex)
        }
    }

    private fun touchUp(view: View?, event: MotionEvent, pointerIndex: Int) {
        val androidPointerId = event.getPointerId(pointerIndex)
        if (nativeTouchSupport == NativeTouchSupport.UNSUPPORTED) {
            fallbackUp(view, event, pointerIndex)
            return
        }
        val hostPointerId = pointerIdAllocator.activeFor(androidPointerId)
        if (hostPointerId == null) {
            fallbackUp(view, event, pointerIndex)
            return
        }
        val sent = sendNativeTouch(view, event, MoonBridge.LI_TOUCH_EVENT_UP, pointerIndex, hostPointerId)
        pointerIdAllocator.release(androidPointerId)
        if (!sent) {
            fallbackUp(view, event, pointerIndex)
        }
    }

    private fun sendNativeTouch(
        view: View?,
        event: MotionEvent,
        eventType: Byte,
        pointerIndex: Int,
        hostPointerId: Int
    ): Boolean {
        val conn = game.conn ?: return false
        val normalized = touchInputHandler.getStreamViewRelativeNormalizedXYForPointer(view, event, pointerIndex)
        val contactArea = touchInputHandler.getStreamViewNormalizedContactArea(event, pointerIndex)
        val rotation = touchInputHandler.getRotationDegreesForPointer(event, pointerIndex)
        val result = conn.sendTouchEvent(
            eventType, hostPointerId,
            normalized[0], normalized[1],
            event.getPressure(pointerIndex),
            contactArea[0], contactArea[1],
            rotation
        )
        if (result == MoonBridge.LI_ERR_UNSUPPORTED) {
            if (nativeTouchSupport != NativeTouchSupport.UNSUPPORTED) {
                nativeTouchSupport = NativeTouchSupport.UNSUPPORTED
                Log.i(TAG, "touch channel: host rejected LI_TOUCH_EVENT packets, falling back to AbsoluteTouchContext")
            }
            return false
        }
        if (nativeTouchSupport != NativeTouchSupport.SUPPORTED) {
            nativeTouchSupport = NativeTouchSupport.SUPPORTED
        }
        noteTouchChannel("native LI_TOUCH_EVENT")
        return true
    }

    private fun noteTouchChannel(channel: String) {
        if (touchChannel != channel) {
            touchChannel = channel
            Log.i(TAG, "touch channel: $channel")
        }
    }

    private fun getFallbackContext(): AbsoluteTouchContext? {
        val target = game.activeStreamView ?: return null
        if (target.width <= 0 || target.height <= 0) return null
        val conn = game.conn ?: return null
        val existing = absoluteFallback
        if (existing != null) {
            existing.setTargetView(target)
            return existing
        }
        return AbsoluteTouchContext(conn, 0, target).also { absoluteFallback = it }
    }

    private fun fallbackDown(view: View?, event: MotionEvent, pointerIndex: Int) {
        val context = getFallbackContext() ?: return
        val pixel = streamPixel(view, event, pointerIndex) ?: return
        noteTouchChannel("absolute touch fallback")
        context.touchDownEvent(pixel[0], pixel[1], event.eventTime, true)
        fallbackTouchActive = true
    }

    private fun fallbackMove(view: View?, event: MotionEvent, pointerIndex: Int) {
        if (!fallbackTouchActive) return
        val context = getFallbackContext() ?: return
        val pixel = streamPixel(view, event, pointerIndex) ?: return
        context.touchMoveEvent(pixel[0], pixel[1], event.eventTime)
    }

    private fun fallbackUp(view: View?, event: MotionEvent, pointerIndex: Int) {
        if (!fallbackTouchActive) return
        val context = getFallbackContext() ?: return
        val pixel = streamPixel(view, event, pointerIndex) ?: return
        context.touchUpEvent(pixel[0], pixel[1], event.eventTime)
        fallbackTouchActive = false
    }

    // ---- Mixed pointer handling ----

    private fun fingerOnlyOrConsumed(event: MotionEvent): StylusInterceptResult {
        val pointerCount = event.pointerCount
        var fingerCount = 0
        for (i in 0 until pointerCount) {
            if (!isStylusTool(event.getToolType(i))) fingerCount++
        }
        if (fingerCount == 0) return StylusInterceptResult.Consumed
        val split = computeFingerOnlyAction(
            event.actionMasked, event.actionIndex, pointerCount
        ) { i -> isStylusTool(event.getToolType(i)) } ?: return StylusInterceptResult.Consumed

        val properties = Array(fingerCount) { MotionEvent.PointerProperties() }
        val coords = Array(fingerCount) { MotionEvent.PointerCoords() }
        var out = 0
        for (i in 0 until pointerCount) {
            if (isStylusTool(event.getToolType(i))) continue
            event.getPointerProperties(i, properties[out])
            event.getPointerCoords(i, coords[out])
            out++
        }
        val action = split.actionMasked or (split.actionIndex shl StylusMotionActions.POINTER_INDEX_SHIFT)
        val fingerEvent = try {
            MotionEvent.obtain(
                event.downTime, event.eventTime, action, fingerCount, properties, coords,
                event.metaState, event.buttonState, event.xPrecision, event.yPrecision,
                event.deviceId, event.edgeFlags, event.source, event.flags
            )
        } catch (t: Throwable) {
            Log.w(TAG, "failed to split finger-only event: ${t.message}")
            null
        } ?: return StylusInterceptResult.Consumed
        return StylusInterceptResult.FingerOnly(fingerEvent)
    }

    // ---- Coordinates & helpers ----

    private fun streamPixel(view: View?, event: MotionEvent, pointerIndex: Int): IntArray? {
        val target = game.activeStreamView ?: return null
        if (target.width <= 0 || target.height <= 0) return null
        val normalized = touchInputHandler.getStreamViewRelativeNormalizedXYForPointer(view, event, pointerIndex)
        return normalizedToStreamPixel(normalized, target.width, target.height)
    }

    private fun sendMousePosition(x: Int, y: Int) {
        val conn = game.conn ?: return
        val target = game.activeStreamView ?: return
        val width = target.width
        val height = target.height
        if (width <= 0 || height <= 0) return
        val referenceWidth = width.coerceIn(1, Short.MAX_VALUE.toInt())
        val referenceHeight = height.coerceIn(1, Short.MAX_VALUE.toInt())
        val clampedX = x.coerceIn(0, (width - 1).coerceAtLeast(0)).coerceAtMost(referenceWidth - 1)
        val clampedY = y.coerceIn(0, (height - 1).coerceAtLeast(0)).coerceAtMost(referenceHeight - 1)
        conn.sendMousePosition(
            clampedX.toShort(), clampedY.toShort(),
            referenceWidth.toShort(), referenceHeight.toShort()
        )
    }

    private fun performHapticFeedback() {
        val target = game.activeStreamView ?: game.window?.decorView ?: return
        try {
            target.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        } catch (t: Throwable) {
            Log.w(TAG, "haptic feedback failed: ${t.message}")
        }
    }

    private fun firstStylusPointerIndex(event: MotionEvent): Int {
        for (i in 0 until event.pointerCount) {
            if (isStylusTool(event.getToolType(i))) return i
        }
        return -1
    }

    private fun isStylusTool(toolType: Int): Boolean =
        toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER

    companion object {
        private const val TAG = "StylusMapping"
    }
}
