package app.rubblemesh.mesh

import app.rubblemesh.protocol.NodeId
import kotlin.random.Random

/**
 * Who connects to whom, and when (SPEC §9.2, §9.5). Pure rules, unit-tested; [NearbyTransport] applies them.
 *
 * Links stay open after the initial sync (see SPEC D13), so a node with all slots taken would never meet a new
 * peer. [linkToRotate] frees a slot from a quiet link when a peer with different data is waiting.
 */
class PeerPolicy(
    val maxLinks: Int = 3,
    private val fallbackInitiateMs: Long = 20_000,
    private val retryStepMs: Long = 3_000,
    private val retryCapMs: Long = 30_000,
    private val rotateIdleMs: Long = 30_000,
    private val jitterMs: Long = 5_000,
    private val random: Random = Random.Default,
) {
    /** Only the smaller nodeId calls requestConnection; the larger one after 20 s without a call. */
    fun isInitiator(self: NodeId, peer: NodeId): Boolean = self < peer

    /**
     * Earliest time (elapsed ms) we may call requestConnection for [peer]. [fallbackAt] is when the larger node may
     * call: now + [fallbackDelay], set when the peer is found or a link ends.
     */
    fun initiateAt(self: NodeId, peer: NodeId, fallbackAt: Long, retryAt: Long): Long {
        val tieBreak = if (isInitiator(self, peer)) 0L else fallbackAt
        return maxOf(retryAt, tieBreak)
    }

    /** 20 s plus jitter: how long the larger node waits for a call before it calls itself. */
    fun fallbackDelay(): Long = fallbackInitiateMs + jitter()

    /**
     * Backoff 3 s, 6 s, 9 s … capped at 30 s, plus jitter; after a clean disconnect wait one step.
     * The jitter keeps two phones from calling each other, or the same third phone, in lockstep: a phone that is
     * calling over Bluetooth cannot answer a call (field logs: every failed call overlapped a call from the callee).
     * Draw it once and store the result; drawing it again on every check would keep moving the deadline.
     */
    fun retryDelay(failures: Int): Long =
        (if (failures <= 0) retryStepMs else minOf(retryStepMs * failures, retryCapMs)) + jitter()

    private fun jitter(): Long = if (jitterMs <= 0) 0 else random.nextLong(jitterMs + 1)

    /** Null allow-list means unrestricted (demo topology off); non-null allows only listed peers (empty = none). */
    fun allows(allowList: Set<NodeId>?, peer: NodeId): Boolean = allowList == null || peer in allowList

    /** @return why an incoming connection must be rejected, or null to accept it. */
    fun incomingRejectReason(allowed: Boolean, alreadyLinked: Boolean, activeLinks: Int): String? = when {
        !allowed -> "not on allow-list"
        alreadyLinked -> "already linked"
        activeLinks >= maxLinks -> "already $maxLinks links"
        else -> null
    }

    /**
     * When every slot is taken and [waitingPeerHash] (the waiting peer's BLE dataHash) differs from ours, returns the
     * link that has been quiet longest, if it has been quiet for at least 30 s. Unknown hash: keep the links.
     */
    fun linkToRotate(
        links: List<LinkActivity>,
        myHash: String,
        waitingPeerHash: String?,
        now: Long,
    ): NodeId? {
        if (links.size < maxLinks || waitingPeerHash == null || waitingPeerHash == myHash) return null
        return links.filter { now - it.lastActivityAt >= rotateIdleMs }.minByOrNull { it.lastActivityAt }?.peer
    }

    data class LinkActivity(val peer: NodeId, val lastActivityAt: Long)
}
