package app.rubblemesh.ble

import app.rubblemesh.protocol.Bytes
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Latest BLE sighting per node, plus a raw stream for the finder. Shared by the service (which feeds it) and the UI.
 * The UI map is refreshed at most once per second per node to keep recomposition cheap; the raw stream is not throttled.
 */
class SightingRegistry(private val self: () -> NodeId) {
    private val latest = HashMap<NodeId, BeaconSighting>()
    private val publishedAt = HashMap<NodeId, Long>()

    private val _sightings = MutableStateFlow<Map<NodeId, BeaconSighting>>(emptyMap())
    val sightings: StateFlow<Map<NodeId, BeaconSighting>> = _sightings.asStateFlow()

    private val _raw = MutableSharedFlow<BeaconSighting>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val raw: SharedFlow<BeaconSighting> = _raw.asSharedFlow()

    private val _lastRescuerSeenMs = MutableStateFlow(0L)
    /** elapsedRealtime of the last RESCUER beacon heard; drives the BEACON_ONLY boost (SPEC §2). */
    val lastRescuerSeenMs: StateFlow<Long> = _lastRescuerSeenMs.asStateFlow()

    @Synchronized
    fun add(s: BeaconSighting) {
        val node = s.beacon.nodeId
        if (node == self()) return
        _raw.tryEmit(s)
        if (s.beacon.mode == Mode.RESCUER) _lastRescuerSeenMs.value = s.elapsedMs
        val previous = latest[node]
        latest[node] = s
        val lastPub = publishedAt[node]
        if (lastPub == null || s.elapsedMs - lastPub >= UI_REFRESH_MS || previous?.beacon?.mode != s.beacon.mode) {
            publishedAt[node] = s.elapsedMs
            _sightings.value = HashMap(latest)
        }
    }

    /** dataHash of the latest beacon from [node] as hex, or null if not heard. */
    fun dataHashHex(node: NodeId): String? = synchronized(this) { latest[node]?.beacon?.dataHash?.let(Bytes::toHex) }

    private companion object {
        const val UI_REFRESH_MS = 1_000L
    }
}
