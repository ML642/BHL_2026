package app.rubblemesh.mesh

import app.rubblemesh.protocol.NodeId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PeerPolicyTest {
    private val policy = PeerPolicy(jitterMs = 0)
    private val small = NodeId.fromHex("0100000000aa")
    private val big = NodeId.fromHex("ff00000000aa")
    private val other = NodeId.fromHex("5500000000aa")

    @Test
    fun onlyTheSmallerNodeIdInitiatesAtOnce() {
        assertTrue(policy.isInitiator(small, big))
        assertFalse(policy.isInitiator(big, small))
        val fallbackAt = 1_000 + policy.fallbackDelay()
        assertEquals(0L, policy.initiateAt(small, big, fallbackAt, retryAt = 0))
        assertEquals("larger waits 20 s for a call", 21_000L, policy.initiateAt(big, small, fallbackAt, retryAt = 0))
        assertEquals("backoff still applies", 50_000L, policy.initiateAt(small, big, fallbackAt, retryAt = 50_000))
    }

    @Test
    fun jitterAddsUpTo5sToBackoffAndFallback() {
        val jittered = PeerPolicy(random = Random(42))
        val retries = List(200) { jittered.retryDelay(3) }
        val fallbacks = List(200) { jittered.fallbackDelay() }
        assertTrue(retries.all { it in 9_000L..14_000L })
        assertTrue(fallbacks.all { it in 20_000L..25_000L })
        assertTrue("phones must not retry in lockstep", retries.distinct().size > 50)
        assertTrue(fallbacks.distinct().size > 50)
    }

    @Test
    fun retryBackoffIsCappedAt30s() {
        assertEquals(3_000L, policy.retryDelay(0))
        assertEquals(3_000L, policy.retryDelay(1))
        assertEquals(9_000L, policy.retryDelay(3))
        assertEquals(30_000L, policy.retryDelay(50))
    }

    @Test
    fun nullAllowListAllowsEveryoneAndEmptyBlocksAll() {
        assertTrue(policy.allows(null, big))
        assertFalse(policy.allows(emptySet(), big))
        assertTrue(policy.allows(setOf(big), big))
        assertFalse(policy.allows(setOf(small), big))
    }

    @Test
    fun incomingIsRejectedWhenBlockedDuplicateOrFull() {
        assertEquals("not on allow-list", policy.incomingRejectReason(allowed = false, alreadyLinked = false, activeLinks = 0))
        assertEquals("already linked", policy.incomingRejectReason(allowed = true, alreadyLinked = true, activeLinks = 1))
        assertNotNull(policy.incomingRejectReason(allowed = true, alreadyLinked = false, activeLinks = 3))
        assertNull(policy.incomingRejectReason(allowed = true, alreadyLinked = false, activeLinks = 2))
    }

    @Test
    fun rotatesOnlyAQuietLinkForAPeerWithDifferentData() {
        val links = listOf(
            PeerPolicy.LinkActivity(small, lastActivityAt = 10_000),
            PeerPolicy.LinkActivity(big, lastActivityAt = 1_000),
            PeerPolicy.LinkActivity(other, lastActivityAt = 50_000),
        )
        assertEquals(big, policy.linkToRotate(links, "aaaa", "bbbb", now = 60_000))
        assertNull("same data: nothing to gain", policy.linkToRotate(links, "aaaa", "aaaa", now = 60_000))
        assertNull("unknown data: keep links", policy.linkToRotate(links, "aaaa", null, now = 60_000))
        assertNull("no link quiet for 30 s", policy.linkToRotate(links, "aaaa", "bbbb", now = 25_000))
        assertNull("free slot: no rotation", policy.linkToRotate(links.take(2), "aaaa", "bbbb", now = 60_000))
    }
}
