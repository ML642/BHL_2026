package app.rubblemesh.ui.rescuer

import app.rubblemesh.mesh.LinkState
import app.rubblemesh.mesh.PeerView
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.sync.MeshLink
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class GraphKind { SELF, RESCUER, VICTIM, RELAY }

data class GraphNode(
    val id: NodeId,
    val kind: GraphKind,
    /** Name from the decrypted profile: in memory only, never stored or sent (SPEC §12). */
    val name: String?,
    /** SOS data already downloaded: drawn green instead of red. */
    val downloaded: Boolean,
)

/**
 * One undirected edge. [rssi] is the best BLE signal either side reported, null when only a mesh link is known.
 * [meshLink]: a Nearby link of this phone, now or when a record arrived over it, so data travels this way.
 */
data class GraphEdge(val a: NodeId, val b: NodeId, val rssi: Int?, val meshLink: Boolean) {
    fun other(id: NodeId): NodeId? = when (id) {
        a -> b
        b -> a
        else -> null
    }
}

/**
 * The rescuer phone's view of the mesh: who hears whom over BLE (every node's signed neighbour list plus what this
 * phone hears) and which peers this phone exchanges data with. Answers "through whom did this victim reach me".
 * [receivedFrom]: record owner -> the peer that handed us its record, i.e. the first hop of its data's route.
 */
data class MeshGraph(
    val self: NodeId,
    val nodes: List<GraphNode>,
    val edges: List<GraphEdge>,
    val receivedFrom: Map<NodeId, NodeId> = emptyMap(),
) {
    fun node(id: NodeId): GraphNode? = nodes.firstOrNull { it.id == id }

    /**
     * Changes only when the picture should move: nodes, edges, or a signal shifting by 10 dB. RSSI jitters by a few
     * dB every second; re-running the layout on each reading made the whole graph wobble.
     */
    val layoutKey: Any
        get() = nodes.map { it.id }.toSet() to edges.map { Triple(it.a, it.b, it.rssi?.let { r -> Math.floorDiv(r, 10) }) }.toSet()

    /**
     * Route of [to]'s data to this phone. A direct Nearby peer is one hop. Otherwise the data came in over the
     * peer that handed us the record, so the route starts there and only the rest follows BLE hearing; a plain BLE
     * shortest path would draw a direct line to any phone this one happens to hear.
     */
    fun path(to: NodeId): List<NodeId>? {
        shortestPath(self, to, edges.filter { it.meshLink })?.let { return it }
        val via = receivedFrom[to]?.takeIf { it != self && it != to } ?: return shortestPath(self, to, edges)
        val rest = shortestPath(via, to, edges.filter { it.other(self) == null })
        return listOf(self) + (rest ?: listOf(via, to))
    }

    private fun shortestPath(from: NodeId, to: NodeId, usable: List<GraphEdge>): List<NodeId>? {
        val cameFrom = HashMap<NodeId, NodeId>()
        val queue = ArrayDeque(listOf(from))
        val seen = hashSetOf(from)
        while (queue.isNotEmpty()) {
            val at = queue.removeFirst()
            if (at == to) return generateSequence(to) { cameFrom[it] }.toList().reversed()
            usable.mapNotNull { it.other(at) }.sorted().filter { seen.add(it) }.forEach {
                cameFrom[it] = at
                queue.addLast(it)
            }
        }
        return null
    }

    companion object {
        fun build(
            self: NodeId,
            victims: List<VictimItem>,
            links: List<MeshLink>,
            /** Record owner -> the peer that handed us the record. */
            receivedFrom: Map<NodeId, NodeId>,
            peers: List<PeerView>,
        ): MeshGraph {
            val connectedPeers = peers.filter { it.link == LinkState.CONNECTED }.map { it.nodeId }.toSet()
            val retired = victims
                .filter { !it.isSos && it.mode == Mode.IDLE && it.nodeId !in connectedPeers && it.nodeId != self }
                .map { it.nodeId }
                .toSet()
            val activeReceivedFrom = receivedFrom.filter { (owner, via) -> owner !in retired && via !in retired }

            val edges = LinkedHashMap<Pair<NodeId, NodeId>, GraphEdge>()
            fun add(a: NodeId, b: NodeId, rssi: Int?, mesh: Boolean) {
                if (a == b || a in retired || b in retired) return
                val key = if (a < b) a to b else b to a
                val old = edges[key]
                val best = listOfNotNull(old?.rssi, rssi).maxOrNull()
                edges[key] = GraphEdge(key.first, key.second, best, mesh || old?.meshLink == true)
            }
            links.forEach { add(it.from, it.to, it.rssi, false) }
            activeReceivedFrom.values.forEach { add(self, it, null, true) }
            peers.filter { it.link == LinkState.CONNECTED }.forEach { add(self, it.nodeId, null, true) }

            val activeVictims = victims.filter { it.isSos || it.mode != Mode.IDLE }
            val byId = activeVictims.associateBy { it.nodeId }
            val rescuers = links.filter { it.fromMode == Mode.RESCUER }.map { it.from }.toSet() +
                links.filter { it.toMode == Mode.RESCUER }.map { it.to } +
                peers.filter { it.mode == Mode.RESCUER }.map { it.nodeId }
            val ids = (listOf(self) + activeVictims.map { it.nodeId } + edges.values.flatMap { listOf(it.a, it.b) }).distinct()
            val nodes = ids.map { id ->
                val v = byId[id]
                val kind = when {
                    id == self -> GraphKind.SELF
                    id in rescuers || v?.mode == Mode.RESCUER -> GraphKind.RESCUER
                    v?.isSos == true -> GraphKind.VICTIM
                    else -> GraphKind.RELAY
                }
                GraphNode(id, kind, v?.profile?.displayName?.trim()?.takeIf { it.isNotEmpty() }, v?.downloaded == true)
            }
            return MeshGraph(self, nodes, edges.values.toList(), activeReceivedFrom)
        }
    }
}

data class GraphPoint(val x: Float, val y: Float)

/**
 * Force layout, same idea as the HQ dashboard's mesh graph (SPEC §14): nodes push each other apart, edges pull like
 * springs, and a stronger signal means a shorter spring. This phone stays pinned at the centre. Starting from the
 * previous positions keeps the picture steady as the graph changes.
 */
object GraphLayout {
    private const val STEPS = 300

    fun relax(graph: MeshGraph, previous: Map<NodeId, GraphPoint> = emptyMap()): Map<NodeId, GraphPoint> {
        val ids = graph.nodes.map { it.id }
        val x = HashMap<NodeId, Float>()
        val y = HashMap<NodeId, Float>()
        ids.forEach { id ->
            val start = previous[id] ?: seed(id)
            x[id] = start.x
            y[id] = start.y
        }
        x[graph.self] = 0f
        y[graph.self] = 0f
        repeat(STEPS) {
            val fx = HashMap<NodeId, Float>()
            val fy = HashMap<NodeId, Float>()
            for (i in ids.indices) for (j in i + 1 until ids.size) {
                val p = ids[i]
                val q = ids[j]
                val dx = x.getValue(p) - x.getValue(q)
                val dy = y.getValue(p) - y.getValue(q)
                val d2 = max(dx * dx + dy * dy, 100f)
                val d = kotlin.math.sqrt(d2)
                val f = 20_000f / d2
                fx[p] = (fx[p] ?: 0f) + f * dx / d
                fy[p] = (fy[p] ?: 0f) + f * dy / d
                fx[q] = (fx[q] ?: 0f) - f * dx / d
                fy[q] = (fy[q] ?: 0f) - f * dy / d
            }
            graph.edges.forEach { e ->
                val dx = x.getValue(e.b) - x.getValue(e.a)
                val dy = y.getValue(e.b) - y.getValue(e.a)
                val d = max(hypot(dx, dy), 1f)
                val f = 0.05f * (d - restLength(e))
                fx[e.a] = (fx[e.a] ?: 0f) + f * dx / d
                fy[e.a] = (fy[e.a] ?: 0f) + f * dy / d
                fx[e.b] = (fx[e.b] ?: 0f) - f * dx / d
                fy[e.b] = (fy[e.b] ?: 0f) - f * dy / d
            }
            ids.filter { it != graph.self }.forEach { id ->
                x[id] = x.getValue(id) + ((fx[id] ?: 0f) - 0.01f * x.getValue(id)).coerceIn(-10f, 10f)
                y[id] = y.getValue(id) + ((fy[id] ?: 0f) - 0.01f * y.getValue(id)).coerceIn(-10f, 10f)
            }
        }
        return ids.associateWith { GraphPoint(x.getValue(it), y.getValue(it)) }
    }

    /** -50 dBm -> 90 units apart, -95 dBm -> 300 units; a mesh link with no BLE reading sits in the middle. */
    fun restLength(e: GraphEdge): Float {
        val rssi = e.rssi ?: return 160f
        return min(300f, max(90f, 90f + (-50 - rssi) * 4.7f))
    }

    /** Deterministic start position from the id, so the same mesh always draws the same way. */
    private fun seed(id: NodeId): GraphPoint {
        val h = id.hex.fold(0) { acc, c -> acc * 31 + c.code } ushr 1
        return GraphPoint((h % 400 - 200).toFloat(), ((h ushr 9) % 400 - 200).toFloat())
    }
}
