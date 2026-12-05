package app.rubblemesh.protocol;

import java.util.Arrays;

/**
 * Signed node record v1 (SPEC §7). Built unsigned by the owner, signed over {@link #signedBytes()},
 * then gossiped. Every receiver checks {@link #isValid(SignatureVerifier)} before storing it.
 */
public final class NodeRecord {
    public static final int FORMAT = 1;
    public static final int HEADER_SIZE = 84;
    public static final int MAX_SIZE = HEADER_SIZE + Protocol.MAX_CIPHERTEXT + Protocol.SIGNATURE_SIZE;

    private final NodeId nodeId;
    private final long version;
    private final long createdAt;
    private final Beacon beacon;
    private final byte[] publicKey;
    private final byte[] ciphertext;
    private final byte[] signature;

    private NodeRecord(NodeId nodeId, long version, long createdAt, Beacon beacon, byte[] publicKey,
                       byte[] ciphertext, byte[] signature) {
        this.nodeId = nodeId;
        this.version = version;
        this.createdAt = createdAt;
        this.beacon = beacon;
        this.publicKey = publicKey;
        this.ciphertext = ciphertext;
        this.signature = signature;
    }

    /**
     * @param version   unix ms of the owner's last meaningful change
     * @param createdAt unix s of the SOS trigger, 0 for a relay
     * @param beacon    current beacon; its volatile fields are zeroed here
     */
    public static NodeRecord unsigned(long version, long createdAt, Beacon beacon, byte[] publicKey, byte[] ciphertext) {
        if (publicKey.length != Protocol.PUBLIC_KEY_SIZE) throw new IllegalArgumentException("public key must be 32 bytes");
        if (ciphertext.length > Protocol.MAX_CIPHERTEXT) throw new IllegalArgumentException("ciphertext too long");
        NodeId id = NodeId.fromPublicKey(publicKey);
        if (!id.equals(beacon.getNodeId())) throw new IllegalArgumentException("beacon nodeId does not match key");
        return new NodeRecord(id, version, createdAt, beacon.snapshot(), publicKey.clone(), ciphertext.clone(), null);
    }

    public NodeRecord withSignature(byte[] signature) {
        if (signature.length != Protocol.SIGNATURE_SIZE) throw new IllegalArgumentException("signature must be 64 bytes");
        return new NodeRecord(nodeId, version, createdAt, beacon, publicKey, ciphertext, signature.clone());
    }

    /** Bytes {@code [0, 84 + ctLen)}: what the node key signs. */
    public byte[] signedBytes() {
        return new LeWriter(HEADER_SIZE + ciphertext.length)
                .u8(FORMAT)
                .bytes(nodeId.toBytes())
                .i64(version)
                .i64(createdAt)
                .bytes(beacon.encode(), Beacon.SIZE)
                .bytes(publicKey, Protocol.PUBLIC_KEY_SIZE)
                .u16(ciphertext.length)
                .bytes(ciphertext)
                .toByteArray();
    }

    public byte[] encode() {
        if (signature == null) throw new IllegalStateException("record is not signed");
        byte[] head = signedBytes();
        byte[] out = Arrays.copyOf(head, head.length + signature.length);
        System.arraycopy(signature, 0, out, head.length, signature.length);
        return out;
    }

    /** Structural parse only; call {@link #isValid(SignatureVerifier)} before trusting the content. */
    public static NodeRecord decode(byte[] bytes) {
        if (bytes.length > MAX_SIZE) throw new MalformedException("record too long");
        LeReader r = new LeReader(bytes);
        int format = r.u8();
        if (format != FORMAT) throw new MalformedException("unknown record format " + format);
        NodeId id = NodeId.of(r.bytes(NodeId.SIZE));
        long version = r.i64();
        long createdAt = r.i64();
        Beacon beacon = Beacon.decode(r.bytes(Beacon.SIZE));
        byte[] publicKey = r.bytes(Protocol.PUBLIC_KEY_SIZE);
        int ctLen = r.u16();
        if (ctLen > Protocol.MAX_CIPHERTEXT) throw new MalformedException("ciphertext too long");
        byte[] ciphertext = r.bytes(ctLen);
        byte[] signature = r.bytes(Protocol.SIGNATURE_SIZE);
        r.expectEnd();
        return new NodeRecord(id, version, createdAt, beacon, publicKey, ciphertext, signature);
    }

    /** SPEC §7 validation: nodeId bound to the key, beacon belongs to the same node, signature valid. */
    public boolean isValid(SignatureVerifier verifier) {
        if (signature == null) return false;
        if (!nodeId.equals(NodeId.fromPublicKey(publicKey))) return false;
        if (!nodeId.equals(beacon.getNodeId())) return false;
        return verifier.verify(publicKey, signedBytes(), signature);
    }

    public NodeId getNodeId() {
        return nodeId;
    }

    public long getVersion() {
        return version;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public boolean isSos() {
        return createdAt != 0;
    }

    public Beacon getBeacon() {
        return beacon;
    }

    public byte[] getPublicKey() {
        return publicKey.clone();
    }

    public byte[] getCiphertext() {
        return ciphertext.clone();
    }

    public boolean getHasProfile() {
        return ciphertext.length > 0;
    }
}
