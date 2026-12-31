package com.limelight.utils.easytier

/** Foreground attempts only. A failed connection says nothing about the validity of a grant. */
internal class RemoteFailureHints {
    private val failedHosts = mutableSetOf<String>()

    fun failed(uuid: String): Boolean = !failedHosts.add(uuid)

    fun reset(uuid: String) {
        failedHosts.remove(uuid)
    }
}
