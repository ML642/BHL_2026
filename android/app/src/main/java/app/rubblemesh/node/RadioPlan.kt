package app.rubblemesh.node

import app.rubblemesh.ble.AdvInterval
import app.rubblemesh.ble.ScanPlan
import app.rubblemesh.ble.ScanProfile
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId

/**
 * What the radios do in each mode (SPEC §2 table). [advertise] null = beacon off; [scan] null = no scan.
 *
 * While a rescuer beacon was heard in the last 60 s every beaconing node advertises every 100 ms, so the hot/cold
 * finder gets ~10 RSSI samples a second instead of one (SPEC §10). BEACON_ONLY also turns the mesh back on in that
 * window (SPEC D14), so a RING can still reach a victim that has gone quiet.
 */
data class RadioPlan(val advertise: AdvInterval?, val scan: ScanPlan?, val mesh: Boolean) {
    companion object {
        /**
         * @param rescuerNearby a rescuer beacon was heard over BLE in the last 60 s.
         * @param rescuerInMesh Nearby currently sees a rescuer phone. A victim's low-power scan can miss the rescuer's
         *   beacon for minutes, so this also speeds the beacon up; it never turns BEACON_ONLY's mesh on (that would
         *   keep itself on).
         */
        fun of(mode: Mode, rescuerNearby: Boolean, finderTarget: NodeId?, rescuerInMesh: Boolean = false): RadioPlan {
            val beacon = beaconInterval(rescuerNearby || rescuerInMesh)
            return when (mode) {
                Mode.IDLE -> RadioPlan(null, null, mesh = false)
                Mode.SOS, Mode.RELAY -> RadioPlan(beacon, ScanPlan(ScanProfile.LOW_POWER), mesh = true)
                Mode.BEACON_ONLY -> RadioPlan(beacon, ScanPlan(ScanProfile.LOW_POWER), mesh = rescuerNearby)
                Mode.RESCUER -> RadioPlan(
                    AdvInterval.MEDIUM,
                    if (finderTarget == null) ScanPlan(ScanProfile.BALANCED) else ScanPlan(ScanProfile.LOW_LATENCY, finderTarget),
                    mesh = true,
                )
            }
        }

        private fun beaconInterval(rescuerAround: Boolean) = if (rescuerAround) AdvInterval.FAST else AdvInterval.SLOW
    }
}
