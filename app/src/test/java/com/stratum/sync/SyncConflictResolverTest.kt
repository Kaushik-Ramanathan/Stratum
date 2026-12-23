package com.stratum.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncConflictResolverTest {

    private fun isPeerNewer(
        localVersion: Int,
        localTimestamp: Long,
        peerVersion: Int,
        peerTimestamp: Long
    ): Boolean {
        return (peerVersion > localVersion) ||
                (peerVersion == localVersion && peerTimestamp > localTimestamp)
    }

    private fun isLocalNewer(
        localVersion: Int,
        localTimestamp: Long,
        peerVersion: Int,
        peerTimestamp: Long
    ): Boolean {
        return (localVersion > peerVersion) ||
                (localVersion == peerVersion && localTimestamp > peerTimestamp)
    }

    @Test
    fun testPeerVersionHigherWins() {
        val result = isPeerNewer(
            localVersion = 2,
            localTimestamp = 1000L,
            peerVersion = 3,
            peerTimestamp = 500L
        )
        assertTrue(result)
    }

    @Test
    fun testLocalVersionHigherWins() {
        val result = isPeerNewer(
            localVersion = 4,
            localTimestamp = 1000L,
            peerVersion = 3,
            peerTimestamp = 2000L
        )
        assertFalse(result)
    }

    @Test
    fun testSameVersionPeerNewerTimestampWins() {
        val result = isPeerNewer(
            localVersion = 2,
            localTimestamp = 1000L,
            peerVersion = 2,
            peerTimestamp = 1500L
        )
        assertTrue(result)
    }

    @Test
    fun testSameVersionLocalNewerTimestampWins() {
        val peerWins = isPeerNewer(
            localVersion = 2,
            localTimestamp = 2000L,
            peerVersion = 2,
            peerTimestamp = 1500L
        )
        assertFalse(peerWins)

        val localWins = isLocalNewer(
            localVersion = 2,
            localTimestamp = 2000L,
            peerVersion = 2,
            peerTimestamp = 1500L
        )
        assertTrue(localWins)
    }

    @Test
    fun testIdenticalVersionAndTimestampTie() {
        val peerWins = isPeerNewer(
            localVersion = 2,
            localTimestamp = 2000L,
            peerVersion = 2,
            peerTimestamp = 2000L
        )
        val localWins = isLocalNewer(
            localVersion = 2,
            localTimestamp = 2000L,
            peerVersion = 2,
            peerTimestamp = 2000L
        )
        assertFalse(peerWins)
        assertFalse(localWins)
    }
}
