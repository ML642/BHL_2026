package app.rubblemesh.spike.mesh

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.edit
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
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
import kotlin.random.Random

/**
 * Nearby Connections mesh for the spike.
 *
 * - Advertises and discovers at the same time with [Strategy.P2P_CLUSTER].
 * - Peers are keyed by [NodeId] from endpointInfo, never by endpointId (one phone can show up under several).
 * - Only the smaller nodeId calls requestConnection; the larger one does so only after 20 s without a call (SPEC §9.2).
 * - Test messages are flooded: each node stores, de-duplicates by id and forwards to linked peers not yet on the path.
 *   A new link first receives every stored message, so a message also crosses links that come up later.
 *
 * Links stay open (unlike the real gossip session, which disconnects after DONE) so link stability can be observed.
 * Every Nearby callback and Task listener runs on the main thread, and so does all state here.
 */
object MeshNode {
    const val MAX_LINKS = 3

    private const val SERVICE_ID = "app.rubblemesh.spike.v1"
    private const val FALLBACK_INITIATE_MS = 20_000L
    private const val CONNECT_TIMEOUT_MS = 30_000L
    private const val RETRY_STEP_MS = 3_000L
    private const val RETRY_CAP_MS = 30_000L
    private const val MAX_STORED_MESSAGES = 100
    private const val KEY_NODE_ID = "node_id"

    private val IGNORABLE_STATUS = setOf(
        ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING,
        ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING,
        ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT,
    )

    private class Peer(val nodeId: NodeId) {
        var discoveredEndpointId: String? = null
        var linkEndpointId: String? = null
        var link = LinkState.NONE
        /** Start of the fallback window for the larger node; reset after every link ends. */
        var seenSince = 0L
        var linkStartedAt = 0L
        var failures = 0
        var retryAt = 0L
    }

    private class StoredMessage(val message: MeshMessage, val receivedAt: Long, val own: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var client: ConnectionsClient
    private lateinit var allowList: DemoAllowList
    lateinit var self: NodeId
        private set

    private var running = false
    private val peers = mutableMapOf<NodeId, Peer>()
    private val endpointToNode = mutableMapOf<String, NodeId>()
    private val seenMessageIds = mutableSetOf<Long>()
    private val messages = ArrayDeque<StoredMessage>()
    private var stats = MeshStats()
    private var ownMessageCount = 0

    private val _state = MutableStateFlow(MeshState())
    val state: StateFlow<MeshState> = _state.asStateFlow()

    fun init(context: Context) {
        val app = context.applicationContext
        client = Nearby.getConnectionsClient(app)
        allowList = DemoAllowList(app)
        self = loadOrCreateNodeId(app)
        publish()
    }

    // ---------------------------------------------------------------- lifecycle

    fun start() {
        if (running) return
        running = true
        MeshLog.add("start as ${self.short} (${self.hex})")
        val advertising = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startAdvertising(Wire.encodeEndpointInfo(self), SERVICE_ID, lifecycleCallback, advertising)
            .addOnSuccessListener { MeshLog.add("advertising") }
            .addOnFailureListener { logFailure("startAdvertising", it) }
        val discovery = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startDiscovery(SERVICE_ID, discoveryCallback, discovery)
            .addOnSuccessListener { MeshLog.add("discovering") }
            .addOnFailureListener { logFailure("startDiscovery", it) }
        publish()
    }

    fun stop() {
        if (!running) return
        running = false
        main.removeCallbacksAndMessages(null)
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        peers.clear()
        endpointToNode.clear()
        MeshLog.add("stopped")
        publish()
    }

    // ---------------------------------------------------------------- UI actions

    fun sendTestMessage() {
        if (!running) return
        ownMessageCount++
        val text = "#$ownMessageCount from ${Build.MANUFACTURER} ${Build.MODEL}"
        val message = MeshMessage(Random.nextLong(), System.currentTimeMillis(), text, listOf(self))
        seenMessageIds += message.id
        store(StoredMessage(message, message.createdAt, own = true))
        stats = stats.copy(sent = stats.sent + 1)
        MeshLog.add("send ${message.id.idShort()} to ${linkedPeers().size} link(s)")
        broadcast(message)
        publish()
    }

    fun setAllowListEnabled(enabled: Boolean) {
        allowList.enabled = enabled
        MeshLog.add("allow-list ${if (enabled) "on" else "off"}")
        enforceAllowList()
    }

    fun setAllowed(node: NodeId, allowed: Boolean) {
        allowList.set(node, allowed)
        MeshLog.add("allow-list: ${node.short} ${if (allowed) "allowed" else "blocked"}")
        enforceAllowList()
    }

    // ---------------------------------------------------------------- discovery

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (!running || info.serviceId != SERVICE_ID) return
            val node = Wire.decodeEndpointInfo(info.endpointInfo)
            if (node == null) {
                MeshLog.add("ignore $endpointId: foreign endpoint info")
                return
            }
            if (node == self) return
            endpointToNode[endpointId] = node
            val peer = peers.getOrPut(node) { Peer(node) }
            if (peer.discoveredEndpointId == null) peer.seenSince = now()
            peer.discoveredEndpointId = endpointId
            MeshLog.add("found ${node.short} as $endpointId")
            evaluate(node)
            publish()
        }

        override fun onEndpointLost(endpointId: String) {
            val node = endpointToNode[endpointId] ?: return
            val peer = peers[node] ?: return
            if (peer.discoveredEndpointId != endpointId) return
            peer.discoveredEndpointId = null
            MeshLog.add("lost ${node.short}")
            forgetIfIdle(peer)
            publish()
        }
    }

    /** Decides whether to call [requestConnection] for [node] now, later, or not at all. Safe to call any time. */
    private fun evaluate(node: NodeId) {
        val peer = peers[node] ?: return
        val endpointId = peer.discoveredEndpointId ?: return
        if (!running || peer.link != LinkState.NONE) return
        if (!allowList.allows(node) || activeLinkCount() >= MAX_LINKS) return

        val iAmInitiator = self < node
        val fallbackAt = if (iAmInitiator) 0L else peer.seenSince + FALLBACK_INITIATE_MS
        val waitUntil = maxOf(peer.retryAt, fallbackAt)
        val now = now()
        if (now < waitUntil) {
            main.postDelayed({ evaluate(node) }, waitUntil - now)
            return
        }
        requestConnection(peer, endpointId, fallback = !iAmInitiator)
    }

    private fun evaluateAll() = peers.keys.toList().forEach(::evaluate)

    // ---------------------------------------------------------------- connections

    private fun requestConnection(peer: Peer, endpointId: String, fallback: Boolean) {
        beginLink(peer, endpointId)
        MeshLog.add("→ request ${peer.nodeId.short}" + if (fallback) " (fallback: no call from it in 20 s)" else "")
        client.requestConnection(Wire.encodeEndpointInfo(self), endpointId, lifecycleCallback)
            .addOnFailureListener { e ->
                if (statusCode(e) == ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT) return@addOnFailureListener
                logFailure("requestConnection ${peer.nodeId.short}", e)
                if (peer.link == LinkState.CONNECTING && peer.linkEndpointId == endpointId) endLink(peer, failed = true)
            }
        publish()
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            val node = Wire.decodeEndpointInfo(info.endpointInfo)
            if (node == null) {
                client.rejectConnection(endpointId)
                return
            }
            endpointToNode[endpointId] = node
            val peer = peers.getOrPut(node) { Peer(node).apply { seenSince = now() } }
            if (info.isIncomingConnection) {
                val reason = incomingRejectReason(peer)
                if (reason != null) {
                    MeshLog.add("✗ reject ${node.short}: $reason")
                    client.rejectConnection(endpointId)
                    forgetIfIdle(peer)
                    publish()
                    return
                }
                beginLink(peer, endpointId)
                MeshLog.add("← incoming from ${node.short}")
            }
            // Accept right away: the peer may send data before our onConnectionResult runs (SPEC §9.5).
            client.acceptConnection(endpointId, payloadCallback)
                .addOnFailureListener { logFailure("acceptConnection ${node.short}", it) }
            publish()
        }

        override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
            val peer = peerForLink(endpointId) ?: return
            if (resolution.status.isSuccess) {
                peer.link = LinkState.CONNECTED
                peer.failures = 0
                peer.retryAt = 0
                MeshLog.add("✓ linked ${peer.nodeId.short} in ${now() - peer.linkStartedAt} ms")
                syncStoredMessages(peer)
                publish()
            } else {
                MeshLog.add("✗ link ${peer.nodeId.short}: ${statusName(resolution.status.statusCode)}")
                endLink(peer, failed = true)
            }
        }

        override fun onDisconnected(endpointId: String) {
            val peer = peerForLink(endpointId) ?: return
            MeshLog.add("disconnected ${peer.nodeId.short}")
            endLink(peer, failed = false)
        }
    }

    private fun incomingRejectReason(peer: Peer): String? = when {
        !running -> "mesh stopped"
        !allowList.allows(peer.nodeId) -> "not on allow-list"
        peer.link != LinkState.NONE -> "already ${peer.link.name.lowercase()}"
        activeLinkCount() >= MAX_LINKS -> "already $MAX_LINKS links"
        else -> null
    }

    private fun beginLink(peer: Peer, endpointId: String) {
        val startedAt = now()
        peer.link = LinkState.CONNECTING
        peer.linkEndpointId = endpointId
        peer.linkStartedAt = startedAt
        main.postDelayed({
            if (peer.link == LinkState.CONNECTING && peer.linkStartedAt == startedAt) {
                MeshLog.add("✗ timeout linking ${peer.nodeId.short}")
                client.disconnectFromEndpoint(endpointId)
                endLink(peer, failed = true)
            }
        }, CONNECT_TIMEOUT_MS)
    }

    /**
     * Closes the link bookkeeping and schedules a retry: backoff 3 s, 6 s, 9 s … capped at 30 s after failures.
     * Resetting [Peer.seenSince] makes the larger node wait a full fallback window again, so both sides
     * do not keep calling each other at the same moment.
     */
    private fun endLink(peer: Peer, failed: Boolean) {
        peer.link = LinkState.NONE
        peer.linkEndpointId = null
        if (failed) peer.failures++
        val delay = if (failed) minOf(RETRY_STEP_MS * peer.failures, RETRY_CAP_MS) else RETRY_STEP_MS
        peer.retryAt = now() + delay
        peer.seenSince = now()
        forgetIfIdle(peer)
        evaluateAll()
        publish()
    }

    private fun enforceAllowList() {
        peers.values.filter { it.link != LinkState.NONE && !allowList.allows(it.nodeId) }.forEach { peer ->
            MeshLog.add("drop ${peer.nodeId.short}: not on allow-list")
            peer.linkEndpointId?.let(client::disconnectFromEndpoint)
            // disconnectFromEndpoint does not call our onDisconnected, so close the link here.
            peer.link = LinkState.NONE
            peer.linkEndpointId = null
            forgetIfIdle(peer)
        }
        evaluateAll()
        publish()
    }

    private fun peerForLink(endpointId: String): Peer? {
        val node = endpointToNode[endpointId] ?: return null
        return peers[node]?.takeIf { it.linkEndpointId == endpointId }
    }

    private fun forgetIfIdle(peer: Peer) {
        if (peer.link == LinkState.NONE && peer.discoveredEndpointId == null) peers.remove(peer.nodeId)
    }

    private fun activeLinkCount() = peers.values.count { it.link != LinkState.NONE }

    private fun linkedPeers() = peers.values.filter { it.link == LinkState.CONNECTED }

    // ---------------------------------------------------------------- messages

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (!running) return
            val from = endpointToNode[endpointId] ?: return
            val bytes = payload.asBytes() ?: return
            val message = Wire.decodeMessage(bytes)
            if (message == null) {
                MeshLog.add("✗ bad frame (${bytes.size} B) from ${from.short}")
                return
            }
            receive(message, from)
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) = Unit
    }

    private fun receive(message: MeshMessage, from: NodeId) {
        if (!seenMessageIds.add(message.id)) {
            stats = stats.copy(duplicates = stats.duplicates + 1)
            publish()
            return
        }
        store(StoredMessage(message, System.currentTimeMillis(), own = false))
        stats = stats.copy(received = stats.received + 1)
        MeshLog.add("msg ${message.id.idShort()} from ${message.origin.short} via ${from.short}, ${message.path.size} hop(s)")
        broadcast(relayCopy(message))
        publish()
    }

    /** The message as this node passes it on: own messages unchanged, received ones with this node appended. */
    private fun relayCopy(message: MeshMessage): MeshMessage =
        if (message.path.last() == self) message else message.copy(path = message.path + self)

    private fun broadcast(message: MeshMessage) {
        if (message.path.size > Wire.MAX_PATH) return
        val bytes = Wire.encodeMessage(message)
        linkedPeers().filter { it.nodeId !in message.path }.forEach { send(it, bytes) }
    }

    private fun syncStoredMessages(peer: Peer) {
        val pending = messages.map { relayCopy(it.message) }
            .filter { it.path.size <= Wire.MAX_PATH && peer.nodeId !in it.path }
        if (pending.isEmpty()) return
        MeshLog.add("sync ${pending.size} stored message(s) to ${peer.nodeId.short}")
        pending.forEach { send(peer, Wire.encodeMessage(it)) }
    }

    private fun send(peer: Peer, bytes: ByteArray) {
        val endpointId = peer.linkEndpointId ?: return
        client.sendPayload(endpointId, Payload.fromBytes(bytes))
            .addOnFailureListener { logFailure("send to ${peer.nodeId.short}", it) }
    }

    private fun store(message: StoredMessage) {
        messages.addFirst(message)
        while (messages.size > MAX_STORED_MESSAGES) messages.removeLast()
    }

    // ---------------------------------------------------------------- helpers

    private fun publish() {
        val visible = peers.keys + if (allowList.enabled) allowList.ids else emptySet()
        _state.value = MeshState(
            running = running,
            self = self,
            peers = visible.sorted().map { id ->
                val peer = peers[id]
                PeerView(id, peer?.discoveredEndpointId != null, peer?.link ?: LinkState.NONE, allowList.allows(id))
            },
            messages = messages.map { stored ->
                val route = if (stored.own) stored.message.path else stored.message.path + self
                MessageView(stored.message.id, stored.message.text, route, stored.message.createdAt, stored.receivedAt, stored.own)
            },
            stats = stats,
            allowListEnabled = allowList.enabled,
        )
    }

    private fun loadOrCreateNodeId(context: Context): NodeId {
        val prefs = context.getSharedPreferences("node", Context.MODE_PRIVATE)
        prefs.getString(KEY_NODE_ID, null)?.let { return NodeId(it) }
        return NodeId.random().also { id -> prefs.edit { putString(KEY_NODE_ID, id.hex) } }
    }

    private fun logFailure(what: String, e: Exception) {
        val code = statusCode(e)
        if (code in IGNORABLE_STATUS) {
            MeshLog.add("$what: ${statusName(code!!)} (ok)")
            return
        }
        MeshLog.add("✗ $what: ${code?.let(::statusName) ?: e.message}")
    }

    private fun statusCode(e: Exception): Int? = (e as? ApiException)?.statusCode

    private fun statusName(code: Int): String = "${ConnectionsStatusCodes.getStatusCodeString(code)} ($code)"

    private fun now() = SystemClock.elapsedRealtime()

    private fun Long.idShort() = "%04X".format((this ushr 48).toInt())
}
