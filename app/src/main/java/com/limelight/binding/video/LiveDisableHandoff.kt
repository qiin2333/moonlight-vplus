package com.limelight.binding.video

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates race-free completion ownership between the caller of
 * [MediaCodecDecoderRenderer.switchToDirectOutputSurfaceLive] and the async
 * codec-handler runnable.
 *
 * - `runState`: 0 = PENDING, 1 = RUNNING, 2 = CANCELLED
 * - `completionOwner`: 0 = UNCLAIMED, 1 = DELEGATED_TO_RUNNABLE, 2 = CLAIMED_BY_CALLER
 */
internal class LiveDisableHandoff {
    private val runState = AtomicInteger(RUN_PENDING)
    private val completionOwner = AtomicInteger(OWNER_UNCLAIMED)
    private val succeeded = AtomicBoolean(false)

    fun tryStartRunnable(): Boolean = runState.compareAndSet(RUN_PENDING, RUN_RUNNING)

    fun tryCancelPending(): Boolean = runState.compareAndSet(RUN_PENDING, RUN_CANCELLED)

    /**
     * Called by the runnable right after finishing `setOutputSurface` (or catching failure).
     * Returns `true` when the runnable must invoke `onLateComplete(result)` because the
     * caller already timed out or was interrupted and delegated completion.
     */
    fun finishRunnable(result: Boolean): Boolean {
        succeeded.set(result)
        return if (completionOwner.compareAndSet(OWNER_UNCLAIMED, OWNER_CALLER)) {
            false
        } else {
            completionOwner.get() == OWNER_RUNNABLE
        }
    }

    /**
     * Called by the caller after the RUNNING wait expires or is interrupted.
     * Returns a non-null Boolean if the runnable already won completion and the caller
     * should return that result directly; returns `null` when delegated to `onLateComplete`.
     */
    fun delegateOrTakeResult(): Boolean? =
        if (completionOwner.compareAndSet(OWNER_UNCLAIMED, OWNER_RUNNABLE)) {
            null
        } else {
            succeeded.get()
        }

    fun didSucceed(): Boolean = succeeded.get()

    companion object {
        private const val RUN_PENDING = 0
        private const val RUN_RUNNING = 1
        private const val RUN_CANCELLED = 2

        private const val OWNER_UNCLAIMED = 0
        private const val OWNER_RUNNABLE = 1
        private const val OWNER_CALLER = 2
    }
}
