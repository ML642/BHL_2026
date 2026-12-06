package app.rubblemesh.ui.rescuer

import app.rubblemesh.ble.BeaconSighting
import app.rubblemesh.crypto.RescuerKeys
import app.rubblemesh.data.CapturedPosition
import app.rubblemesh.data.NodeStore
import app.rubblemesh.data.StoredRecord
import app.rubblemesh.protocol.Beacon
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.NodeRecord
import app.rubblemesh.protocol.Position
import app.rubblemesh.protocol.Priority
import app.rubblemesh.protocol.ProfileV1
import app.rubblemesh.protocol.Tag
import java.util.Base64
import java.util.Calendar

/** One row of the rescuer's list (SPEC §12). [profile] is decrypted on demand and lives in memory only. */
data class VictimItem(
    val nodeId: NodeId,
    val createdAt: Long,
    val recordVersion: Long,
    val isSos: Boolean,
    val score: Int,
    val basePriority: Int,
    val tags: List<Tag>,
    val profile: ProfileV1?,
    val hasProfile: Boolean,
    val floor: Int?,
    val dhDm: Int,
    val position: Position.LatLon?,
    val accuracyM: Int?,
    val distanceM: Double?,
    val bearingDeg: Double?,
    val battery: Int,
    val mode: Mode,
    val minutesSinceTrigger: Int,
    /** Short id of the peer that handed us this record, or null when we heard it directly. */
    val via: String?,
    val downloaded: Boolean,
    /** RSSI of a live BLE sighting (last minute); null when not heard recently. */
    val lastRssi: Int?,
    /** Relay that woke by itself on an SOS (SPEC §15.4): phone present, owner may be unconscious. */
    val autoRelay: Boolean,
    /** Unix s of a live BLE sighting (last minute), else of the record arrival. */
    val observedAt: Long,
    /**
     * Minutes since the newest sign from this phone: its last beacon heard here or its last signed record, whichever
     * is later. A record that never arrives (a lost "no longer in SOS") leaves a victim on the list; this shows how
     * old that news is.
     */
    val minutesSinceUpdate: Int,
    /**
     * The record's HPKE profile ciphertext as received, base64 (a String keeps data-class equality by value). HQ stores
     * it but only a rescuer key can open it (SPEC §13.1).
     */
    val profileCt: String? = null,
)

/** Builds the prioritized victim list from gossip records, commands and live BLE sightings. */
class VictimBoard(private val store: NodeStore, private val keys: RescuerKeys) {
    /** In-memory only (SPEC §12): profiles are never written to disk on the rescuer phone. */
    private val profileCache = HashMap<Pair<NodeId, Long>, ProfileV1?>()

    @Synchronized
    fun items(
        records: List<StoredRecord>,
        sightings: Map<NodeId, BeaconSighting>,
        rescuer: CapturedPosition?,
        nowSeconds: Long,
    ): List<VictimItem> = records
        .map { item(it, sightings[it.record.nodeId], rescuer, nowSeconds) }
        .sortedWith { a, b ->
            if (a.isSos != b.isSos) (if (a.isSos) -1 else 1)
            else Priority.compare(a.score, a.createdAt, b.score, b.createdAt)
        }

    @Synchronized
    fun forget() = profileCache.clear()

    private fun item(stored: StoredRecord, heard: BeaconSighting?, rescuer: CapturedPosition?, now: Long): VictimItem {
        val record = stored.record
        val beacon = record.beacon
        // Live beacon values override the record only while fresh and newer than the record we received.
        val retired = !record.isSos && beacon.mode == Mode.IDLE
        val sighting = heard?.takeIf { !retired && now * 1000 - it.wallMs <= LIVE_SIGHTING_MS && it.wallMs >= stored.receivedAt }
        val profile = if (record.hasProfile) decrypt(stored) else null
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val base = profile?.let { Priority.base(it, year) } ?: 0
        val battery = sighting?.beacon?.battery ?: beacon.battery
        val position = if (beacon.isPositionValid && rescuer != null) {
            Position.decode(beacon.dx, beacon.dy, rescuer.lat, rescuer.lon)
        } else {
            null
        }
        val here = rescuer?.let { Position.LatLon(it.lat, it.lon) }
        return VictimItem(
            nodeId = record.nodeId,
            createdAt = record.createdAt,
            recordVersion = record.version,
            isSos = record.isSos,
            score = if (record.isSos) Priority.score(base, record.createdAt, now, battery) else 0,
            basePriority = base,
            tags = profile?.let { Tag.of(it, year) }.orEmpty(),
            profile = profile,
            hasProfile = record.hasProfile,
            floor = beacon.floor.takeIf { it != Beacon.FLOOR_UNKNOWN },
            dhDm = beacon.dh,
            position = position,
            accuracyM = position?.let { beacon.accuracy },
            distanceM = if (position != null && here != null) Position.distanceMetres(here, position) else null,
            bearingDeg = if (position != null && here != null) Position.bearingDegrees(here, position) else null,
            battery = battery,
            mode = sighting?.beacon?.mode ?: beacon.mode,
            minutesSinceTrigger = sighting?.beacon?.minutesSinceTrigger?.takeIf { it > 0 }
                ?: Beacon.minutesSince(record.createdAt, now),
            via = stored.receivedFrom?.takeIf { it != record.nodeId }?.shortId,
            downloaded = record.isSos && store.isDownloaded(record.nodeId, record.createdAt),
            lastRssi = sighting?.rssi,
            autoRelay = !record.isSos && (sighting?.beacon ?: beacon).isAutoRelay,
            observedAt = (sighting?.wallMs ?: stored.receivedAt) / 1000,
            minutesSinceUpdate = minutesSinceUpdate(record, heard?.takeIf { !retired }, now),
            profileCt = if (record.hasProfile) Base64.getEncoder().encodeToString(record.ciphertext) else null,
        )
    }

    /** [record].version is the owner's unix ms of signing; clamped so a phone with a fast clock reads as "now". */
    private fun minutesSinceUpdate(record: NodeRecord, heard: BeaconSighting?, now: Long): Int {
        val lastSign = maxOf(minOf(record.version / 1000, now), (heard?.wallMs ?: 0L) / 1000)
        return ((now - lastSign) / 60).toInt()
    }

    /** Caches one decrypted version per node; nothing is cached while the key bundle is missing. */
    private fun decrypt(stored: StoredRecord): ProfileV1? {
        val node = stored.record.nodeId
        val key = node to stored.record.version
        if (key in profileCache) return profileCache[key]
        if (!keys.imported.value) return null
        val profile = keys.decryptProfile(stored.record.ciphertext, node)
        profileCache.keys.removeAll { it.first == node }
        profileCache[key] = profile
        return profile
    }

    private companion object {
        /** A beacon heard within the last minute counts as live (same window as the record's neighbours). */
        const val LIVE_SIGHTING_MS = 60_000L
    }
}
