package app.rubblemesh.ble

import app.rubblemesh.protocol.Beacon
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import org.junit.Assert.assertEquals
import org.junit.Test

class SightingRegistryTest {
    private val self = NodeId.fromHex("010000000001")
    private val peer = NodeId.fromHex("020000000002")

    @Test
    fun fastBeaconsStillRefreshUiMapOncePerSecond() {
        val registry = SightingRegistry { self }
        val beacon = Beacon.builder(peer, Mode.BEACON_ONLY).battery(50).build()

        // 100 ms boosted beacons over 2.5 seconds
        for (i in 0..25) {
            val t = i * 100L
            registry.add(BeaconSighting(beacon, rssi = -70 - i, elapsedMs = t, wallMs = t))
        }

        val published = registry.sightings.value[peer]
        assertEquals(2_000L, published?.elapsedMs)
        assertEquals(-90, published?.rssi)
    }

    @Test
    fun inventedNodeIdsCannotGrowTheMapWithoutBound() {
        val registry = SightingRegistry { self }
        repeat(SightingRegistry.MAX_NODES * 4) { i ->
            val id = NodeId.of(ByteArray(6) { b -> (i shr (8 * (b % 4))).toByte() }.also { it[5] = 0x7F })
            val beacon = Beacon.builder(id, Mode.SOS).build()
            registry.add(BeaconSighting(beacon, rssi = -60, elapsedMs = i.toLong(), wallMs = i.toLong()))
        }
        assertEquals(SightingRegistry.MAX_NODES, registry.sightings.value.size)
    }
}
