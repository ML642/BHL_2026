package app.rubblemesh.sync

import app.rubblemesh.ble.BeaconSighting
import app.rubblemesh.crypto.Ed25519Signer
import app.rubblemesh.crypto.Ed25519Verifier
import app.rubblemesh.data.NodeStore
import app.rubblemesh.protocol.Beacon
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.Neighbour
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.NodeRecord
import org.junit.Assert.assertEquals
import org.junit.Test

class MeshLinksTest {
    private val rescuer = NodeId.fromHex("aaaaaaaaaaaa")
    private val far = NodeId.fromHex("cccccccccccc")

    @Test
    fun combinesReportedNeighboursWithWhatTheRescuerHears() {
        val signer = Ed25519Signer.generate()
        val store = NodeStore(Ed25519Verifier, Ed25519Signer.generate().publicKey)
        val unsigned = NodeRecord.unsigned(
            1_764_939_512_345L, 0, Beacon.builder(signer.nodeId, Mode.RELAY).build(), signer.publicKey, ByteArray(0),
            listOf(Neighbour(far, -80)),
        )
        store.upsertRecord(unsigned.withSignature(signer.sign(unsigned.signedBytes())).encode(), from = null)

        val now = 1_000_000L
        val fresh = BeaconSighting(Beacon.builder(signer.nodeId, Mode.RELAY).build(), -62, now - 5_000, 1_764_939_600_000L)
        val stale = BeaconSighting(Beacon.builder(far, Mode.SOS).build(), -90, now - 300_000, 1_764_939_300_000L)
        val links = MeshLinks.collect(store.records.value, mapOf(signer.nodeId to fresh, far to stale), rescuer, now)

        assertEquals(
            listOf(
                MeshLink(signer.nodeId, far, -80, 1_764_939_512L, Mode.RELAY),
                MeshLink(rescuer, signer.nodeId, -62, 1_764_939_600L, Mode.RESCUER, Mode.RELAY),
            ),
            links,
        )
    }

    @Test
    fun demoTopologyKeepsOnlyAllowListedPhonesTheRescuerHears() {
        val now = 1_000_000L
        val near = NodeId.fromHex("bbbbbbbbbbbb")
        val sightings = listOf(near, far).associateWith { BeaconSighting(Beacon.builder(it, Mode.RELAY).build(), -60, now, 0) }
        val links = MeshLinks.collect(emptyList(), sightings, rescuer, now, allowList = setOf(near))
        assertEquals(listOf(near), links.map { it.to })
    }
}
