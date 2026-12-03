package com.easytier.jni

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class EasyTierSessions {
    private val current = MutableStateFlow<Long?>(null)
    val requested = current.asStateFlow()
    private var sequence = 0L
    private var closeSession: (() -> Unit)? = null

    fun request(): Long? {
        if (current.value != null) return null
        return (++sequence).also { current.value = it }
    }

    fun attach(token: Long, close: () -> Unit): Boolean {
        if (current.value != token) return false
        closeSession = close
        return true
    }

    fun finish(token: Long?) {
        if (token != null && current.value == token) {
            closeSession = null
            current.value = null
        }
    }

    fun stop(token: Long? = current.value) {
        if (token == null || token != current.value) return
        val close = closeSession
        finish(token)
        close?.invoke()
    }
}
