package com.limelight.binding.input

internal class ControllerArrivalTracker(initiallyReported: Boolean = false) {
    private companion object {
        const val SUCCESS = 0
    }

    private enum class State { NEW, REPORTED, REFRESH_PENDING, WITHDRAWN }

    @Volatile private var state = if (initiallyReported) State.REPORTED else State.NEW
    val isReported: Boolean get() = state == State.REPORTED || state == State.REFRESH_PENDING
    val needsReport: Boolean get() = state != State.REPORTED
    val refreshPending: Boolean get() = state == State.REFRESH_PENDING || state == State.WITHDRAWN

    fun recordRefresh(result: Int, slotPresent: Boolean): Boolean {
        state = when {
            result == SUCCESS -> State.REPORTED
            slotPresent -> State.REFRESH_PENDING
            else -> State.WITHDRAWN
        }
        return result == SUCCESS
    }

    fun recordAttempt(result: Int): Boolean {
        if (result == SUCCESS) {
            markReported()
        }
        return isReported
    }

    fun markReported() {
        state = State.REPORTED
    }

    fun copyFrom(other: ControllerArrivalTracker) { state = other.state }

    fun reset() { state = State.NEW }
}
