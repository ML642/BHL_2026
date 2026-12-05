package app.rubblemesh.sync

import app.rubblemesh.ble.BeaconSighting
import app.rubblemesh.data.StoredRecord
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId

/** One directed edge of the RSSI neighbour graph: [from] heard [to] at [rssi] dBm (SPEC §13.1 `links`). */
data class MeshLink(val from: NodeId, val to: NodeId, val rssi: Int, val observedAt: Long, val fromMode: Mode)

/**
 * Collects the neighbour graph HQ draws (SPEC §14): what every node reported in its signed record, plus what the
 * rescuer's own phone hears right now. Only node ids and RSSI; nothing from the profile.
 */
object MeshLinks {
    /** The rescuer's own sightings count for this long; the nodes' reports carry their own record time. */
    const val RESCUER_SIGHTING_MAX_AGE_MS = 120_000L

    fun collect(
        records: List<StoredRecord>,
        sightings: Map<NodeId, BeaconSighting>,
        rescuer: NodeId,
        nowElapsedMs: Long,
    ): List<MeshLink> {
        val reported = records.flatMap { stored ->
            val r = stored.record
            r.neighbours.map { MeshLink(r.nodeId, it.nodeId, it.rssi, r.version / 1000, r.beacon.mode) }
        }
        val heard = sightings.values
            .filter { nowElapsedMs - it.elapsedMs <= RESCUER_SIGHTING_MAX_AGE_MS }
            .map { MeshLink(rescuer, it.beacon.nodeId, it.rssi, it.wallMs / 1000, Mode.RESCUER) }
        return reported + heard
    }
}
