package app.rubblemesh.node

import android.os.SystemClock
import app.rubblemesh.ble.BeaconSighting
import app.rubblemesh.crypto.Signer
import app.rubblemesh.data.CapturedPosition
import app.rubblemesh.data.NodeStore
import app.rubblemesh.data.OwnState
import app.rubblemesh.protocol.Beacon
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.Neighbour
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.NodeRecord
import app.rubblemesh.protocol.Position
import app.rubblemesh.protocol.ProfileV1
import app.rubblemesh.protocol.Protocol

/** Builds this node's beacon from its state (SPEC §4.2, §5). */
object BeaconFactory {
    private const val HOME_RADIUS_M = 100.0

    fun build(
        self: NodeId,
        state: OwnState,
        profile: ProfileV1?,
        battery: Int,
        dataHash: ByteArray,
        nowSeconds: Long,
        hasProfile: Boolean,
    ): Beacon {
        val b = Beacon.builder(self, state.mode)
            .battery(battery.coerceIn(0, 100))
            .floor(floorFor(state.position, profile))
            .dh(state.dhDm.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()))
            .autoRelay(state.mode == Mode.RELAY && state.autoRelay)
            .minutesSinceTrigger(Beacon.minutesSince(state.createdAt, nowSeconds))
            .dataHash(dataHash)
            .hasProfile(hasProfile)
        state.position?.let { p ->
            val offset = Position.encode(p.lat, p.lon)
            val accuracy = if (p.fromHome) 0 else p.accuracyM.coerceIn(1, 255)
            b.position(offset.dx, offset.dy, accuracy, true)
        }
        return b.build()
    }

    /** The profile's floor is used only at home: position from the address, or GPS within 100 m of it. */
    fun floorFor(position: CapturedPosition?, profile: ProfileV1?): Int {
        if (position == null || profile == null || !profile.hasHome()) return Beacon.FLOOR_UNKNOWN
        if (position.fromHome) return profile.homeFloor
        val home = Position.LatLon(profile.homeLatE6 / 1e6, profile.homeLonE6 / 1e6)
        val distance = Position.distanceMetres(home, Position.LatLon(position.lat, position.lon))
        return if (distance <= HOME_RADIUS_M) profile.homeFloor else Beacon.FLOOR_UNKNOWN
    }
}

/** Picks the BLE neighbours a node reports in its record for the HQ neighbour graph (SPEC §7). */
object NeighbourSelector {
    /** A node heard in the last minute counts as a neighbour. */
    const val MAX_AGE_MS = 60_000L

    /**
     * @param allowList the demo allow-list (SPEC §16), null when demo topology is off. With it on, only phones this
     *   node may link with count, so the graph shows the simulated topology instead of every phone on the demo table.
     */
    fun select(
        sightings: Map<NodeId, BeaconSighting>,
        allowList: Set<NodeId>? = null,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): List<Neighbour> =
        sightings.values
            .filter { nowElapsedMs - it.elapsedMs <= MAX_AGE_MS }
            .filter { allowList == null || it.beacon.nodeId in allowList }
            .sortedByDescending { it.rssi }
            .take(Neighbour.MAX_COUNT)
            .map { Neighbour(it.beacon.nodeId, it.rssi) }
}

/**
 * Signs and stores this node's own record (SPEC §7). Call only for meaningful changes: mode, position capture,
 * profile save, battery crossing a 10 % boundary, a change in which neighbours it hears. Relays publish without
 * the profile.
 */
class OwnRecordPublisher(
    private val signer: Signer,
    private val store: NodeStore,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private var lastVersion = store.record(signer.nodeId)?.record?.version ?: 0L

    fun publish(
        state: OwnState,
        profile: ProfileV1?,
        sharedCiphertext: ByteArray?,
        battery: Int,
        nowSeconds: Long,
        neighbours: List<Neighbour> = emptyList(),
    ) {
        // The profile travels only inside an SOS session: relays and retired nodes publish without it.
        val ciphertext = if (state.createdAt == 0L || sharedCiphertext == null) ByteArray(0) else sharedCiphertext
        val beacon = BeaconFactory.build(
            signer.nodeId, state, profile, battery, ByteArray(Protocol.DATA_HASH_SIZE), nowSeconds, ciphertext.isNotEmpty(),
        )
        val version = maxOf(nowMs(), lastVersion + 1)
        val unsigned = NodeRecord.unsigned(version, state.createdAt, beacon, signer.publicKey, ciphertext, neighbours)
        store.upsertRecord(unsigned.withSignature(signer.sign(unsigned.signedBytes())).encode(), from = null)
        lastVersion = version
    }

    /**
     * Leaving for IDLE (SOS cancelled, "I'm rescued", relay stopped): replaces a live record with a final IDLE one
     * without createdAt or profile, so rescuers, HQ and the BEACON_ONLY rule stop counting this node (SPEC §2).
     * @return false when there is nothing to retire (no own record, or it is already IDLE).
     */
    fun retire(battery: Int, nowSeconds: Long): Boolean {
        val current = store.record(signer.nodeId)?.record ?: return false
        if (current.beacon.mode == Mode.IDLE) return false
        publish(OwnState(), null, null, battery, nowSeconds)
        return true
    }
}
