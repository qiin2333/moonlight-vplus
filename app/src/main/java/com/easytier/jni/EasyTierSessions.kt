package com.easytier.jni

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class EasyTierSessions {
    private val current = MutableStateFlow<Long?>(null)
    val requested = current.asStateFlow()
    private val failedOwner = MutableStateFlow<Long?>(null)
    val failedStop = failedOwner.asStateFlow()
    private var sequence = 0L
    private var closeSession: (() -> Boolean)? = null

    fun request(): Long? {
        if (current.value != null) return null
        return (++sequence).also { current.value = it }
    }

    fun attach(token: Long, close: () -> Boolean): Boolean {
        if (current.value != token) return false
        closeSession = close
        return true
    }

    fun finish(token: Long?) {
        if (token != null && current.value == token) {
            closeSession = null
            current.value = null
            failedOwner.value = null
        }
    }

    // Cleanup may also run directly from the VPN lifecycle, without a user stop request.
    fun completeStop(token: Long?, stopped: Boolean): Boolean {
        if (stopped) finish(token)
        else if (token != null && current.value == token) failedOwner.value = token
        return stopped
    }

    fun stop(token: Long? = current.value): Boolean {
        if (token == null || token != current.value) return true
        return completeStop(token, closeSession?.invoke() != false)
    }
}
