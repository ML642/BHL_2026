package app.rubblemesh.mesh

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.rubblemesh.protocol.EndpointInfo
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.Protocol
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionOptions
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LinkState { NONE, CONNECTING, CONNECTED }

data class PeerView(
    val nodeId: NodeId,
    val mode: Mode?,
    val inRange: Boolean,
    val link: LinkState,
    val allowed: Boolean,
)

/**
 * Nearby Connections adapter for the gossip layer (SPEC §9), grown from the field-tested spike-mesh `MeshNode`.
 *
 * - Advertises and discovers at full power with [Strategy.P2P_CLUSTER], but calls over BLE only ([BLE_ONLY]);
 *   endpointInfo is the 10-byte [EndpointInfo].
 * - Peers are keyed by [NodeId], never by endpointId: one phone can show up under several endpointIds.
 * - Connection rules come from [PeerPolicy]: tie-break, 20 s fallback, backoff, at most 3 links, allow-list.
 * - One outgoing call at a time; when the slots are full, an incoming call replaces our own pending call.
 * - Frames that arrive before our own onConnectionResult are buffered, not dropped (SPEC §9.5), up to
 *   [MAX_EARLY_FRAMES]; a peer that sends more before the link is up is dropped.
 * - Every sent frame is tracked until Nearby reports its transfer; a failed one is reported to the gossip layer,
 *   which sends it again. [MAX_SEND_FAILURES] failures in a row close the link, so it reconnects and resyncs.
 * - A failed startAdvertising/startDiscovery is retried every 5 s while the mesh runs.
 * - Links stay open after the initial sync (SPEC D13); [LinkListener] gets link up/down and every frame.
 *
 * Every Nearby callback and Task listener runs on the main thread, and so does all state here.
 */
class NearbyTransport(
    context: Context,
    private val self: NodeId,
    private val listener: LinkListener,
    private val allowList: StateFlow<Set<NodeId>?>,
    private val policy: PeerPolicy,
    /** Latest BLE dataHash heard from a peer, used to decide whether rotating a link is worth it. */
    private val peerHash: (NodeId) -> String?,
    private val myHash: () -> String,
    private val log: (String) -> Unit,
) {
    private class Peer(val nodeId: NodeId) {
        var discoveredEndpointId: String? = null
        var mode: Mode? = null
        var linkEndpointId: String? = null
        var link = LinkState.NONE
        /** CONNECTING because we called requestConnection (not because the peer called us). */
        var calling = false
        var seenSince = 0L
        var linkStartedAt = 0L
        var lastActivityAt = 0L
        var failures = 0
        var retryAt = 0L
        var rotateCheckPending = false
        var sendFailures = 0
        val earlyFrames = ArrayList<ByteArray>()
    }

    private class PendingSend(val endpointId: String, val onFailure: () -> Unit, val onDelivered: () -> Unit)

    private val main = Handler(Looper.getMainLooper())
    private val client: ConnectionsClient = Nearby.getConnectionsClient(context.applicationContext)
    private var running = false
    private var mode = Mode.RELAY
    private var advRetryPosted = false
    private var discRetryPosted = false
    private val peers = mutableMapOf<NodeId, Peer>()
    private val endpointToNode = mutableMapOf<String, NodeId>()
    /** Outgoing payloads by payloadId until Nearby reports their transfer. */
    private val pendingSends = mutableMapOf<Long, PendingSend>()

    private val _peers = MutableStateFlow<List<PeerView>>(emptyList())
    val peerViews: StateFlow<List<PeerView>> = _peers.asStateFlow()

    val isRunning: Boolean get() = running

    // ---------------------------------------------------------------- lifecycle

    fun start(mode: Mode) {
        if (running) return
        running = true
        this.mode = mode
        log("mesh start as ${self.shortId} (${mode.name})")
        startAdvertising()
        startDiscovery()
        publish()
    }

    /**
     * The node's mode changed while the mesh runs (e.g. RELAY → SOS): re-advertise so peers discover the new mode in
     * the endpointInfo. Open links are kept; stopAdvertising does not drop connections.
     */
    fun updateMode(mode: Mode) {
        if (!running || mode == this.mode) return
        this.mode = mode
        client.stopAdvertising()
        startAdvertising()
    }

    private fun startAdvertising() {
        val info = EndpointInfo(self, mode).encode()
        val advertising = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startAdvertising(info, Protocol.SERVICE_ID, lifecycleCallback, advertising)
            .addOnFailureListener { e ->
                logFailure("startAdvertising", e)
                if (running && statusCode(e) !in IGNORABLE_STATUS && !advRetryPosted) {
                    advRetryPosted = true
                    main.postDelayed({ advRetryPosted = false; if (running) startAdvertising() }, RADIO_RETRY_MS)
                }
            }
    }

    private fun startDiscovery() {
        val discovery = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startDiscovery(Protocol.SERVICE_ID, discoveryCallback, discovery)
            .addOnFailureListener { e ->
                logFailure("startDiscovery", e)
                if (running && statusCode(e) !in IGNORABLE_STATUS && !discRetryPosted) {
                    discRetryPosted = true
                    main.postDelayed({ discRetryPosted = false; if (running) startDiscovery() }, RADIO_RETRY_MS)
                }
            }
    }

    fun stop() {
        if (!running) return
        running = false
        advRetryPosted = false
        discRetryPosted = false
        main.removeCallbacksAndMessages(null)
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        peers.values.filter { it.link == LinkState.CONNECTED }.forEach { listener.onLinkDown(it.nodeId) }
        peers.clear()
        endpointToNode.clear()
        pendingSends.clear()
        log("mesh stopped")
        publish()
    }

    /** Drops links to peers that are no longer allowed, then tries to fill free slots. */
    fun onAllowListChanged() {
        peers.values.filter { it.link != LinkState.NONE && !allowed(it.nodeId) }.forEach {
            log("drop ${it.nodeId.shortId}: not on allow-list")
            disconnect(it)
        }
        evaluateAll()
        publish()
    }

    /** Clears reconnect backoff so urgent new rescuer commands (RING/DOWNLOADED) go out at once (SPEC §8.2). */
    fun retryNow() {
        if (!running) return
        peers.values.forEach { if (it.link == LinkState.NONE) it.retryAt = 0 }
        evaluateAll()
    }

    // ---------------------------------------------------------------- discovery

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (!running || info.serviceId != Protocol.SERVICE_ID) return
            val endpoint = EndpointInfo.decodeOrNull(info.endpointInfo) ?: return
            if (endpoint.nodeId == self) return
            endpointToNode[endpointId] = endpoint.nodeId
            val peer = peers.getOrPut(endpoint.nodeId) { Peer(endpoint.nodeId) }
            val previous = peer.discoveredEndpointId
            if (previous == null) {
                peer.seenSince = now()
            } else if (previous != endpointId && peer.link == LinkState.NONE) {
                // A new endpointId: the phone restarted its radio (e.g. left SOS and came back). The backoff earned
                // by failed calls to its old endpointId must not delay calls to the new one.
                peer.failures = 0
                peer.retryAt = 0
            }
            peer.discoveredEndpointId = endpointId
            peer.mode = endpoint.mode
            log("found ${endpoint.nodeId.shortId} (${endpoint.mode.name.lowercase()})")
            evaluate(endpoint.nodeId)
            publish()
        }

        override fun onEndpointLost(endpointId: String) {
            val node = endpointToNode[endpointId] ?: return
            val peer = peers[node] ?: return
            if (peer.discoveredEndpointId != endpointId) return
            peer.discoveredEndpointId = null
            log("lost ${node.shortId}")
            forgetIfIdle(peer)
            publish()
        }
    }

    /** Decides whether to call requestConnection for [node] now, later, or not at all. Safe to call any time. */
    private fun evaluate(node: NodeId) {
        val peer = peers[node] ?: return
        val endpointId = peer.discoveredEndpointId ?: return
        if (!running || peer.link != LinkState.NONE || !allowed(node)) return
        // One outgoing call at a time: parallel calls hang until the timeout and keep the radio too busy to answer
        // calls from others. The next one starts when this one ends (endLink / onConnectionResult run evaluateAll).
        if (peers.values.any { it.calling }) return
        if (activeLinkCount() >= policy.maxLinks && !rotateFor(node)) return

        val waitUntil = policy.initiateAt(self, node, peer.seenSince, peer.retryAt)
        val now = now()
        if (now < waitUntil) {
            main.postDelayed({ evaluate(node) }, waitUntil - now)
            return
        }
        requestConnection(peer, endpointId, fallback = !policy.isInitiator(self, node))
    }

    private fun evaluateAll() = peers.keys.toList().forEach(::evaluate)

    /** Frees a slot for [waiting] if a quiet link can go; otherwise checks again later. */
    private fun rotateFor(waiting: NodeId): Boolean {
        val links = linkedPeers().map { PeerPolicy.LinkActivity(it.nodeId, it.lastActivityAt) }
        val hash = peerHash(waiting)
        val drop = policy.linkToRotate(links, myHash(), hash, now())
        if (drop == null) {
            val peer = peers[waiting]
            if (peer != null && !peer.rotateCheckPending && hash != null && hash != myHash()) {
                peer.rotateCheckPending = true
                main.postDelayed({ peer.rotateCheckPending = false; evaluate(waiting) }, ROTATE_RECHECK_MS)
            }
            return false
        }
        log("rotate: drop quiet ${drop.shortId} for ${waiting.shortId}")
        peers[drop]?.let(::disconnect)
        return true
    }

    // ---------------------------------------------------------------- connections

    private fun requestConnection(peer: Peer, endpointId: String, fallback: Boolean) {
        beginLink(peer, endpointId)
        peer.calling = true
        log("→ request ${peer.nodeId.shortId}" + if (fallback) " (fallback)" else "")
        client.requestConnection(EndpointInfo(self, mode).encode(), endpointId, lifecycleCallback, BLE_ONLY)
            .addOnFailureListener { e ->
                if (statusCode(e) == ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT) {
                    // Nearby still holds a stale link for this endpoint while our bookkeeping does not: reset it now
                    // instead of letting the peer sit in CONNECTING until the timeout.
                    log("✗ requestConnection ${peer.nodeId.shortId}: already connected, resetting")
                    client.disconnectFromEndpoint(endpointId)
                } else {
                    logFailure("requestConnection ${peer.nodeId.shortId}", e)
                }
                if (peer.link == LinkState.CONNECTING && peer.linkEndpointId == endpointId) endLink(peer, failed = true)
            }
        publish()
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            val endpoint = EndpointInfo.decodeOrNull(info.endpointInfo)
            if (!running || endpoint == null) {
                client.rejectConnection(endpointId)
                return
            }
            val node = endpoint.nodeId
            endpointToNode[endpointId] = node
            val peer = peers.getOrPut(node) { Peer(node).apply { seenSince = now() } }
            peer.mode = endpoint.mode
            if (info.isIncomingConnection) {
                if (peer.link == LinkState.CONNECTING && peer.linkEndpointId != endpointId) {
                    // Our call went to the endpoint the peer had before restarting its radio; its live call wins.
                    cancelCall(peer, "${node.shortId} is calling from a new endpoint")
                }
                if (allowed(node) && peer.link == LinkState.NONE && activeLinkCount() >= policy.maxLinks) {
                    makeRoomFor(node)
                }
                val reason = policy.incomingRejectReason(allowed(node), peer.link != LinkState.NONE, activeLinkCount())
                if (reason != null) {
                    log("✗ reject ${node.shortId}: $reason")
                    client.rejectConnection(endpointId)
                    forgetIfIdle(peer)
                    publish()
                    return
                }
                beginLink(peer, endpointId)
                log("← incoming from ${node.shortId}")
            } else if (peer.link != LinkState.CONNECTING || peer.linkEndpointId != endpointId || !allowed(node)) {
                // Our own request, but we already gave up on it (timeout or failure) or the peer left the allow-list.
                // Accepting would open a link our bookkeeping ignores: it would hold a Nearby slot and make the retry
                // fail as "already connected".
                log("✗ drop late handshake with ${node.shortId}")
                client.rejectConnection(endpointId)
                return
            }
            // Accept at once: the peer may send data before our onConnectionResult runs (SPEC §9.5).
            client.acceptConnection(endpointId, payloadCallback)
                .addOnFailureListener { e ->
                    logFailure("acceptConnection ${node.shortId}", e)
                    if (peer.link == LinkState.CONNECTING && peer.linkEndpointId == endpointId) endLink(peer, failed = true)
                }
            publish()
        }

        override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
            val peer = peerForLink(endpointId) ?: return
            if (resolution.status.isSuccess) {
                peer.link = LinkState.CONNECTED
                peer.calling = false
                peer.failures = 0
                peer.retryAt = 0
                peer.lastActivityAt = now()
                log("✓ linked ${peer.nodeId.shortId} in ${now() - peer.linkStartedAt} ms")
                listener.onLinkUp(peer.nodeId, senderFor(peer, endpointId))
                peer.earlyFrames.forEach { listener.onFrame(peer.nodeId, it) }
                peer.earlyFrames.clear()
                evaluateAll() // the outgoing-call slot is free again
                publish()
            } else {
                log("✗ link ${peer.nodeId.shortId}: ${statusName(resolution.status.statusCode)}")
                endLink(peer, failed = true)
            }
        }

        override fun onDisconnected(endpointId: String) {
            val peer = peerForLink(endpointId) ?: return
            log("disconnected ${peer.nodeId.shortId}")
            endLink(peer, failed = false)
        }
    }

    private fun senderFor(peer: Peer, endpointId: String) = object : FrameSender {
        override fun send(frame: ByteArray, onFailure: () -> Unit, onDelivered: () -> Unit) {
            if (peer.linkEndpointId != endpointId) return
            peer.lastActivityAt = now()
            val payload = Payload.fromBytes(frame)
            pendingSends[payload.id] = PendingSend(endpointId, onFailure, onDelivered)
            client.sendPayload(endpointId, payload)
                .addOnFailureListener {
                    logFailure("send to ${peer.nodeId.shortId}", it)
                    onSendResult(payload.id, success = false)
                }
        }

        override fun close() {
            if (peer.linkEndpointId != endpointId) return
            client.disconnectFromEndpoint(endpointId)
            endLink(peer, failed = true)
        }
    }

    /** Called once per outgoing payload: success resets the failure streak, failure reports the lost frame. */
    private fun onSendResult(payloadId: Long, success: Boolean) {
        val pending = pendingSends.remove(payloadId) ?: return
        if (success) pending.onDelivered() // the peer has it, even if the link dropped since
        val peer = peerForLink(pending.endpointId) ?: return
        if (success) {
            peer.sendFailures = 0
            return
        }
        if (++peer.sendFailures >= MAX_SEND_FAILURES) {
            log("✗ ${peer.nodeId.shortId}: $MAX_SEND_FAILURES sends failed in a row, reconnecting")
            client.disconnectFromEndpoint(pending.endpointId)
            endLink(peer, failed = true)
            return
        }
        pending.onFailure()
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (!running) return
            val peer = peerForLink(endpointId) ?: return
            val bytes = payload.asBytes() ?: return
            peer.lastActivityAt = now()
            when (peer.link) {
                LinkState.CONNECTED -> listener.onFrame(peer.nodeId, bytes)
                LinkState.CONNECTING -> bufferEarly(peer, endpointId, bytes)
                LinkState.NONE -> Unit
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            when (update.status) {
                PayloadTransferUpdate.Status.SUCCESS -> onSendResult(update.payloadId, success = true)
                PayloadTransferUpdate.Status.FAILURE, PayloadTransferUpdate.Status.CANCELED ->
                    onSendResult(update.payloadId, success = false)
                else -> Unit
            }
        }
    }

    private fun bufferEarly(peer: Peer, endpointId: String, bytes: ByteArray) {
        if (peer.earlyFrames.size < MAX_EARLY_FRAMES) {
            peer.earlyFrames += bytes
            return
        }
        log("✗ ${peer.nodeId.shortId}: too many frames before the link is up, dropping it")
        client.disconnectFromEndpoint(endpointId)
        endLink(peer, failed = true)
    }

    private fun beginLink(peer: Peer, endpointId: String) {
        val startedAt = now()
        peer.link = LinkState.CONNECTING
        peer.linkEndpointId = endpointId
        peer.linkStartedAt = startedAt
        peer.earlyFrames.clear()
        main.postDelayed({
            if (peer.link == LinkState.CONNECTING && peer.linkStartedAt == startedAt) {
                log("✗ timeout linking ${peer.nodeId.shortId}")
                client.disconnectFromEndpoint(endpointId)
                endLink(peer, failed = true)
            }
        }, CONNECT_TIMEOUT_MS)
    }

    /**
     * Closes the link bookkeeping and schedules a retry. Resetting [Peer.seenSince] makes the larger node wait a
     * full fallback window again, so both sides do not keep calling each other at the same moment.
     */
    private fun endLink(peer: Peer, failed: Boolean) {
        if (peer.link == LinkState.CONNECTED) listener.onLinkDown(peer.nodeId)
        peer.linkEndpointId?.let(::forgetSends)
        peer.link = LinkState.NONE
        peer.calling = false
        peer.linkEndpointId = null
        peer.sendFailures = 0
        peer.earlyFrames.clear()
        if (failed) peer.failures++
        peer.retryAt = now() + policy.retryDelay(if (failed) peer.failures else 0)
        peer.seenSince = now()
        forgetIfIdle(peer)
        evaluateAll()
        publish()
    }

    /**
     * All slots are taken and [caller] is calling us. A peer that reaches us is worth more than our own pending call,
     * which often hangs until the timeout: that call goes first, then a quiet link (SPEC §9.5).
     */
    private fun makeRoomFor(caller: NodeId) {
        val pending = peers.values.firstOrNull { it.calling }
        if (pending != null) cancelCall(pending, "${caller.shortId} is calling us") else rotateFor(caller)
    }

    /**
     * Abandons a link still in its handshake without counting a failure, because an incoming call takes its place.
     * Does not run evaluateAll: that could start a new call into the slot just freed for the caller.
     */
    private fun cancelCall(peer: Peer, reason: String) {
        log("cancel pending link to ${peer.nodeId.shortId}: $reason")
        peer.linkEndpointId?.let {
            client.disconnectFromEndpoint(it)
            forgetSends(it)
        }
        peer.link = LinkState.NONE
        peer.calling = false
        peer.linkEndpointId = null
        peer.earlyFrames.clear()
        peer.retryAt = now() + policy.retryDelay(0)
    }

    /** disconnectFromEndpoint does not call our onDisconnected, so the link is closed here. */
    private fun disconnect(peer: Peer) {
        peer.linkEndpointId?.let(client::disconnectFromEndpoint)
        if (peer.link == LinkState.CONNECTED) listener.onLinkDown(peer.nodeId)
        peer.linkEndpointId?.let(::forgetSends)
        peer.link = LinkState.NONE
        peer.calling = false
        peer.linkEndpointId = null
        peer.sendFailures = 0
        peer.earlyFrames.clear()
        peer.retryAt = now() + policy.retryDelay(0)
        peer.seenSince = now()
        forgetIfIdle(peer)
    }

    /** The link is gone: its pending frames are re-offered by the next session's inventory exchange. */
    private fun forgetSends(endpointId: String) {
        pendingSends.values.removeAll { it.endpointId == endpointId }
    }

    private fun peerForLink(endpointId: String): Peer? {
        val node = endpointToNode[endpointId] ?: return null
        return peers[node]?.takeIf { it.linkEndpointId == endpointId }
    }

    private fun forgetIfIdle(peer: Peer) {
        if (peer.link == LinkState.NONE && peer.discoveredEndpointId == null) peers.remove(peer.nodeId)
    }

    private fun allowed(node: NodeId) = policy.allows(allowList.value, node)

    private fun activeLinkCount() = peers.values.count { it.link != LinkState.NONE }

    private fun linkedPeers() = peers.values.filter { it.link == LinkState.CONNECTED }

    private fun publish() {
        val ids = peers.keys + allowList.value.orEmpty()
        _peers.value = ids.sorted().map { id ->
            val peer = peers[id]
            PeerView(id, peer?.mode, peer?.discoveredEndpointId != null, peer?.link ?: LinkState.NONE, allowed(id))
        }
    }

    private fun logFailure(what: String, e: Exception) {
        val code = statusCode(e)
        if (code in IGNORABLE_STATUS) return
        log("✗ $what: ${code?.let(::statusName) ?: e.message}")
    }

    private fun statusCode(e: Exception): Int? = (e as? ApiException)?.statusCode

    private fun statusName(code: Int): String = "${ConnectionsStatusCodes.getStatusCodeString(code)} ($code)"

    private fun now() = SystemClock.elapsedRealtime()

    private companion object {
        /**
         * Field logs: links that work come up in under a second; a call that does not hangs until we give up, and
         * while it hangs no other call can go out. 15 s leaves room for a slow Bluetooth handshake.
         */
        const val CONNECT_TIMEOUT_MS = 15_000L
        const val ROTATE_RECHECK_MS = 30_000L
        const val RADIO_RETRY_MS = 5_000L
        const val MAX_EARLY_FRAMES = 64
        const val MAX_SEND_FAILURES = 3

        /**
         * Low power = call over BLE only (SPEC §9.5). Over Bluetooth Classic, Nearby opens an encrypted RFCOMM socket
         * and Android asks both owners to confirm pairing; the call hangs until someone taps "Pair" (field logs).
         * Nobody does that in the rubble, and our frames are small enough for BLE. An endpoint heard only over Wi-Fi
         * LAN has no BLE route yet: the call fails at once and the backoff retries it.
         * Advertising and discovery stay at full power: with setLowPower Nearby advertises at low TX power and scans
         * in low-power mode, and two phones side by side did not find each other in 20 s (field logs).
         */
        val BLE_ONLY: ConnectionOptions = ConnectionOptions.Builder().setLowPower(true).build()

        val IGNORABLE_STATUS = setOf(
            ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING,
            ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING,
            ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT,
        )
    }
}
