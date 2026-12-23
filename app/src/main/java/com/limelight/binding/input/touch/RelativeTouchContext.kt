package com.limelight.binding.input.touch

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewConfiguration

import com.limelight.Game
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.input.MouseButtonPacket
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.ui.CursorView

class RelativeTouchContext(
    private val conn: NvConnection,
    private val actionIndex: Int,
    private var targetView: View,
    private val prefConfig: PreferenceConfiguration
) : TouchContext {
    private var lastTouchX = 0
    private var lastTouchY = 0
    private var originalTouchX = 0
    private var originalTouchY = 0
    private var originalTouchTime: Long = 0
    private var cancelled = false
    private var confirmedMove = false
    private var confirmedDrag = false
    private var confirmedScroll = false
    private var distanceMoved = 0.0
    private var xFactor = 0.6
    private var yFactor = 0.6
    private var sense = 1.0
    private var scrollSpeedPercent = 100
    private var gestureScrollSpeedPercent = 100
    private val scrollScaler = TouchpadScrollScaler()
    private val motionSmoothing = TouchpadMotionSmoothing()
    private var smoothingPercent = 0
    private var gestureSmoothingPercent = 0
    private var gestureTouchSlop = 0.0

    private var pointerCount = 0
    private var maxPointerCountInGesture = 0

    private fun resetMotionSmoothing(x: Int, y: Int) {
        if (gestureSmoothingPercent > 0) {
            motionSmoothing.reset(x, y, gestureTouchSlop, gestureSmoothingPercent)
        }
    }

    private var lastTapUpTime: Long = 0
    /** 记录上一次成功单击的结束位置X */
    private var lastTapUpX = 0
    /** 记录上一次成功单击的结束位置Y */
    private var lastTapUpY = 0
    /** 标志位，表示当前是否处于"双击并按住"触发的拖拽模式 */
    private var isDoubleClickDrag = false
    /** 标志位，表示当前手势可能是双击的第二次点击，处于"待定"状态 */
    private var isPotentialDoubleClick = false
    /** 记录双击第二次点击的按下时间，用于按真实间隔回放第二击 */
    private var potentialSecondTapDownTime: Long = 0

    private val handler: Handler = Handler(Looper.getMainLooper())

    // 仅鼠标移动
    // 动态读取 Game 中的“仅鼠标移动”状态
    private val isMouseMoveOnlyEnabled: Boolean
        get() {
            var context = targetView.context
            while (context is android.content.ContextWrapper) {
                if (context is Game) {
                    return context.isMouseMoveOnlyEnabled
                }
                context = context.baseContext
            }
            return (context as? Game)?.isMouseMoveOnlyEnabled == true
        }

    // 网络发送代理方法
    private val forwardedButtonsDown = HashSet<Byte>()

    private fun sendMouseButtonDownProxy(button: Byte) {
        if (isMouseMoveOnlyEnabled) return
        forwardedButtonsDown += button
        conn.sendMouseButtonDown(button)
    }

    private fun sendMouseButtonUpProxy(button: Byte) {
        if (!forwardedButtonsDown.remove(button)) return
        conn.sendMouseButtonUp(button)
    }

    // 使用代理方法替换原有的 conn 发送
    private val buttonUpRunnables: Array<Runnable> = arrayOf(
        Runnable { sendMouseButtonUpProxy(MouseButtonPacket.BUTTON_LEFT) },
        Runnable { sendMouseButtonUpProxy(MouseButtonPacket.BUTTON_MIDDLE) },
        Runnable { sendMouseButtonUpProxy(MouseButtonPacket.BUTTON_RIGHT) },
        Runnable { sendMouseButtonUpProxy(MouseButtonPacket.BUTTON_X1) },
        Runnable { sendMouseButtonUpProxy(MouseButtonPacket.BUTTON_X2) }
    )

    //  用于处理"双击并按住"的计时器
    private var doubleTapHoldRunnable: Runnable? = null

    /** 左键合成点击队列项：downAt为期望按下时刻(uptimeMillis)；未确认的延迟单击可被新手势取消 */
    private class QueuedLeftClick(val downAt: Long, val isPendingSingleTap: Boolean)

    /** 待交付的左键合成点击队列，逐个完整发送down/up，避免相互覆盖或截断 */
    private val leftClickQueue = java.util.ArrayDeque<QueuedLeftClick>()
    private var leftSyntheticActive = false
    private var leftSyntheticDownRunnable: Runnable? = null
    private var leftSyntheticDownClick: QueuedLeftClick? = null
    private var leftSyntheticUpRunnable: Runnable? = null
    /** 拖拽按下需等待合成点击队列清空后再发送 */
    private var dragButtonDownQueued = false
    /** 左键拖拽按下已经实际发送给主机 */
    private var dragButtonDownSent = false
    /** 左键拖拽按下排队期间缓存的移动事件 */
    private val queuedDragMoves = java.util.ArrayDeque<QueuedDragMove>()
    /** 已正常结束但仍等待点击队列清空的完整左键拖拽序列 */
    private val completedQueuedDrags = java.util.ArrayDeque<QueuedLeftDrag>()

    private data class QueuedDragMove(val deltaX: Int, val deltaY: Int)
    private data class QueuedLeftDrag(val moves: List<QueuedDragMove>)

    // 本地光标渲染器 - 用于显示虚拟鼠标光标
    private var localCursorRenderer: LocalCursorRenderer? = null
    // 是否启用本地光标渲染
    private var enableLocalCursorRendering = true

    private val dragTimerRunnable = Runnable {
        // Check if someone already set move
        if (confirmedMove) {
            return@Runnable
        }

        // The drag should only be processed for the primary finger
        if (actionIndex != maxPointerCountInGesture - 1) {
            return@Runnable
        }

        // We haven't been cancelled before the timer expired so begin dragging
        confirmedDrag = true
        val button = getMouseButtonIndex()
        if (button == MouseButtonPacket.BUTTON_LEFT) {
            sendDragButtonDown()
        } else {
            sendMouseButtonDownProxy(button) 
        }
    }

    // 定义2次点击的间隔小于多久才为双击按住
    private val DOUBLE_TAP_TIME_THRESHOLD: Int = prefConfig.doubleTapTimeThreshold

    fun setTargetView(view: View) {
        this.targetView = view
    }

    /**
     * 初始化本地光标渲染器
     */
    fun initializeLocalCursorRenderer(cursorOverlay: CursorView, width: Int, height: Int) {
        val renderer = localCursorRenderer
        if (renderer == null) {
            localCursorRenderer = LocalCursorRenderer(cursorOverlay, width, height)
        } else {
            renderer.setViewDimensions(width, height)
        }
    }

    /**
     * 销毁本地光标渲染器
     */
    fun destroyLocalCursorRenderer() {
        localCursorRenderer?.let {
            it.hide()
            it.destroy()
        }
        localCursorRenderer = null
    }

    /**
     * 设置是否启用本地光标渲染
     */
    fun setEnableLocalCursorRendering(enable: Boolean) {
        this.enableLocalCursorRendering = enable
        localCursorRenderer?.let {
            if (enable) it.show() else it.hide()
        }
    }

    override fun getActionIndex(): Int = actionIndex

    private fun isWithinTapBounds(touchX: Int, touchY: Int): Boolean {
        val xDelta = Math.abs(touchX - originalTouchX)
        val yDelta = Math.abs(touchY - originalTouchY)
        return xDelta <= TAP_MOVEMENT_THRESHOLD && yDelta <= TAP_MOVEMENT_THRESHOLD
    }

    private fun isTap(eventTime: Long): Boolean {
        if (confirmedDrag || confirmedMove || confirmedScroll) {
            return false
        }

        // If this input wasn't the last finger down, do not report
        // a tap. This ensures we don't report duplicate taps for each
        // finger on a multi-finger tap gesture
        if (actionIndex + 1 != maxPointerCountInGesture) {
            return false
        }

        val timeDelta = eventTime - originalTouchTime
        return isWithinTapBounds(lastTouchX, lastTouchY) && timeDelta <= TAP_TIME_THRESHOLD
    }

    private fun getMouseButtonIndex(): Byte {
        return if (actionIndex == 1) MouseButtonPacket.BUTTON_RIGHT else MouseButtonPacket.BUTTON_LEFT
    }

    /** Processes a touch-down and arms tap, double-tap, or drag recognition. */
    override fun touchDownEvent(eventX: Int, eventY: Int, eventTime: Long, isNewFinger: Boolean): Boolean {
        // Get the view dimensions to scale inputs on this touch
        xFactor = Game.REFERENCE_HORIZ_RES / targetView.width.toDouble() * sense
        yFactor = Game.REFERENCE_VERT_RES / targetView.height.toDouble() * sense

        originalTouchX = eventX
        lastTouchX = eventX
        originalTouchY = eventY
        lastTouchY = eventY

        if (isNewFinger) {
            gestureSmoothingPercent = smoothingPercent
            gestureTouchSlop = if (gestureSmoothingPercent > 0) {
                ViewConfiguration.get(targetView.context).scaledTouchSlop.toDouble()
            } else 0.0
            scrollScaler.reset()
            gestureScrollSpeedPercent = scrollSpeedPercent
            resetMotionSmoothing(eventX, eventY)
            // 新手势开始时，取消可能存在的未确认延迟单击
            cancelPendingSingleTap()
            //  新手势开始，丢弃上一手势尚未发出的排队拖拽按下
            discardQueuedDrag()
            //  新手势开始，取消任何可能存在的按住计时器
            cancelDoubleTapHoldTimer()

            maxPointerCountInGesture = pointerCount
            originalTouchTime = eventTime
            cancelled = false
            confirmedDrag = false
            confirmedMove = false
            confirmedScroll = false
            isDoubleClickDrag = false
            distanceMoved = 0.0

            isPotentialDoubleClick = false // 重置双击待定状态

            if (isMouseMoveOnlyEnabled) {
                confirmedMove = true
                return true
            }

            if (prefConfig.enableDoubleClickDrag) {
                val timeSinceLastTap = eventTime - lastTapUpTime
                val xDelta = Math.abs(eventX - lastTapUpX)
                val yDelta = Math.abs(eventY - lastTapUpY)

                if (actionIndex == 0 && timeSinceLastTap <= DOUBLE_TAP_TIME_THRESHOLD &&
                    xDelta <= DOUBLE_TAP_MOVEMENT_THRESHOLD && yDelta <= DOUBLE_TAP_MOVEMENT_THRESHOLD
                ) {
                    //  符合双击条件，取消第一次单击的发送，进入"待定"状态。
                    //  若最终确认为"双击按住"，第一击将不会发给主机
                    cancelPendingSingleTap() // 关键：阻止第一次单击事件发送
                    isPotentialDoubleClick = true
                    potentialSecondTapDownTime = eventTime
                    cancelDragTimer()

                    //  启动"按住确认拖拽"计时器
                    startDoubleTapHoldTimer()
                    return true
                }
            }

            if (actionIndex == 0) {
                // Start the timer for engaging a drag
                startDragTimer()
            }
        } else {
            resetMotionSmoothing(eventX, eventY)
        }

        return true
    }

    /** Completes the current gesture and delivers any queued click or drag sequence. */
    override fun touchUpEvent(eventX: Int, eventY: Int, eventTime: Long) {
        scrollScaler.reset()
        if (cancelled) {
            return
        }

        // 决策点1：如果在"待定"状态下抬起，说明用户意图是"双击"
        if (isPotentialDoubleClick) {
            //  用户抬起了，说明是双击，取消"按住确认拖拽"计时器
            cancelDoubleTapHoldTimer()

            isPotentialDoubleClick = false

            //  第一、二击进入合成点击队列依次交付：第一击立即按下，
            //  第二击按"第一次抬起至第二次按下"的真实间隔按下，
            //  每击均保持100ms按下时长，且不会被后续双击覆盖或取消
            val now = SystemClock.uptimeMillis()
            val secondClickDelay = (potentialSecondTapDownTime - lastTapUpTime).coerceAtLeast(0L)
            scheduleLeftClick(now, false)
            // 第一击保持100ms按下，第二击的目标时刻从第一击抬起后开始计算，
            // 因而不会因点击保持时间把真实的抬起到按下间隔压缩成0ms。
            scheduleLeftClick(now + SYNTHETIC_CLICK_HOLD_MS + secondClickDelay, false)

            // Invalidate the tap time to prevent a triple-tap from becoming a double-tap drag
            lastTapUpTime = 0
            return
        }

        if (isDoubleClickDrag) {
            finishLeftDragGesture()
            isDoubleClickDrag = false
            lastTapUpTime = 0
            return
        }

        cancelDragTimer()

        val buttonIndex = getMouseButtonIndex()

        if (confirmedDrag) {
            if (buttonIndex == MouseButtonPacket.BUTTON_LEFT) {
                finishLeftDragGesture()
            } else {
                sendMouseButtonUpProxy(buttonIndex) 
            }
            // 拖动结束后重置点击时间，避免影响后续的双指右键
            lastTapUpTime = 0
        } else if (isTap(eventTime)) {
            // 只有在双击拖拽功能开启时，才需要延迟单击以判断是否为双击
            if (prefConfig.enableDoubleClickDrag && buttonIndex == MouseButtonPacket.BUTTON_LEFT) {
                // 记录时间和位置，用于下一次的touchDown判断
                lastTapUpTime = eventTime
                lastTapUpX = eventX
                lastTapUpY = eventY

                // 延迟单击入队；若后续确认为双击（仅双击或双击按住）则被取消或征用，不发给主机
                scheduleLeftClick(eventTime + DOUBLE_TAP_TIME_THRESHOLD, true)
            } else {
                // 如果功能关闭，或者不是左键单击（如右键），则立即发送，不延迟
                lastTapUpTime = 0 // 清除非左键单击的记录

                sendMouseButtonDownProxy(buttonIndex) 

                // Release the mouse button in 100ms to allow for apps that use polling
                // to detect mouse button presses.
                val buttonUpRunnable = buttonUpRunnables[buttonIndex - 1]
                handler.removeCallbacks(buttonUpRunnable)
                handler.postDelayed(buttonUpRunnable, 100)
            }
        } else {
            // 无效点击，重置
            lastTapUpTime = 0
        }
    }

    /** Processes movement, buffering it when a left drag is waiting behind synthetic clicks. */
    override fun touchMoveEvent(eventX: Int, eventY: Int, eventTime: Long): Boolean {
        if (cancelled) {
            return true
        }

        // 决策点2：如果在"待定"状态下移动，说明用户意图是"双击拖拽"
        if (isPotentialDoubleClick) {
            val xDelta = Math.abs(eventX - originalTouchX)
            val yDelta = Math.abs(eventY - originalTouchY)
            if (xDelta > DRAG_START_THRESHOLD || yDelta > DRAG_START_THRESHOLD) {
                //  用户移动了，说明是拖拽，取消"按住确认拖拽"计时器
                cancelDoubleTapHoldTimer()
                //  确认是双击拖拽（不向主机发送双击），此时才请求鼠标按下
                isPotentialDoubleClick = false
                isDoubleClickDrag = true
                confirmedMove = true // 标记为已移动，避免后续逻辑冲突

                sendDragButtonDown()
            }
        }

        //  如果发生移动，说明不是单击，取消待处理的延迟单击
        if (!isWithinTapBounds(eventX, eventY)) {
            cancelPendingSingleTap()
        }

        if (eventX != lastTouchX || eventY != lastTouchY) {
            checkForConfirmedMove(eventX, eventY)
            checkForConfirmedScroll()

            if (actionIndex == 0) {
                if (TouchpadMotionSmoothing.appliesTo(
                        gestureSmoothingPercent, pointerCount, maxPointerCountInGesture,
                        confirmedMove, confirmedDrag, isDoubleClickDrag, isPotentialDoubleClick
                    )
                ) {
                    motionSmoothing.move(eventX, eventY, xFactor, yFactor)?.let {
                        sendDragMove(it.dx, it.dy)
                    }
                    lastTouchX = eventX
                    lastTouchY = eventY
                    return true
                }

                var deltaX = eventX - lastTouchX
                var deltaY = eventY - lastTouchY
                deltaX = Math.round(Math.abs(deltaX) * xFactor * if (eventX < lastTouchX) -1 else 1).toInt()
                deltaY = Math.round(Math.abs(deltaY) * yFactor * if (eventY < lastTouchY) -1 else 1).toInt()

                if (pointerCount == 2) {
                    if (confirmedScroll) {
                        scrollScaler.send(deltaY, gestureScrollSpeedPercent, conn::sendMouseHighResScroll)
                    }
                } else if (confirmedMove || isDoubleClickDrag || confirmedDrag) {
                    if (isDoubleClickDrag || (confirmedDrag && buttonIndexIsLeft())) {
                        if (dragButtonDownQueued) {
                            queuedDragMoves.add(QueuedDragMove(deltaX, deltaY))
                        } else {
                            sendDragMove(deltaX, deltaY)
                        }
                    } else {
                        sendDragMove(deltaX, deltaY)
                    }
                }

                // If the scaling factor ended up rounding deltas to zero, wait until they are
                // non-zero to update lastTouch that way devices that report small touch events often
                // will work correctly
                if (deltaX != 0) {
                    lastTouchX = eventX
                }
                if (deltaY != 0) {
                    lastTouchY = eventY
                }
                resetMotionSmoothing(lastTouchX, lastTouchY)
            } else {
                lastTouchX = eventX
                lastTouchY = eventY
            }
        }

        return true
    }

    /** Cancels the active gesture while allowing confirmed synthetic clicks to finish. */
    override fun cancelTouch() {
        scrollScaler.reset()
        cancelled = true

        cancelDragTimer()
        //  取消手势时丢弃未确认的延迟单击与尚未发出的拖拽按下；已确认的合成点击继续交付
        val leftDragWasSent = dragButtonDownSent
        discardQueuedDrag()
        dragButtonDownSent = false
        cancelPendingSingleTap()
        //  取消手势时，也要清理这个新计时器
        cancelDoubleTapHoldTimer()

        if (isDoubleClickDrag) {
            if (leftDragWasSent) {
                sendMouseButtonUpProxy(MouseButtonPacket.BUTTON_LEFT)
            }
            isDoubleClickDrag = false
        }

        if (confirmedDrag) {
            if (buttonIndexIsLeft()) {
                if (leftDragWasSent) {
                    sendMouseButtonUpProxy(MouseButtonPacket.BUTTON_LEFT)
                }
            } else {
                sendMouseButtonUpProxy(getMouseButtonIndex())
            }
        }

        confirmedMove = false
        confirmedDrag = false
        confirmedScroll = false
        lastTapUpTime = 0
        isPotentialDoubleClick = false
    }

    //  启动"按住确认拖拽"计时器的方法
    private fun startDoubleTapHoldTimer() {
        cancelDoubleTapHoldTimer() // 防御性取消
        doubleTapHoldRunnable = Runnable {
            // 计时器触发，说明用户按住不动，确认为拖拽（不向主机发送双击，只按下）
            if (isPotentialDoubleClick) {
                isPotentialDoubleClick = false
                isDoubleClickDrag = true
                confirmedMove = true
                sendDragButtonDown()
            }
        }
        handler.postDelayed(doubleTapHoldRunnable!!, DOUBLE_TAP_HOLD_TO_DRAG_THRESHOLD.toLong())
    }

    //  取消"按住确认拖拽"计时器的方法
    private fun cancelDoubleTapHoldTimer() {
        doubleTapHoldRunnable?.let { handler.removeCallbacks(it) }
        doubleTapHoldRunnable = null
    }

    private fun startDragTimer() {
        cancelDragTimer()
        handler.postDelayed(dragTimerRunnable, DRAG_TIME_THRESHOLD.toLong())
    }

    private fun cancelDragTimer() {
        handler.removeCallbacks(dragTimerRunnable)
    }

    //  把一个左键合成点击排入队列；downAt为期望按下时刻(uptimeMillis)
    /** Adds one synthetic left click to the FIFO queue and starts delivery if idle. */
    private fun scheduleLeftClick(downAt: Long, isPendingSingleTap: Boolean) {
        leftClickQueue.add(QueuedLeftClick(downAt, isPendingSingleTap))
        pumpLeftClicks()
    }

    //  依次交付队列中的点击：每次完整发送down+100ms up，再交付下一个
    /** Schedules the queue head without removing it until its button-down is sent. */
    private fun pumpLeftClicks() {
        if (leftSyntheticActive || leftSyntheticDownRunnable != null) {
            return
        }

        val next = leftClickQueue.peekFirst()
        if (next == null) {
            deliverQueuedDrag()
            return
        }

        val wait = next.downAt - SystemClock.uptimeMillis()
        val downRunnable = Runnable {
            leftSyntheticDownRunnable = null
            leftSyntheticDownClick = null
            // The queue item remains visible until its down is actually sent.
            // This keeps cancellation from removing a confirmed click's task.
            if (leftClickQueue.peekFirst() !== next) {
                pumpLeftClicks()
                return@Runnable
            }
            leftClickQueue.removeFirst()
            startLeftSyntheticClick()
        }
        leftSyntheticDownRunnable = downRunnable
        leftSyntheticDownClick = next
        if (wait > 0) {
            handler.postDelayed(downRunnable, wait)
        } else {
            downRunnable.run()
        }
    }

    /** Sends one queued click and schedules its independent button-up task. */
    private fun startLeftSyntheticClick() {
        leftSyntheticActive = true
        sendMouseButtonDownProxy(MouseButtonPacket.BUTTON_LEFT) 
        val upRunnable = Runnable {
            leftSyntheticUpRunnable = null
            sendMouseButtonUpProxy(MouseButtonPacket.BUTTON_LEFT) 
            leftSyntheticActive = false
            pumpLeftClicks()
        }
        leftSyntheticUpRunnable = upRunnable
        handler.postDelayed(upRunnable, SYNTHETIC_CLICK_HOLD_MS)
    }

    //  取消尚未交付的延迟单击（第一击被双击/拖拽征用时调用）
    /** Removes only unconfirmed single taps, preserving confirmed queued clicks. */
    private fun cancelPendingSingleTap() {
        val iterator = leftClickQueue.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().isPendingSingleTap) {
                iterator.remove()
            }
        }
        val scheduledClick = leftSyntheticDownClick
        if (scheduledClick?.isPendingSingleTap == true) {
            leftSyntheticDownRunnable?.let { handler.removeCallbacks(it) }
            leftSyntheticDownRunnable = null
            leftSyntheticDownClick = null
            if (leftClickQueue.peekFirst() === scheduledClick) {
                leftClickQueue.removeFirst()
            }
        }
        pumpLeftClicks()
    }

    //  发送拖拽的左键按下；若有合成点击在途/在队列中则排队，
    //  避免旧点击的延迟松键提前释放新拖拽
    /** Sends or queues a left drag press until preceding synthetic clicks complete. */
    private fun sendDragButtonDown() {
        if (dragButtonDownQueued || dragButtonDownSent) {
            return
        }
        if (leftSyntheticActive || leftSyntheticDownRunnable != null || !leftClickQueue.isEmpty() ||
            !completedQueuedDrags.isEmpty()
        ) {
            dragButtonDownQueued = true
        } else {
            sendMouseButtonDownProxy(MouseButtonPacket.BUTTON_LEFT)
            dragButtonDownSent = true
        }
    }

    /** Returns whether this context owns the primary left mouse button. */
    private fun buttonIndexIsLeft(): Boolean = getMouseButtonIndex() == MouseButtonPacket.BUTTON_LEFT

    /** Sends a drag movement using the same cursor mode as ordinary touch movement. */
    private fun sendDragMove(deltaX: Int, deltaY: Int) {
        val renderer = localCursorRenderer
        if (renderer != null && this.enableLocalCursorRendering) {
            renderer.updateCursorPosition(deltaX.toFloat(), deltaY.toFloat())
            val absPos = renderer.getCursorAbsolutePosition()
            conn.sendMousePosition(
                absPos[0].toInt().toShort(),
                absPos[1].toInt().toShort(),
                targetView.width.toShort(),
                targetView.height.toShort()
            )
        } else if (prefConfig.absoluteMouseMode) {
            conn.sendMouseMoveAsMousePosition(
                deltaX.toShort(),
                deltaY.toShort(),
                targetView.width.toShort(),
                targetView.height.toShort()
            )
        } else {
            conn.sendMouseMove(deltaX.toShort(), deltaY.toShort())
        }
    }

    /** Records or sends the drag release, preserving a queued drag's complete sequence. */
    private fun finishLeftDragGesture() {
        if (dragButtonDownQueued) {
            completedQueuedDrags.add(QueuedLeftDrag(queuedDragMoves.toList()))
            dragButtonDownQueued = false
            queuedDragMoves.clear()
            pumpLeftClicks()
        } else if (dragButtonDownSent) {
            sendMouseButtonUpProxy(MouseButtonPacket.BUTTON_LEFT)
            dragButtonDownSent = false
        }
    }

    /** Drops only the current undelivered drag without releasing a synthetic click. */
    private fun discardQueuedDrag() {
        dragButtonDownQueued = false
        queuedDragMoves.clear()
    }

    /** Delivers a queued drag press, buffered movement, and normal release in order. */
    private fun deliverQueuedDragSequence(drag: QueuedLeftDrag) {
        sendMouseButtonDownProxy(MouseButtonPacket.BUTTON_LEFT)
        dragButtonDownSent = true
        drag.moves.forEach { move -> sendDragMove(move.deltaX, move.deltaY) }
        sendMouseButtonUpProxy(MouseButtonPacket.BUTTON_LEFT)
        dragButtonDownSent = false
    }

    /** Delivers completed drags before the current still-active queued drag. */
    private fun deliverQueuedDrag() {
        while (!completedQueuedDrags.isEmpty()) {
            deliverQueuedDragSequence(completedQueuedDrags.removeFirst())
        }

        if (dragButtonDownQueued) {
            dragButtonDownQueued = false
            sendMouseButtonDownProxy(MouseButtonPacket.BUTTON_LEFT)
            dragButtonDownSent = true
            while (!queuedDragMoves.isEmpty()) {
                val move = queuedDragMoves.removeFirst()
                sendDragMove(move.deltaX, move.deltaY)
            }
        }
    }

    private fun checkForConfirmedMove(eventX: Int, eventY: Int) {
        if (confirmedMove || confirmedDrag || isPotentialDoubleClick) return
        if (!isWithinTapBounds(eventX, eventY)) {
            confirmedMove = true
            cancelDragTimer()
            return
        }
        distanceMoved += Math.sqrt(Math.pow((eventX - lastTouchX).toDouble(), 2.0) + Math.pow((eventY - lastTouchY).toDouble(), 2.0))
        if (distanceMoved >= TAP_DISTANCE_THRESHOLD) {
            confirmedMove = true
            cancelDragTimer()
        }
    }

    private fun checkForConfirmedScroll() {
        confirmedScroll = actionIndex == 0 && pointerCount == 2 && confirmedMove
    }

    override fun isCancelled(): Boolean = cancelled

    override fun setPointerCount(pointerCount: Int) {
        if (this.pointerCount != pointerCount) scrollScaler.reset()
        this.pointerCount = pointerCount

        if (pointerCount > maxPointerCountInGesture) {
            maxPointerCountInGesture = pointerCount
        }
    }

    fun adjustMsense(sense: Double) {
        this.sense = sense
    }

    fun adjustMotionSmoothing(percent: Int) {
        smoothingPercent = percent.coerceIn(0, 100)
    }

    fun adjustScrollSpeed(percent: Int) {
        scrollSpeedPercent = percent.coerceIn(1, 500)
    }

    companion object {
        private const val TAP_MOVEMENT_THRESHOLD = 40
        private const val TAP_DISTANCE_THRESHOLD = 50
        private const val TAP_TIME_THRESHOLD = 250
        private const val DRAG_TIME_THRESHOLD = 650
        private const val DRAG_START_THRESHOLD = 10
        //  定义双击后按住多久确认为拖拽
        private const val DOUBLE_TAP_HOLD_TO_DRAG_THRESHOLD = 200
        private const val SYNTHETIC_CLICK_HOLD_MS = 100L
        /** 定义双击时，两次点击位置的最大允许偏差 */
        private const val DOUBLE_TAP_MOVEMENT_THRESHOLD = 40

    }
}
