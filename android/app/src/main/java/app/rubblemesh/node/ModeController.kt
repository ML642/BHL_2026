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
 * BEACON_ONLY ──an SOS record arrives that nobody downloaded yet──▶ SOS (relay it until a rescuer has it)
 * IDLE ──"I'm safe, help relay" / SOS heard nearby (auto-relay)──▶ RELAY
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

    /** Last height change measured by Guard mode: (unix s of the shaking, dh in decimetres). */
    private var lastHeight: Pair<Long, Int>? = null

    /** @return false when already in an SOS session. */
    fun onSos(): Boolean {
        if (mode == Mode.SOS || mode == Mode.BEACON_ONLY) return false
        val now = nowSeconds()
        val dh = lastHeight?.takeIf { (eventAt, _) -> belongsToSession(eventAt, now) }?.second ?: 0
        own.update { OwnState(Mode.SOS, createdAt = now, position = null, dhDm = dh) }
        log("SOS triggered")
        return true
    }

    /**
     * Guard mode measured how far the phone moved vertically during the shaking at [eventAt] (SPEC §5.4). It is
     * attached to an SOS session that starts within 5 minutes after the shaking (or is already running then).
     */
    fun onHeightChange(dhDm: Int, eventAt: Long) {
        lastHeight = eventAt to dhDm
        own.update { s -> if (s.createdAt != 0L && belongsToSession(eventAt, s.createdAt)) s.copy(dhDm = dhDm) else s }
        log("height change ${"%.1f".format(dhDm / 10.0)} m")
    }

    private fun belongsToSession(eventAt: Long, createdAt: Long) =
        createdAt - eventAt in -HEIGHT_EARLY_S..HEIGHT_WINDOW_S

    /** Position arrives a few seconds after the trigger (SPEC §5.3); it belongs to the current session only. */
    fun onPositionCaptured(position: CapturedPosition, sessionCreatedAt: Long) {
        own.update { s -> if (s.createdAt == sessionCreatedAt && s.createdAt != 0L) s.copy(position = position) else s }
    }

    /** @param auto true when woken by an SOS beacon nearby rather than by the owner (SPEC §15.4 S1). */
    fun onRelay(auto: Boolean = false): Boolean {
        if (mode != Mode.IDLE) return false
        own.update { OwnState(Mode.RELAY, autoRelay = auto) }
        log(if (auto) "relay on (auto: SOS heard nearby)" else "relay on")
        return true
    }

    /**
     * Cancel during the 5-s countdown only (SPEC §15.2). Later the owner leaves SOS with "I'm rescued" (hold 2 s);
     * a stray tap on a re-shown Cancel button must never end a live SOS.
     * @return false when there is no SOS or its cancel window has passed.
     */
    fun onCancel(): Boolean {
        val s = own.state.value
        if (s.mode != Mode.SOS || nowSeconds() - s.createdAt > CANCEL_WINDOW_S) return false
        siren.stop()
        own.update { OwnState(Mode.IDLE) }
        log("SOS cancelled")
        return true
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
     * command; otherwise the node would stop relaying victims deeper in the rubble (SPEC D7). For the same reason
     * BEACON_ONLY → SOS when a new SOS record arrives (during a rescuer's visit, D14) that nobody downloaded yet:
     * the mesh stays on until a rescuer has it too.
     */
    fun evaluateBeaconOnly() {
        val s = own.state.value
        if (s.mode != Mode.SOS && s.mode != Mode.BEACON_ONLY) return
        val sosRecords = store.records.value.filter { it.record.isSos }
        val ownPublished = sosRecords.any { it.record.nodeId == self && it.record.createdAt == s.createdAt }
        if (!ownPublished) return
        val allDownloaded = sosRecords.all { store.isDownloaded(it.record.nodeId, it.record.createdAt) }
        if (s.mode == Mode.SOS && allDownloaded) {
            own.update { if (it.mode == Mode.SOS) it.copy(mode = Mode.BEACON_ONLY) else it }
            log("all held SOS records downloaded → BEACON_ONLY")
        } else if (s.mode == Mode.BEACON_ONLY && !allDownloaded) {
            own.update { if (it.mode == Mode.BEACON_ONLY) it.copy(mode = Mode.SOS) else it }
            log("new SOS record not downloaded yet → back to SOS to relay it")
        }
    }

    companion object {
        /** Seconds after the SOS trigger during which Cancel works (SPEC §15.2). */
        const val CANCEL_WINDOW_S = 5L

        /** An SOS up to 5 min after the shaking belongs to it; a manual SOS pressed during the shaking too. */
        private const val HEIGHT_WINDOW_S = 300L
        private const val HEIGHT_EARLY_S = 30L
    }
}
