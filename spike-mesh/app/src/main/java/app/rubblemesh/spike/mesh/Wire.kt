package app.rubblemesh.spike.mesh

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets.UTF_8

/** A test message flooded through the mesh. [path] starts with the origin and ends with the last sender. */
data class MeshMessage(
    val id: Long,
    val createdAt: Long,
    val text: String,
    val path: List<NodeId>,
) {
    val origin: NodeId get() = path.first()
}

/**
 * Spike wire formats, little-endian like the real protocol.
 *
 * endpointInfo (10 B, same layout as SPEC §9.1): magic "RM" ‖ version u8 ‖ nodeId[6] ‖ mode u8
 * MESSAGE frame: type 0x10 ‖ id i64 ‖ createdAt i64 ‖ pathLen u8 ‖ pathLen × nodeId[6] ‖ textLen u16 ‖ utf8 text
 */
object Wire {
    private const val MAGIC_0: Byte = 0x52 // 'R'
    private const val MAGIC_1: Byte = 0x4D // 'M'
    private const val VERSION: Byte = 1
    private const val MODE_RELAY: Byte = 2
    private const val ENDPOINT_INFO_SIZE = 10
    private const val TYPE_MESSAGE: Byte = 0x10
    private const val MAX_TEXT_BYTES = 512

    /** A message is not relayed once it has passed through this many nodes. */
    const val MAX_PATH = 8

    fun encodeEndpointInfo(self: NodeId): ByteArray =
        ByteBuffer.allocate(ENDPOINT_INFO_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .put(MAGIC_0).put(MAGIC_1).put(VERSION)
            .put(self.toBytes())
            .put(MODE_RELAY)
            .array()

    /** Returns null for endpoints that are not ours (other magic or version). */
    fun decodeEndpointInfo(bytes: ByteArray?): NodeId? {
        if (bytes == null || bytes.size != ENDPOINT_INFO_SIZE) return null
        if (bytes[0] != MAGIC_0 || bytes[1] != MAGIC_1 || bytes[2] != VERSION) return null
        return NodeId.of(bytes.copyOfRange(3, 3 + NodeId.SIZE))
    }

    fun encodeMessage(message: MeshMessage): ByteArray {
        require(message.path.size in 1..MAX_PATH) { "path size ${message.path.size}" }
        val text = message.text.toByteArray(UTF_8)
        require(text.size <= MAX_TEXT_BYTES) { "text too long" }
        val size = 1 + 8 + 8 + 1 + message.path.size * NodeId.SIZE + 2 + text.size
        val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(TYPE_MESSAGE).putLong(message.id).putLong(message.createdAt)
        buf.put(message.path.size.toByte())
        message.path.forEach { buf.put(it.toBytes()) }
        buf.putShort(text.size.toShort()).put(text)
        return buf.array()
    }

    /** Returns null for anything malformed: wrong type, bad path length, truncated or trailing bytes. */
    fun decodeMessage(bytes: ByteArray): MeshMessage? {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return try {
            if (buf.get() != TYPE_MESSAGE) return null
            val id = buf.long
            val createdAt = buf.long
            val pathSize = buf.get().toInt() and 0xFF
            if (pathSize !in 1..MAX_PATH) return null
            val path = List(pathSize) { NodeId.of(ByteArray(NodeId.SIZE).also { buf.get(it) }) }
            val textSize = buf.short.toInt() and 0xFFFF
            if (textSize > MAX_TEXT_BYTES) return null
            val text = ByteArray(textSize).also { buf.get(it) }
            if (buf.hasRemaining()) return null
            MeshMessage(id, createdAt, String(text, UTF_8), path)
        } catch (e: BufferUnderflowException) {
            null
        }
    }
}
