package app.rubblemesh.hq.links;

/**
 * One directed edge of the RSSI neighbour graph (SPEC §13.1): node {@code from} heard node {@code to} over BLE.
 * Reported by every node in its signed record, and by the rescuer phone for what it hears itself.
 * Node ids and RSSI only; nothing from the profile.
 */
public record MeshLink(String from, String to, int rssi, long observedAt, String fromMode) {
}
