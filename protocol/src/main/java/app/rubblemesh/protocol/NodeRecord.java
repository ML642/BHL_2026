package app.rubblemesh.protocol;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Signed node record v2 (SPEC §7). Built unsigned by the owner, signed over {@link #signedBytes()},
 * then gossiped. Every receiver checks {@link #isValid(SignatureVerifier)} before storing it.
 */
public final class NodeRecord {
    public static final int FORMAT = 2;
    /** Bytes before the ciphertext. */
    public static final int HEADER_SIZE = 84;
    public static final int MAX_SIZE = HEADER_SIZE + Protocol.MAX_CIPHERTEXT
            + 1 + Neighbour.MAX_COUNT * Neighbour.SIZE + Protocol.SIGNATURE_SIZE;

    private final NodeId nodeId;
    private final long version;
    private final long createdAt;
    private final Beacon beacon;
    private final byte[] publicKey;
    private final byte[] ciphertext;
    private final List<Neighbour> neighbours;
    private final byte[] signature;
    private final byte[] rawSignedBytes;

    private NodeRecord(NodeId nodeId, long version, long createdAt, Beacon beacon, byte[] publicKey,
                       byte[] ciphertext, List<Neighbour> neighbours, byte[] signature, byte[] rawSignedBytes) {
        this.nodeId = nodeId;
        this.version = version;
        this.createdAt = createdAt;
        this.beacon = beacon;
        this.publicKey = publicKey;
        this.ciphertext = ciphertext;
        this.neighbours = neighbours;
        this.signature = signature;
        this.rawSignedBytes = rawSignedBytes;
    }

    /**
     * @param version   unix ms of the owner's last meaningful change
     * @param createdAt unix s of the SOS trigger, 0 for a relay
     * @param beacon    current beacon; its volatile fields are zeroed here
     */
    public static NodeRecord unsigned(long version, long createdAt, Beacon beacon, byte[] publicKey, byte[] ciphertext) {
        return unsigned(version, createdAt, beacon, publicKey, ciphertext, Collections.emptyList());
    }

    /** @param neighbours BLE neighbours this node hears, at most {@link Neighbour#MAX_COUNT}, strongest first */
    public static NodeRecord unsigned(long version, long createdAt, Beacon beacon, byte[] publicKey, byte[] ciphertext,
                                      List<Neighbour> neighbours) {
        if (publicKey.length != Protocol.PUBLIC_KEY_SIZE) throw new IllegalArgumentException("public key must be 32 bytes");
        if (ciphertext.length > Protocol.MAX_CIPHERTEXT) throw new IllegalArgumentException("ciphertext too long");
        if (neighbours.size() > Neighbour.MAX_COUNT) throw new IllegalArgumentException("too many neighbours");
        NodeId id = NodeId.fromPublicKey(publicKey);
        if (!id.equals(beacon.getNodeId())) throw new IllegalArgumentException("beacon nodeId does not match key");
        return new NodeRecord(id, version, createdAt, beacon.snapshot(), publicKey.clone(), ciphertext.clone(),
                Collections.unmodifiableList(new ArrayList<>(neighbours)), null, null);
    }

    public NodeRecord withSignature(byte[] signature) {
        if (signature.length != Protocol.SIGNATURE_SIZE) throw new IllegalArgumentException("signature must be 64 bytes");
        return new NodeRecord(nodeId, version, createdAt, beacon, publicKey, ciphertext, neighbours, signature.clone(), null);
    }

    /** Everything before the signature: what the node key signs. */
    public byte[] signedBytes() {
        LeWriter w = new LeWriter(HEADER_SIZE + ciphertext.length + 1 + neighbours.size() * Neighbour.SIZE)
                .u8(FORMAT)
                .bytes(nodeId.toBytes())
                .i64(version)
                .i64(createdAt)
                .bytes(beacon.encode(), Beacon.SIZE)
                .bytes(publicKey, Protocol.PUBLIC_KEY_SIZE)
                .u16(ciphertext.length)
                .bytes(ciphertext)
                .u8(neighbours.size());
        for (Neighbour n : neighbours) w.bytes(n.getNodeId().toBytes()).i8(n.getRssi());
        return w.toByteArray();
    }

    public byte[] encode() {
        if (signature == null) throw new IllegalStateException("record is not signed");
        byte[] head = rawSignedBytes != null ? rawSignedBytes : signedBytes();
        byte[] out = Arrays.copyOf(head, head.length + signature.length);
        System.arraycopy(signature, 0, out, head.length, signature.length);
        return out;
    }

    /** Structural parse only; call {@link #isValid(SignatureVerifier)} before trusting the content. */
    public static NodeRecord decode(byte[] bytes) {
        if (bytes == null) throw new MalformedException("null record");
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
        int count = r.u8();
        if (count > Neighbour.MAX_COUNT) throw new MalformedException("too many neighbours");
        List<Neighbour> neighbours = new ArrayList<>(count);
        for (int i = 0; i < count; i++) neighbours.add(new Neighbour(NodeId.of(r.bytes(NodeId.SIZE)), r.i8()));
        int signedLen = r.position();
        byte[] signature = r.bytes(Protocol.SIGNATURE_SIZE);
        r.expectEnd();
        return new NodeRecord(id, version, createdAt, beacon, publicKey, ciphertext,
                Collections.unmodifiableList(neighbours), signature, Arrays.copyOf(bytes, signedLen));
    }

    /** SPEC §7 validation: nodeId bound to the key, beacon belongs to the same node, signature valid. */
    public boolean isValid(SignatureVerifier verifier) {
        if (signature == null) return false;
        if (!nodeId.equals(NodeId.fromPublicKey(publicKey))) return false;
        if (!nodeId.equals(beacon.getNodeId())) return false;
        return verifier.verify(publicKey, rawSignedBytes != null ? rawSignedBytes : signedBytes(), signature);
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

    /** BLE neighbours the owner heard when it signed this record (read-only). */
    public List<Neighbour> getNeighbours() {
        return neighbours;
    }
}
