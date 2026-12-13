package com.limelight.nvstream.http

import okhttp3.Call
import okhttp3.Response
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** One monotonic deadline shared by discovery and its dependent request. */
internal class HttpRequestDeadline(
    timeout: Long,
    unit: TimeUnit,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private val deadline = nanoTime() + unit.toNanos(timeout)
    private val currentCall = AtomicReference<Call?>()
    @Volatile private var cancelled = false

    val isExpired: Boolean
        get() = deadline - nanoTime() <= 0

    val remainingNanos: Long
        get() = deadline - nanoTime()

    internal fun applyTo(call: Call): Call {
        if (deadline - nanoTime() <= 0) throw InterruptedIOException("HTTP operation timed out")
        call.timeout().deadlineNanoTime(deadline)
        return call
    }

    fun execute(call: Call): Response {
        currentCall.set(call)
        if (cancelled) call.cancel()
        return applyTo(call).execute()
    }

    fun cancel() {
        cancelled = true
        currentCall.get()?.cancel()
    }
}
