package com.limelight.ui

internal class WorkshopTimeline {
    private companion object {
        const val FPS = 24
    }

    fun nextDelay(elapsedMs: Long): Long {
        val next = elapsedMs * FPS / 1000 + 1
        return (next * 1000 + FPS - 1) / FPS - elapsedMs
    }

    var assembly = 0f
        private set
    var elapsed = 0f
        private set
    var outro = 0f
        private set
    var active = false
        private set
    private var target = 0f
    private var inspected = false
    val finished get() = outro >= 1f

    fun download(percent: Int?, running: Boolean) {
        if (inspected) return
        active = running
        if (percent == null) return
        target = percent.coerceIn(0, 100) / 100f
        if (target < assembly || !running) assembly = target
    }

    fun inspect(animate: Boolean) {
        inspected = true
        target = 1f
        active = animate
        if (!animate) snap()
    }

    fun snap() {
        assembly = target
        if (inspected) outro = 1f
    }

    fun advance(ms: Long) {
        if (!active || finished) return
        val dt = ms / 1000f
        elapsed += dt
        if (inspected) {
            assembly = (assembly + dt * 4).coerceAtMost(1f)
            if (assembly == 1f) outro = (outro + dt).coerceAtMost(1f)
        } else {
            // Ease large jumps without inventing progress on slow or stalled downloads.
            assembly += ((target - assembly) * (dt * 9).coerceAtMost(1f)).coerceAtMost(dt * 1.5f)
            if (target - assembly < 0.0001f) assembly = target
        }
    }
}
