package app.rubblemesh.protocol;

/**
 * One BLE neighbour a node reports in its record (SPEC §7): who it hears and how loud. Feeds the RSSI neighbour
 * graph on the HQ dashboard. Wire form: {@code nodeId[6] ‖ rssi i8} (7 bytes).
 */
public final class Neighbour {
    public static final int SIZE = NodeId.SIZE + 1;
    /** At most this many neighbours per record; the owner keeps the strongest ones. */
    public static final int MAX_COUNT = 8;

    private final NodeId nodeId;
    private final int rssi;

    public Neighbour(NodeId nodeId, int rssi) {
        if (nodeId == null) throw new IllegalArgumentException("nodeId is required");
        this.nodeId = nodeId;
        this.rssi = Math.max(Byte.MIN_VALUE, Math.min(Byte.MAX_VALUE, rssi));
    }

    public NodeId getNodeId() {
        return nodeId;
    }

    /** dBm, clamped to the i8 range. */
    public int getRssi() {
        return rssi;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Neighbour && nodeId.equals(((Neighbour) o).nodeId) && rssi == ((Neighbour) o).rssi;
    }

    @Override
    public int hashCode() {
        return nodeId.hashCode() * 31 + rssi;
    }

    @Override
    public String toString() {
        return nodeId.getShortId() + "@" + rssi;
    }
}
