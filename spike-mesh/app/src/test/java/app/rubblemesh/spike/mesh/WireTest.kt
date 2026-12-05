package app.rubblemesh.spike.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WireTest {
    private val a = NodeId("0102030405a6")
    private val b = NodeId("ff0000000001")

    @Test
    fun endpointInfoRoundTrips() {
        val bytes = Wire.encodeEndpointInfo(a)
        assertEquals(10, bytes.size)
        assertEquals(a, Wire.decodeEndpointInfo(bytes))
    }

    @Test
    fun endpointInfoWithForeignMagicIsIgnored() {
        val bytes = Wire.encodeEndpointInfo(a).also { it[0] = 0 }
        assertNull(Wire.decodeEndpointInfo(bytes))
        assertNull(Wire.decodeEndpointInfo(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun messageRoundTrips() {
        val message = MeshMessage(id = -42L, createdAt = 1_765_000_000_000L, text = "#1 from Pixel ✓", path = listOf(a, b))
        assertEquals(message, Wire.decodeMessage(Wire.encodeMessage(message)))
    }

    @Test
    fun messageIsLittleEndian() {
        val bytes = Wire.encodeMessage(MeshMessage(id = 1L, createdAt = 0L, text = "", path = listOf(a)))
        assertEquals(0x10.toByte(), bytes[0])
        assertEquals(1.toByte(), bytes[1])
        assertEquals(0.toByte(), bytes[8])
    }

    @Test
    fun truncatedOrPaddedMessageIsRejected() {
        val bytes = Wire.encodeMessage(MeshMessage(7L, 0L, "hello", listOf(a)))
        assertNull(Wire.decodeMessage(bytes.copyOf(bytes.size - 1)))
        assertNull(Wire.decodeMessage(bytes + 0.toByte()))
        assertNull(Wire.decodeMessage(ByteArray(0)))
    }

    @Test
    fun nodeIdComparesAsUnsignedBytes() {
        assertTrue(a < b)
        assertEquals("FF00", b.short)
        assertEquals(b, NodeId.of(b.toBytes()))
    }
}
