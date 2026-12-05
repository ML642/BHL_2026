package app.rubblemesh.node

import app.rubblemesh.data.CapturedPosition
import app.rubblemesh.data.NodeStore
import app.rubblemesh.data.OwnState
import app.rubblemesh.data.OwnStateStore
import app.rubblemesh.data.StoredCommand
import app.rubblemesh.protocol.Command
import app.rubblemesh.protocol.CommandId
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import kotlinx.coroutines.flow.StateFlow

/** Siren seam, so command execution can be tested without audio hardware. */
interface SirenControl {
    fun ring()
    fun stop()
}

/**
 * Owns node mode transitions (SPEC §2) and executes rescuer commands addressed to this node (SPEC §8.3).
 *
 * ```
 * IDLE ──SOS──▶ SOS ──all held SOS records downloaded──▶ BEACON_ONLY
 * IDLE ──"I'm safe, help relay"──▶ RELAY
 * SOS ──cancel within 5 s──▶ IDLE
 * any civilian mode ──"I'm rescued"──▶ IDLE
 * IDLE ◀──▶ RESCUER (rescuer on/off duty)
 * ```
 */
class ModeController(
    private val own: OwnStateStore,
    private val store: NodeStore,
    private val self: NodeId,
    private val siren: SirenControl,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
    private val log: (String) -> Unit = {},
) {
    val state: StateFlow<OwnState> = own.state
    val mode: Mode get() = own.state.value.mode

    /** Commands already handled; seeded with what the store held at start, so a restart never re-rings. */
    private val executed = HashSet<CommandId>().apply { store.commands.value.forEach { add(it.command.id) } }

    /** @return false when already in an SOS session. */
    fun onSos(): Boolean {
        if (mode == Mode.SOS || mode == Mode.BEACON_ONLY) return false
        own.update { OwnState(Mode.SOS, createdAt = nowSeconds(), position = null) }
        log("SOS triggered")
        return true
    }

    /** Position arrives a few seconds after the trigger (SPEC §5.3); it belongs to the current session only. */
    fun onPositionCaptured(position: CapturedPosition, sessionCreatedAt: Long) {
        own.update { s -> if (s.createdAt == sessionCreatedAt && s.createdAt != 0L) s.copy(position = position) else s }
    }

    fun onRelay() {
        if (mode != Mode.IDLE) return
        own.update { OwnState(Mode.RELAY) }
        log("relay on")
    }

    /** Cancel during the 5-s countdown. */
    fun onCancel() {
        if (mode != Mode.SOS) return
        own.update { OwnState(Mode.IDLE) }
        log("SOS cancelled")
    }

    fun onRescued() {
        if (mode == Mode.IDLE || mode == Mode.RESCUER) return
        siren.stop()
        own.update { OwnState(Mode.IDLE) }
        log("back to idle")
    }

    fun onRescuerDuty(on: Boolean) {
        val next = if (on) Mode.RESCUER else Mode.IDLE
        if (mode == next || (on && mode != Mode.IDLE)) return
        own.update { OwnState(next) }
    }

    /** Called for every new valid command; executes it once if it targets this node's current SOS session. */
    fun onCommand(stored: StoredCommand) {
        val command = stored.command
        if (!executed.add(command.id)) return
        val s = own.state.value
        if (s.createdAt != 0L && command.targets(self, s.createdAt)) {
            when (command.kind) {
                Command.Kind.RING -> siren.ring().also { log("RING from rescuer ${command.rescuerId.shortId}") }
                Command.Kind.RING_STOP -> siren.stop().also { log("RING_STOP") }
                Command.Kind.DOWNLOADED -> log("rescuer downloaded my data")
            }
        }
        evaluateBeaconOnly()
    }

    /**
     * SOS → BEACON_ONLY once every SOS record this node holds (its own and relayed ones) has a matching DOWNLOADED
     * command; otherwise the node would stop relaying victims deeper in the rubble (SPEC D7).
     */
    fun evaluateBeaconOnly() {
        val s = own.state.value
        if (s.mode != Mode.SOS) return
        val sosRecords = store.records.value.filter { it.record.isSos }
        val ownPublished = sosRecords.any { it.record.nodeId == self && it.record.createdAt == s.createdAt }
        if (!ownPublished) return
        if (sosRecords.all { store.isDownloaded(it.record.nodeId, it.record.createdAt) }) {
            own.update { if (it.mode == Mode.SOS) it.copy(mode = Mode.BEACON_ONLY) else it }
            log("all held SOS records downloaded → BEACON_ONLY")
        }
    }
}
