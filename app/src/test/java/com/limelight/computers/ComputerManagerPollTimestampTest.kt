package com.limelight.computers

import org.junit.Assert.assertEquals
import org.junit.Test

class ComputerManagerPollTimestampTest {
    @Test
    fun baselineIncludesARecentPollBeforeItIsCommittedToTheHostTuple() {
        assertEquals(120L, latestKnownHostPollMs(100L, listOf(90L, 120L, 110L)))
    }

    @Test
    fun reusedOlderObservationDoesNotAdvanceThePollTimestamp() {
        assertEquals(100L, pollTimestampForCommitMs(100L, 90L, 130L))
    }

    @Test
    fun freshNetworkObservationAdvancesThePollTimestamp() {
        assertEquals(120L, pollTimestampForCommitMs(100L, 120L, 130L))
    }

    @Test
    fun confirmedOfflinePollUsesItsCompletionTime() {
        assertEquals(130L, pollTimestampForCommitMs(100L, null, 130L))
    }
}
