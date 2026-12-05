package app.rubblemesh.mesh

import app.rubblemesh.data.NodeStore
import app.rubblemesh.data.StoredCommand
import app.rubblemesh.data.UpsertResult
import app.rubblemesh.protocol.Command
import app.rubblemesh.protocol.CommandId
import app.rubblemesh.protocol.GossipFrame
import app.rubblemesh.protocol.MalformedException
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.NodeRecord
import app.rubblemesh.protocol.Protocol

/** Sends one frame to one peer. Implemented by the radio (Nearby) or by the in-memory test mesh. */
fun interface FrameSender {
    fun send(frame: ByteArray)
}

/** What a transport reports to the gossip layer. */
interface LinkListener {
    fun onLinkUp(peer: NodeId, sender: FrameSender)
    fun onFrame(peer: NodeId, bytes: ByteArray)
    fun onLinkDown(peer: NodeId)
}

/** Snapshot of one gossip session for the debug screen. */
data class SessionInfo(
    val peer: NodeId,
    val peerMode: Mode?,
    val inventoryReceived: Boolean,
    val framesSent: Int,
    val framesReceived: Int,
)

/**
 * Gossip over open links (SPEC §9.3), independent of the radio.
 *
 * On link up both sides send HELLO and INVENTORY. Once the peer's INVENTORY arrives, each side sends what the peer
 * lacks, then DONE. The link stays open: anything new that reaches the store later is pushed right away to every
 * peer that does not have it yet. Per peer we track what it is known to hold (its inventory, plus everything sent
 * to it or received from it), so an item never travels the same link twice and nothing loops.
 *
 * Not thread-safe: call it from one thread (the main thread on Android).
 */
class GossipEngine(
    private val self: NodeId,
    private val store: NodeStore,
    private val mode: () -> Mode,
    private val onNewCommand: (StoredCommand) -> Unit = {},
    private val log: (String) -> Unit = {},
) : LinkListener {

    private class Session(val peer: NodeId, val sender: FrameSender) {
        /** null until the peer's INVENTORY arrives; nothing is pushed before that. */
        var peerRecords: MutableMap<NodeId, Long>? = null
        val peerCommands = HashSet<CommandId>()
        var peerMode: Mode? = null
        var framesSent = 0
        var framesReceived = 0
    }

    private val sessions = LinkedHashMap<NodeId, Session>()
    private var receivingFrom: NodeId? = null

    val sessionInfo: List<SessionInfo>
        get() = sessions.values.map {
            SessionInfo(it.peer, it.peerMode, it.peerRecords != null, it.framesSent, it.framesReceived)
        }

    override fun onLinkUp(peer: NodeId, sender: FrameSender) {
        if (peer == self || sessions.containsKey(peer)) return
        val session = Session(peer, sender)
        sessions[peer] = session
        send(session, GossipFrame.Hello(Protocol.VERSION, self, mode()))
        send(session, store.inventory())
    }

    override fun onLinkDown(peer: NodeId) {
        sessions.remove(peer)
    }

    override fun onFrame(peer: NodeId, bytes: ByteArray) {
        val session = sessions[peer] ?: return
        session.framesReceived++
        val frame = try {
            GossipFrame.decode(bytes)
        } catch (e: MalformedException) {
            log("✗ bad frame from ${peer.shortId}: ${e.message}")
            return
        }
        when (frame) {
            is GossipFrame.Hello -> onHello(session, frame)
            is GossipFrame.Inventory -> onInventory(session, frame)
            is GossipFrame.Records -> onRecords(session, frame.records)
            is GossipFrame.Commands -> onCommands(session, frame.commands)
            is GossipFrame.Done -> Unit
        }
    }

    /** Pushes everything new to every peer whose inventory we know. Idempotent; call after local store changes. */
    fun pushAll() {
        val skip = receivingFrom
        sessions.values.forEach { if (it.peer != skip) pushMissing(it) }
    }

    private fun onHello(session: Session, hello: GossipFrame.Hello) {
        session.peerMode = hello.mode
        if (hello.protocolVersion != Protocol.VERSION) {
            log("✗ ${session.peer.shortId} speaks protocol v${hello.protocolVersion}, we speak v${Protocol.VERSION}")
        }
    }

    private fun onInventory(session: Session, inventory: GossipFrame.Inventory) {
        session.peerRecords = inventory.records.associateTo(HashMap()) { it.nodeId to it.version }
        session.peerCommands += inventory.commands
        val sent = pushMissing(session)
        send(session, GossipFrame.Done())
        if (sent > 0) log("→ ${session.peer.shortId}: synced $sent item(s)")
    }

    private fun onRecords(session: Session, records: List<ByteArray>) {
        var changed = 0
        val prev = receivingFrom
        receivingFrom = session.peer
        try {
            for (bytes in records) {
                val header = try {
                    NodeRecord.decode(bytes)
                } catch (e: MalformedException) {
                    null
                }
                val result = store.upsertRecord(bytes, session.peer)
                when (result) {
                    UpsertResult.NEW, UpsertResult.UPDATED -> changed++
                    UpsertResult.INVALID -> log("✗ invalid record from ${session.peer.shortId} dropped")
                    UpsertResult.STALE -> Unit
                }
                // A forged record must not make us believe the peer already has a high version of that node.
                if (header != null && result != UpsertResult.INVALID) markPeerHas(session, header.nodeId, header.version)
            }
        } finally {
            receivingFrom = prev
        }
        if (changed > 0) {
            log("← ${session.peer.shortId}: $changed new record(s)")
            pushAll()
        }
    }

    private fun onCommands(session: Session, commands: List<ByteArray>) {
        val fresh = ArrayList<StoredCommand>()
        val prev = receivingFrom
        receivingFrom = session.peer
        try {
            for (bytes in commands) {
                val id = try {
                    Command.decode(bytes).id
                } catch (e: MalformedException) {
                    null
                }
                val stored = store.addCommand(bytes, session.peer)
                if (stored != null) {
                    id?.let(session.peerCommands::add)
                    fresh += stored
                } else if (id != null && store.commands.value.any { it.command.id == id }) {
                    session.peerCommands += id
                }
            }
        } finally {
            receivingFrom = prev
        }
        if (fresh.isEmpty()) return
        log("← ${session.peer.shortId}: ${fresh.size} new command(s)")
        // New commands bypass any waiting and go out to every other peer at once (SPEC §8.2).
        pushAll()
        fresh.forEach(onNewCommand)
    }

    /** @return how many records and commands were sent. */
    private fun pushMissing(session: Session): Int {
        val peerRecords = session.peerRecords ?: return 0
        val records = store.recordsMissingFrom(peerRecords)
        val commands = store.commandsMissingFrom(session.peerCommands)
        GossipFrame.recordFrames(records.map { it.bytes }).forEach { send(session, it) }
        GossipFrame.commandFrames(commands.map { it.bytes }).forEach { send(session, it) }
        records.forEach { markPeerHas(session, it.record.nodeId, it.record.version) }
        commands.forEach { session.peerCommands += it.command.id }
        return records.size + commands.size
    }

    private fun markPeerHas(session: Session, node: NodeId, version: Long) {
        val known = session.peerRecords ?: return
        if ((known[node] ?: Long.MIN_VALUE) < version) known[node] = version
    }

    private fun send(session: Session, frame: GossipFrame) {
        session.framesSent++
        session.sender.send(frame.encode())
    }
}
