package com.limelight.binding.input.advance_setting.element

/**
 * Tracks which actual input handlers own a logical input channel.
 *
 * Sources are compared by identity, so two buttons (or two macro runs) bound to the
 * same key/mouse button/gamepad bit/scroll direction stay independent. The caller
 * emits a logical down only when [press] returns true (first owner) and a logical up
 * only when [release] returns true (last owner).
 */
internal class CrownInputOwners {
    enum class Kind {
        KEY,
        MOUSE,
        GAMEPAD,
        TRIGGER,
        SCROLL
    }

    data class Channel(val kind: Kind, val value: Int)

    private val ownersByChannel = LinkedHashMap<Channel, MutableList<Any>>()

    fun press(owner: Any, channel: Channel): Boolean {
        val owners = ownersByChannel[channel]
        if (owners == null) {
            ownersByChannel[channel] = mutableListOf(owner)
            return true
        }
        if (owners.any { it === owner }) return false
        owners.add(owner)
        return false
    }

    fun release(owner: Any, channel: Channel): Boolean {
        val owners = ownersByChannel[channel] ?: return false
        val index = owners.indexOfFirst { it === owner }
        if (index < 0) return false
        owners.removeAt(index)
        if (owners.isNotEmpty()) return false
        ownersByChannel.remove(channel)
        return true
    }

    fun isHeld(channel: Channel): Boolean = !ownersByChannel[channel].isNullOrEmpty()

    fun ownersOf(channel: Channel): List<Any> = ownersByChannel[channel]?.toList() ?: emptyList()

    fun activeChannels(): List<Channel> = ownersByChannel.keys.toList()

    /** Releases every channel owned by one source; returns channels that became inactive. */
    fun releaseOwner(owner: Any): List<Channel> {
        val released = mutableListOf<Channel>()
        val iterator = ownersByChannel.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val owners = entry.value
            if (owners.removeAll { it === owner } && owners.isEmpty()) {
                released.add(entry.key)
                iterator.remove()
            }
        }
        return released
    }

    /** Clears all owners and returns a snapshot of the channels that must be logically released. */
    fun clear(): List<Channel> {
        val active = ownersByChannel.keys.toList()
        ownersByChannel.clear()
        return active
    }

    fun activeGamepadMask(): Int {
        var mask = 0
        for ((channel, owners) in ownersByChannel) {
            if (channel.kind == Kind.GAMEPAD && owners.isNotEmpty()) {
                mask = mask or channel.value
            }
        }
        return mask
    }
}

/** One handler per tag for the lifetime of a single macro run. */
internal class CrownSourceCache<T : Any>(private val factory: (String) -> T) {
    private val sources = LinkedHashMap<String, T>()

    fun get(tag: String): T = sources.getOrPut(tag) { factory(tag) }
}
