package app.rubblemesh.protocol;

import java.util.Arrays;

/**
 * Rescuer command v1, 102 bytes (SPEC §8). Signed by the shared rescue command key and bound to one SOS session
 * of the target through {@code targetCreatedAt}.
 */
public final class Command {
    public static final int FORMAT = 1;
    public static final int SIGNED_SIZE = 38;
    public static final int SIZE = SIGNED_SIZE + Protocol.SIGNATURE_SIZE;

    public enum Kind {
        DOWNLOADED(1),
        RING(2),
        RING_STOP(3);

        private final int code;

        Kind(int code) {
            this.code = code;
        }

        public int getCode() {
            return code;
        }

        static Kind fromCode(int code) {
            for (Kind k : values()) {
                if (k.code == code) return k;
            }
            throw new MalformedException("unknown command kind " + code);
        }
    }

    private final CommandId id;
    private final Kind kind;
    private final NodeId target;
    private final long targetCreatedAt;
    private final long issuedAt;
    private final NodeId rescuerId;
    private final byte[] signature;

    private Command(CommandId id, Kind kind, NodeId target, long targetCreatedAt, long issuedAt, NodeId rescuerId,
                    byte[] signature) {
        this.id = id;
        this.kind = kind;
        this.target = target;
        this.targetCreatedAt = targetCreatedAt;
        this.issuedAt = issuedAt;
        this.rescuerId = rescuerId;
        this.signature = signature;
    }

    public static Command unsigned(CommandId id, Kind kind, NodeId target, long targetCreatedAt, long issuedAt,
                                   NodeId rescuerId) {
        return new Command(id, kind, target, targetCreatedAt, issuedAt, rescuerId, null);
    }

    public Command withSignature(byte[] signature) {
        if (signature.length != Protocol.SIGNATURE_SIZE) throw new IllegalArgumentException("signature must be 64 bytes");
        return new Command(id, kind, target, targetCreatedAt, issuedAt, rescuerId, signature.clone());
    }

    /** Bytes {@code [0, 38)}: what the rescue command key signs. */
    public byte[] signedBytes() {
        return new LeWriter(SIGNED_SIZE)
                .u8(FORMAT)
                .bytes(id.toBytes())
                .u8(kind.getCode())
                .bytes(target.toBytes())
                .i64(targetCreatedAt)
                .i64(issuedAt)
                .bytes(rescuerId.toBytes())
                .toByteArray();
    }

    public byte[] encode() {
        if (signature == null) throw new IllegalStateException("command is not signed");
        byte[] out = Arrays.copyOf(signedBytes(), SIZE);
        System.arraycopy(signature, 0, out, SIGNED_SIZE, signature.length);
        return out;
    }

    public static Command decode(byte[] bytes) {
        if (bytes == null || bytes.length != SIZE) throw new MalformedException("command must be " + SIZE + " bytes");
        LeReader r = new LeReader(bytes);
        int format = r.u8();
        if (format != FORMAT) throw new MalformedException("unknown command format " + format);
        CommandId id = CommandId.of(r.bytes(CommandId.SIZE));
        Kind kind = Kind.fromCode(r.u8());
        NodeId target = NodeId.of(r.bytes(NodeId.SIZE));
        long targetCreatedAt = r.i64();
        long issuedAt = r.i64();
        NodeId rescuerId = NodeId.of(r.bytes(NodeId.SIZE));
        byte[] signature = r.bytes(Protocol.SIGNATURE_SIZE);
        r.expectEnd();
        return new Command(id, kind, target, targetCreatedAt, issuedAt, rescuerId, signature);
    }

    public boolean isValid(SignatureVerifier verifier, byte[] commandPublicKey) {
        return signature != null && verifier.verify(commandPublicKey, signedBytes(), signature);
    }

    /** True when this command is addressed to {@code node} in its SOS session started at {@code createdAt}. */
    public boolean targets(NodeId node, long createdAt) {
        return target.equals(node) && targetCreatedAt == createdAt;
    }

    public CommandId getId() {
        return id;
    }

    public Kind getKind() {
        return kind;
    }

    public NodeId getTarget() {
        return target;
    }

    public long getTargetCreatedAt() {
        return targetCreatedAt;
    }

    public long getIssuedAt() {
        return issuedAt;
    }

    public NodeId getRescuerId() {
        return rescuerId;
    }
}
