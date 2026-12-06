package app.rubblemesh.mesh

import app.rubblemesh.crypto.Ed25519Signer
import app.rubblemesh.crypto.Ed25519Verifier
import app.rubblemesh.data.InMemoryOwnStateStore
import app.rubblemesh.data.NodeStore
import app.rubblemesh.node.ModeController
import app.rubblemesh.node.OwnRecordPublisher
import app.rubblemesh.node.SirenControl
import app.rubblemesh.protocol.Command
import app.rubblemesh.protocol.CommandId
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import java.security.SecureRandom

/**
 * Phones without radios (PLAN "InMemoryMesh"): each simulated node runs the real GossipEngine, NodeStore,
 * ModeController and OwnRecordPublisher; only the radio is replaced by an explicit link list and a frame queue.
 */
class InMemoryMesh {
    var nowMs = 1_764_939_000_000L
    val commandKey: Ed25519Signer = Ed25519Signer.generate()
    val nodes = ArrayList<SimNode>()
    var framesDelivered = 0
        private set

    private class Delivery(
        val from: SimNode,
        val to: SimNode,
        val bytes: ByteArray,
        val onFailure: () -> Unit,
        val onDelivered: () -> Unit,
    )

    private val queue = ArrayDeque<Delivery>()
    private val links = HashSet<Set<SimNode>>()
    private var dropNext: Pair<SimNode, SimNode>? = null
    private var dropCount = 0
    private var loseSilently = false

    fun node(name: String): SimNode = SimNode(name, this).also { nodes += it }

    fun link(a: SimNode, b: SimNode) {
        if (!links.add(setOf(a, b))) return
        a.engine.onLinkUp(b.id, sender(a, b))
        b.engine.onLinkUp(a.id, sender(b, a))
        run()
    }

    fun unlink(a: SimNode, b: SimNode) {
        if (!links.remove(setOf(a, b))) return
        a.engine.onLinkDown(b.id)
        b.engine.onLinkDown(a.id)
        queue.removeAll { setOf(it.from, it.to) == setOf(a, b) }
    }

    fun chain(vararg nodes: SimNode) = nodes.toList().zipWithNext().forEach { (a, b) -> link(a, b) }

    /** The same nodeId shows up under a second endpoint: the engine must not open a second session. */
    fun duplicateEndpoint(a: SimNode, b: SimNode): FrameCounter {
        val counter = FrameCounter()
        a.engine.onLinkUp(b.id, object : FrameSender {
            override fun send(frame: ByteArray, onFailure: () -> Unit, onDelivered: () -> Unit) {
                counter.count++
            }

            override fun close() = Unit
        })
        run()
        return counter
    }

    /** The next frame on this link fails and the radio reports it, like a failed Nearby payload transfer. */
    fun dropNextFrame(from: SimNode, to: SimNode) = dropNextFrames(from, to, 1)

    /** The next [count] frames on this link fail and are reported; 0 stops dropping. */
    fun dropNextFrames(from: SimNode, to: SimNode, count: Int) {
        dropNext = if (count > 0) from to to else null
        dropCount = count
        loseSilently = false
    }

    /** The next frame on this link vanishes without any report (the link itself is broken). */
    fun loseNextFrameSilently(from: SimNode, to: SimNode) {
        dropNext = from to to
        dropCount = 1
        loseSilently = true
    }

    /** Delivers queued frames in order until the mesh is quiet; fails if it never gets quiet (a loop). */
    fun run(maxFrames: Int = 10_000): Int {
        var delivered = 0
        while (queue.isNotEmpty()) {
            val d = queue.removeFirst()
            if (setOf(d.from, d.to) !in links) continue
            if (dropNext == (d.from to d.to)) {
                if (--dropCount == 0) dropNext = null
                if (!loseSilently) d.onFailure()
                continue
            }
            d.to.engine.onFrame(d.from.id, d.bytes)
            d.onDelivered()
            delivered++
            framesDelivered++
            check(delivered <= maxFrames) { "mesh did not converge: frames keep flowing" }
        }
        return delivered
    }

    /** A rescuer-signed command issued at [by] for [target]'s current SOS session. */
    fun issue(kind: Command.Kind, target: SimNode, by: SimNode, createdAt: Long = target.own.state.value.createdAt): Command {
        val unsigned = Command.unsigned(CommandId.random(SecureRandom()), kind, target.id, createdAt, nowMs / 1000, by.id)
        val command = unsigned.withSignature(commandKey.sign(unsigned.signedBytes()))
        by.store.addCommand(command.encode(), from = null)
        by.engine.pushAll()
        run()
        return command
    }

    private fun sender(from: SimNode, to: SimNode) = object : FrameSender {
        override fun send(frame: ByteArray, onFailure: () -> Unit, onDelivered: () -> Unit) {
            queue.addLast(Delivery(from, to, frame, onFailure, onDelivered))
        }

        override fun close() = unlink(from, to)
    }

    class FrameCounter {
        var count = 0
    }
}

class FakeSiren : SirenControl {
    var rings = 0
    var stops = 0
    override fun ring() {
        rings++
    }

    override fun stop() {
        stops++
    }
}

class SimNode(val name: String, private val mesh: InMemoryMesh) {
    val signer: Ed25519Signer = Ed25519Signer.generate()
    val id: NodeId = signer.nodeId
    val store = NodeStore(Ed25519Verifier, mesh.commandKey.publicKey, clock = { mesh.nowMs })
    val own = InMemoryOwnStateStore()
    val siren = FakeSiren()
    val mode = ModeController(own, store, id, siren, nowSeconds = { mesh.nowMs / 1000 })
    val engine = GossipEngine(id, store, { mode.mode }, { mode.onCommand(it) })
    private val publisher = OwnRecordPublisher(signer, store, nowMs = { mesh.nowMs })

    fun sos() {
        mode.onSos()
        publishAndPush()
    }

    fun relay() {
        mode.onRelay()
        publishAndPush()
    }

    /** "I'm rescued" / cancel: what NodeService does before it stops (SPEC §2). */
    fun rescued() {
        mode.onRescued()
        publisher.retire(80, mesh.nowMs / 1000)
        engine.pushAll()
        mesh.run()
    }

    /** What NodeService does on a meaningful own-state change. */
    fun publishAndPush() {
        val state = own.state.value
        if (state.mode == Mode.SOS || state.mode == Mode.RELAY || state.mode == Mode.BEACON_ONLY) {
            publisher.publish(state, null, PROFILE_CIPHERTEXT, 80, mesh.nowMs / 1000)
        }
        engine.pushAll()
        mesh.run()
    }

    fun has(other: SimNode) = store.record(other.id) != null

    override fun toString() = name

    private companion object {
        val PROFILE_CIPHERTEXT = ByteArray(120) { it.toByte() }
    }
}
