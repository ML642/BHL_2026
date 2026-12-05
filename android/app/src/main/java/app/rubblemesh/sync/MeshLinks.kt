package app.rubblemesh.sync

import app.rubblemesh.ble.BeaconSighting
import app.rubblemesh.data.StoredRecord
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId

/**
 * One directed edge of the RSSI neighbour graph: [from] heard [to] at [rssi] dBm (SPEC §13.1 `links`).
 * [toMode] is known only when this phone heard [to]'s beacon itself; it is not sent to HQ.
 */
data class MeshLink(
    val from: NodeId,
    val to: NodeId,
    val rssi: Int,
    val observedAt: Long,
    val fromMode: Mode,
    val toMode: Mode? = null,
)

/**
 * Collects the neighbour graph HQ draws (SPEC §14): what every node reported in its signed record, plus what the
 * rescuer's own phone hears right now. Only node ids and RSSI; nothing from the profile.
 */
object MeshLinks {
    /** The rescuer's own sightings count for this long; the nodes' reports carry their own record time. */
    const val RESCUER_SIGHTING_MAX_AGE_MS = 120_000L

    /**
     * @param allowList the demo allow-list (SPEC §16), or null when demo topology is off. With it on, this phone
     *   reports only the phones it may link with, the same rule every node applies to its own neighbour list.
     */
    fun collect(
        records: List<StoredRecord>,
        sightings: Map<NodeId, BeaconSighting>,
        rescuer: NodeId,
        nowElapsedMs: Long,
        allowList: Set<NodeId>? = null,
    ): List<MeshLink> {
        val reported = records.flatMap { stored ->
            val r = stored.record
            r.neighbours.map { MeshLink(r.nodeId, it.nodeId, it.rssi, r.version / 1000, r.beacon.mode) }
        }
        val heard = sightings.values
            .filter { nowElapsedMs - it.elapsedMs <= RESCUER_SIGHTING_MAX_AGE_MS }
            .filter { allowList == null || it.beacon.nodeId in allowList }
            .map { MeshLink(rescuer, it.beacon.nodeId, it.rssi, it.wallMs / 1000, Mode.RESCUER, it.beacon.mode) }
        return reported + heard
    }
}
