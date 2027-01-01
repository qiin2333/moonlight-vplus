package com.limelight.utils.easytier

/** The runtime serializes these transitions with publication of its native instance. */
internal class LanDirectOwners<T : Any> {
    companion object {
        const val BACKGROUND_GRACE_MS = 60_000L
    }

    private val pending = mutableMapOf<String, T>()
    private val inUse = mutableSetOf<T>()
    val isEmpty: Boolean get() = pending.isEmpty() && inUse.isEmpty()

    // A fresh ticket for each idle period prevents an old timeout from retiring a reopened route.
    @Volatile private var idleTicket: Any? = null
    val isParked: Boolean get() = idleTicket != null

    fun park(pendingOpens: Int): Any? {
        if (isParked || !isEmpty || pendingOpens != 0) return null
        return Any().also { idleTicket = it }
    }

    fun resume() {
        idleTicket = null
    }

    fun canExpire(ticket: Any): Boolean = idleTicket === ticket && isEmpty

    fun reserve(claim: String, owner: T) {
        resume()
        pending[claim] = owner
    }

    fun claim(claim: String): T? = pending.remove(claim)?.also { inUse.add(it) }

    fun expire(claim: String): Boolean = pending.remove(claim) != null

    fun contains(owner: T): Boolean = owner in inUse

    fun acquire(owner: T): T {
        resume()
        inUse.add(owner)
        return owner
    }

    fun retain(owner: T, create: () -> T): T? =
        if (contains(owner)) acquire(create()) else null

    fun release(owner: T): Boolean = inUse.remove(owner)
}
