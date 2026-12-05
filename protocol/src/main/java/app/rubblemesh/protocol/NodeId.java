package app.rubblemesh.protocol;

import java.util.Arrays;

/** 6-byte node id: {@code SHA-256(nodePublicKey)[0..6)} (SPEC §3). Ordered as unsigned bytes. */
public final class NodeId implements Comparable<NodeId> {
    public static final int SIZE = Protocol.NODE_ID_SIZE;

    private final byte[] bytes;

    private NodeId(byte[] bytes) {
        this.bytes = bytes;
    }

    public static NodeId of(byte[] bytes) {
        if (bytes.length != SIZE) throw new IllegalArgumentException("node id must be " + SIZE + " bytes");
        return new NodeId(bytes.clone());
    }

    public static NodeId fromHex(String hex) {
        return of(Bytes.fromHex(hex));
    }

    public static NodeId fromPublicKey(byte[] publicKey) {
        return new NodeId(Arrays.copyOf(Bytes.sha256(publicKey), SIZE));
    }

    public byte[] toBytes() {
        return bytes.clone();
    }

    /** 12 lowercase hex chars. */
    public String getHex() {
        return Bytes.toHex(bytes);
    }

    /** First 4 hex chars in upper case: what the UI shows. */
    public String getShortId() {
        return getHex().substring(0, 4).toUpperCase(java.util.Locale.ROOT);
    }

    @Override
    public int compareTo(NodeId other) {
        return Bytes.compareUnsigned(bytes, other.bytes);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof NodeId && Arrays.equals(bytes, ((NodeId) o).bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return getHex();
    }
}
