package app.rubblemesh.node

import app.rubblemesh.ble.AdvInterval
import app.rubblemesh.ble.ScanPlan
import app.rubblemesh.ble.ScanProfile
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId

/**
 * What the radios do in each mode (SPEC §2 table). [advertise] null = beacon off; [scan] null = no scan.
 *
 * BEACON_ONLY turns the mesh back on while a rescuer beacon was heard in the last 60 s (SPEC D14), so a RING
 * can still reach a victim that has gone quiet.
 */
data class RadioPlan(val advertise: AdvInterval?, val scan: ScanPlan?, val mesh: Boolean) {
    companion object {
        fun of(mode: Mode, rescuerNearby: Boolean, finderTarget: NodeId?): RadioPlan = when (mode) {
            Mode.IDLE -> RadioPlan(null, null, mesh = false)
            Mode.SOS, Mode.RELAY -> RadioPlan(AdvInterval.SLOW, ScanPlan(ScanProfile.LOW_POWER), mesh = true)
            Mode.BEACON_ONLY -> RadioPlan(
                if (rescuerNearby) AdvInterval.FAST else AdvInterval.SLOW,
                ScanPlan(ScanProfile.LOW_POWER),
                mesh = rescuerNearby,
            )
            Mode.RESCUER -> RadioPlan(
                AdvInterval.MEDIUM,
                if (finderTarget == null) ScanPlan(ScanProfile.BALANCED) else ScanPlan(ScanProfile.LOW_LATENCY, finderTarget),
                mesh = true,
            )
        }
    }
}
