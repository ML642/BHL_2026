package app.rubblemesh.spike.mesh

enum class LinkState { NONE, CONNECTING, CONNECTED }

data class PeerView(
    val nodeId: NodeId,
    val inRange: Boolean,
    val link: LinkState,
    val allowed: Boolean,
)

data class MessageView(
    val id: Long,
    val text: String,
    /** Origin first, this phone last. */
    val route: List<NodeId>,
    val createdAt: Long,
    val receivedAt: Long,
    val own: Boolean,
) {
    val hops: Int get() = route.size - 1
}

data class MeshStats(
    val sent: Int = 0,
    val received: Int = 0,
    val duplicates: Int = 0,
)

/** Immutable snapshot of [MeshNode] for the UI. */
data class MeshState(
    val running: Boolean = false,
    val self: NodeId? = null,
    val peers: List<PeerView> = emptyList(),
    val messages: List<MessageView> = emptyList(),
    val stats: MeshStats = MeshStats(),
    val allowListEnabled: Boolean = false,
)
