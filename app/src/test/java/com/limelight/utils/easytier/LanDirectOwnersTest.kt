package com.limelight.utils.easytier

import org.junit.Assert.*
import org.junit.Test

class LanDirectOwnersTest {
    @Test
    fun idleGraceIsSharedAndStartsOnlyAfterTheLastOwnerAndLaunch() {
        assertEquals(60_000L, LanDirectOwners.BACKGROUND_GRACE_MS)
        val owners = LanDirectOwners<Any>()
        val stream = owners.acquire(Any())
        assertNull(owners.park(0))
        owners.reserve("next", Any())
        assertTrue(owners.release(stream))
        assertNull(owners.park(0))
        val next = requireNotNull(owners.claim("next"))
        assertNull(owners.park(0))
        assertTrue(owners.release(next))
        assertNull(owners.park(1))
        val timeout = requireNotNull(owners.park(0))
        assertTrue(owners.isParked)
        assertNull(owners.park(0))
        assertTrue(owners.canExpire(timeout))
    }

    @Test
    fun returningAndLeavingAgainCannotExpireTheNewGracePeriod() {
        val owners = LanDirectOwners<Any>()
        val first = requireNotNull(owners.park(0))
        owners.resume()
        assertFalse(owners.canExpire(first))
        val use = owners.acquire(Any())
        assertFalse(owners.isParked)
        assertTrue(owners.release(use))
        val second = requireNotNull(owners.park(0))
        assertFalse(owners.canExpire(first))
        assertTrue(owners.canExpire(second))
        owners.reserve("new-launch", Any())
        assertFalse(owners.canExpire(second))
        assertFalse(owners.isParked)
    }

    @Test
    fun appListStaysUsableAfterTheStreamAndItsShutdownFinish() {
        val owners = LanDirectOwners<Any>()
        owners.reserve("list", Any())
        val list = requireNotNull(owners.claim("list"))
        owners.reserve("game", Any())
        val game = requireNotNull(owners.claim("game"))
        val stream = requireNotNull(owners.retain(game, ::Any))
        val startup = requireNotNull(owners.retain(stream, ::Any))

        assertTrue(owners.release(game))
        assertTrue(owners.release(stream))
        assertTrue(owners.release(startup))
        assertTrue(owners.contains(list))
        assertFalse(owners.isEmpty)
        assertTrue(owners.release(list))
        assertTrue(owners.isEmpty)
    }

    @Test
    fun timedOutOrDuplicatedLaunchCannotConsumeAnOwner() {
        val owners = LanDirectOwners<Any>()
        owners.reserve("launch", Any())
        assertFalse(owners.isEmpty)
        assertTrue(owners.expire("launch"))
        assertNull(owners.claim("launch"))
        assertTrue(owners.isEmpty)

        owners.reserve("fresh", Any())
        val claimed = requireNotNull(owners.claim("fresh"))
        assertFalse(owners.expire("fresh"))
        assertNull(owners.claim("fresh"))
        assertTrue(owners.contains(claimed))
        assertTrue(owners.release(claimed))
        assertFalse(owners.release(claimed))
        assertNull(owners.retain(claimed, ::Any))
        assertTrue(owners.isEmpty)
    }

    @Test
    fun lateReleaseFromOldInstanceCannotAffectTheNewOne() {
        val old = LanDirectOwners<Any>()
        old.reserve("old", Any())
        val retired = requireNotNull(old.claim("old"))

        val fresh = LanDirectOwners<Any>()
        fresh.reserve("fresh", Any())
        val current = requireNotNull(fresh.claim("fresh"))
        assertFalse(fresh.release(retired))
        assertTrue(fresh.contains(current))
    }

    @Test
    fun hostListKeepsTheSameInstanceWhenItsDirectChildCloses() {
        val owners = LanDirectOwners<Any>()
        val list = owners.acquire(Any())
        owners.reserve("open", Any())
        val apps = requireNotNull(owners.claim("open"))
        assertTrue(owners.release(apps))
        assertFalse(owners.isEmpty)

        owners.reserve("reopen", Any())
        val reopened = requireNotNull(owners.claim("reopen"))
        assertTrue(owners.release(list))
        assertFalse(owners.isEmpty)
        assertTrue(owners.release(reopened))
        assertTrue(owners.isEmpty)
    }
}
