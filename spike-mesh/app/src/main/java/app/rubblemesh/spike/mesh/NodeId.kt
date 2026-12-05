package app.rubblemesh.spike.mesh

import kotlin.random.Random

/**
 * 6-byte node id stored as 12 lowercase hex chars. String comparison of lowercase hex equals
 * unsigned byte-by-byte comparison, which the connection tie-break relies on.
 * Spike only: the real app derives it from the node public key (SPEC).
 */
data class NodeId(val hex: String) : Comparable<NodeId> {
    init {
        require(hex.length == SIZE * 2 && hex.all { it in '0'..'9' || it in 'a'..'f' }) { "bad node id: $hex" }
    }

    /** First two bytes in upper case, shown in large type for setting up the demo topology. */
    val short: String get() = hex.take(4).uppercase()

    fun toBytes(): ByteArray = ByteArray(SIZE) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    override fun compareTo(other: NodeId): Int = hex.compareTo(other.hex)

    companion object {
        const val SIZE = 6

        fun of(bytes: ByteArray): NodeId {
            require(bytes.size == SIZE)
            return NodeId(bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) })
        }

        fun random(): NodeId = of(Random.nextBytes(SIZE))
    }
}
