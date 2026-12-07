package com.limelight.utils.easytier

/** The runtime serializes these transitions with publication of its native instance. */
internal class LanDirectOwners<T : Any> {
    private val pending = mutableMapOf<String, T>()
    private val inUse = mutableSetOf<T>()
    val isEmpty: Boolean get() = pending.isEmpty() && inUse.isEmpty()

    fun reserve(claim: String, owner: T) {
        pending[claim] = owner
    }

    fun claim(claim: String): T? = pending.remove(claim)?.also { inUse.add(it) }

    fun expire(claim: String): Boolean = pending.remove(claim) != null

    fun contains(owner: T): Boolean = owner in inUse

    fun acquire(owner: T): T = owner.also { inUse.add(it) }

    fun retain(owner: T, create: () -> T): T? =
        if (contains(owner)) acquire(create()) else null

    fun release(owner: T): Boolean = inUse.remove(owner)
}
