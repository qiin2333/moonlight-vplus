package com.limelight.binding.input.touchpad

import com.limelight.nvstream.jni.MoonBridge

/** Mirrors LI_FF_TOUCHPAD_EVENTS from the locked Limelight.h (not exposed by MoonBridge). */
internal const val SCREEN_TOUCHPAD_HOST_FEATURE_EVENTS = 0x10

internal const val SCREEN_TOUCHPAD_CANCEL_WIDTH_MM: Short = 120
internal const val SCREEN_TOUCHPAD_CANCEL_HEIGHT_MM: Short = 70

internal val SCREEN_TOUCHPAD_CANCEL_RETRY_DELAYS_MS = longArrayOf(16L, 50L, 100L)

internal fun <T : Any> activeScreenTouchpadConnection(
    connected: Boolean,
    connection: T?
): T? = if (connected) connection else null

internal fun isHostScreenNativeTouchpadSupported(
    hasConnection: Boolean,
    frameEventsAdvertised: Boolean,
    runtimeUnsupported: Boolean
): Boolean = hasConnection && !runtimeUnsupported && frameEventsAdvertised

internal fun isScreenNativeTouchpadActiveForPreferences(
    hostSupported: Boolean,
    screenNativeTouchpad: Boolean,
    touchscreenTrackpad: Boolean,
    nativeMousePointer: Boolean,
    screenDs5Touchpad: Boolean
): Boolean = hostSupported &&
    screenNativeTouchpad &&
    touchscreenTrackpad &&
    !nativeMousePointer &&
    !screenDs5Touchpad

/** Scheduler abstraction so the cancel/retry policy stays JVM-testable and single-task. */
internal interface ScreenTouchpadDelayedScheduler {
    fun schedule(delayMs: Long, task: Runnable)
    fun cancel()
}

/** Keeps one pending delayed task and drops stale posted callbacks without running them. */
internal class ScreenTouchpadSerialScheduler(
    private val postDelayed: (Runnable, Long) -> Unit,
    private val removeCallbacks: (Runnable) -> Unit
) : ScreenTouchpadDelayedScheduler {
    private var pendingTask: Runnable? = null

    override fun schedule(delayMs: Long, task: Runnable) {
        cancel()
        val wrapped = object : Runnable {
            override fun run() {
                if (pendingTask !== this) {
                    return
                }
                pendingTask = null
                task.run()
            }
        }
        pendingTask = wrapped
        postDelayed(wrapped, delayMs)
    }

    override fun cancel() {
        pendingTask?.let(removeCallbacks)
        pendingTask = null
    }
}

/**
 * Transport policy shared by the screen-native touchpad route:
 * - normal frames still go through the frame capability (checked by the controller);
 * - global cancel prefers single-point CANCEL_ALL when the host advertises LI_FF_TOUCHPAD_EVENTS
 *   and falls back to the frame CANCEL_ALL only for frame-only hosts or an explicit
 *   LI_ERR_UNSUPPORTED result;
 * - failed release frames / CANCEL_ALL keep a connection-scoped pending cleanup flag and retry
 *   the global cancel a bounded number of times through one delayed main-thread task.
 */
internal class ScreenNativeTouchpadTransportPolicy<T : Any>(
    private val scheduler: ScreenTouchpadDelayedScheduler,
    private val currentConnection: () -> T?,
    private val hostFeatureFlags: () -> Int,
    private val sendFrame: (T, List<Contact>, Short, Short, Byte) -> Int,
    private val sendLegacyCancel: (T, Short, Short) -> Int,
    private val sendFrameCancel: (T, Short, Short) -> Int,
    retryDelaysMs: LongArray = SCREEN_TOUCHPAD_CANCEL_RETRY_DELAYS_MS
) {
    private val retryDelays = retryDelaysMs.copyOf()
    private var pendingCleanup = false
    private var pendingConnection: T? = null
    private var pendingWidthMm: Short = SCREEN_TOUCHPAD_CANCEL_WIDTH_MM
    private var pendingHeightMm: Short = SCREEN_TOUCHPAD_CANCEL_HEIGHT_MM
    private var nextRetryIndex = 0
    private var retryScheduled = false
    private var retryGeneration = 0L
    private var legacyCancelUnsupported = false

    internal val hasPendingCleanup: Boolean
        get() = pendingCleanup

    internal fun sendFrame(
        connection: T,
        contacts: List<Contact>,
        widthMm: Short,
        heightMm: Short,
        buttonState: Byte
    ): Int {
        if (contacts.isEmpty()) {
            return 0
        }
        val result = sendFrame.invoke(connection, contacts, widthMm, heightMm, buttonState)
        if (result != 0 && contacts.any { it.isReleaseEvent() }) {
            onReleaseFailure(connection, widthMm, heightMm)
        }
        return result
    }

    /**
     * Attempts an immediate global cancel for [currentConnection]. A failure records the
     * connection-scoped pending cleanup state and schedules bounded retries.
     */
    internal fun cancelNow(
        widthMm: Short = SCREEN_TOUCHPAD_CANCEL_WIDTH_MM,
        heightMm: Short = SCREEN_TOUCHPAD_CANCEL_HEIGHT_MM
    ): Boolean {
        val connection = currentConnection()
        dropPendingIfStale(connection)
        if (connection == null) {
            return true
        }
        val ok = dispatchCancel(connection, hostFeatureFlags(), widthMm, heightMm)
        if (ok) {
            if (pendingCleanup && pendingConnection === connection) {
                clearPendingCleanup()
            }
            return true
        }
        markPending(connection, widthMm, heightMm)
        return false
    }

    /**
     * Called before a new native touchpad DOWN is forwarded. Returns false when a pending
     * cleanup for the same connection still cannot be cleared, so the caller must swallow
     * that gesture sequence.
     */
    internal fun handleNewNativeDown(): Boolean {
        if (!pendingCleanup) {
            return true
        }
        val connection = currentConnection()
        val pending = pendingConnection
        if (connection == null || pending == null || connection !== pending) {
            clearPendingCleanup()
            return true
        }
        val ok = dispatchCancel(connection, hostFeatureFlags(), pendingWidthMm, pendingHeightMm)
        if (ok) {
            clearPendingCleanup()
            return true
        }
        return false
    }

    /** Drops pending cleanup when the connection was replaced or disconnected. */
    internal fun syncConnection() {
        dropPendingIfStale(currentConnection())
    }

    /** Resets connection-scoped state for a brand-new session; never resends to the new one. */
    internal fun resetForNewConnection() {
        clearPendingCleanup()
        legacyCancelUnsupported = false
    }

    private fun onReleaseFailure(connection: T, widthMm: Short, heightMm: Short) {
        val current = currentConnection()
        if (current == null || current !== connection) {
            return
        }
        markPending(connection, widthMm, heightMm)
    }

    private fun markPending(connection: T, widthMm: Short, heightMm: Short) {
        if (pendingCleanup && pendingConnection === connection) {
            return
        }
        if (pendingCleanup) {
            clearPendingCleanup()
        }
        pendingCleanup = true
        pendingConnection = connection
        pendingWidthMm = widthMm
        pendingHeightMm = heightMm
        nextRetryIndex = 0
        scheduleNextRetry()
    }

    private fun dropPendingIfStale(connection: T?) {
        if (!pendingCleanup) {
            return
        }
        if (connection == null || connection !== pendingConnection) {
            clearPendingCleanup()
        }
    }

    private fun clearPendingCleanup() {
        pendingCleanup = false
        pendingConnection = null
        pendingWidthMm = SCREEN_TOUCHPAD_CANCEL_WIDTH_MM
        pendingHeightMm = SCREEN_TOUCHPAD_CANCEL_HEIGHT_MM
        nextRetryIndex = 0
        retryScheduled = false
        retryGeneration++
        scheduler.cancel()
    }

    private fun scheduleNextRetry() {
        if (nextRetryIndex >= retryDelays.size) {
            retryScheduled = false
            return
        }
        val delayMs = retryDelays[nextRetryIndex]
        nextRetryIndex++
        val generation = ++retryGeneration
        retryScheduled = true
        scheduler.cancel()
        scheduler.schedule(delayMs, Runnable { onRetry(generation) })
    }

    private fun onRetry(generation: Long) {
        if (!pendingCleanup || !retryScheduled || generation != retryGeneration) {
            return
        }
        retryScheduled = false
        val connection = pendingConnection
        val current = currentConnection()
        if (connection == null || current == null || current !== connection) {
            clearPendingCleanup()
            return
        }
        val ok = dispatchCancel(connection, hostFeatureFlags(), pendingWidthMm, pendingHeightMm)
        if (ok) {
            clearPendingCleanup()
        } else {
            scheduleNextRetry()
        }
    }

    private fun dispatchCancel(
        connection: T,
        featureFlags: Int,
        widthMm: Short,
        heightMm: Short
    ): Boolean {
        val hasFrame = (featureFlags and MoonBridge.LI_FF_TOUCHPAD_FRAME_EVENTS) != 0
        val hasLegacy = (featureFlags and SCREEN_TOUCHPAD_HOST_FEATURE_EVENTS) != 0
        if (!hasFrame && !hasLegacy) {
            return true
        }
        if (hasLegacy && !legacyCancelUnsupported) {
            val legacyResult = sendLegacyCancel.invoke(connection, widthMm, heightMm)
            if (legacyResult == 0) {
                return true
            }
            if (legacyResult != MoonBridge.LI_ERR_UNSUPPORTED) {
                // Ordinary enqueue failures retry the same protocol instead of switching.
                return false
            }
            legacyCancelUnsupported = true
            if (!hasFrame) {
                return false
            }
        }
        if (!hasFrame) {
            return false
        }
        return sendFrameCancel.invoke(connection, widthMm, heightMm) == 0
    }

    private fun Contact.isReleaseEvent(): Boolean =
        eventType == MoonBridge.LI_TOUCH_EVENT_UP ||
            eventType == MoonBridge.LI_TOUCH_EVENT_CANCEL ||
            eventType == MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL
}
