package app.rubblemesh.protocol;

/** One record in an inventory: which node, which version. */
public final class InventoryEntry {
    public final NodeId nodeId;
    public final long version;

    public InventoryEntry(NodeId nodeId, long version) {
        this.nodeId = nodeId;
        this.version = version;
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof InventoryEntry)) return false;
        InventoryEntry e = (InventoryEntry) o;
        return version == e.version && nodeId.equals(e.nodeId);
    }

    @Override
    public int hashCode() {
        return nodeId.hashCode() * 31 + Long.hashCode(version);
    }
}
