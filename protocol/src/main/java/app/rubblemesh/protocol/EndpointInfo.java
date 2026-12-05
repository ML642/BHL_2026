package app.rubblemesh.protocol;

/** Nearby endpointInfo, 10 bytes: {@code magic(2) ‖ version(1) ‖ nodeId(6) ‖ mode(1)} (SPEC §9.1). */
public final class EndpointInfo {
    public static final int SIZE = 10;

    public final NodeId nodeId;
    public final Mode mode;

    public EndpointInfo(NodeId nodeId, Mode mode) {
        this.nodeId = nodeId;
        this.mode = mode;
    }

    public byte[] encode() {
        return new LeWriter(SIZE)
                .u8(Protocol.MAGIC_0).u8(Protocol.MAGIC_1).u8(Protocol.VERSION)
                .bytes(nodeId.toBytes())
                .u8(mode.getCode())
                .toByteArray();
    }

    /** @return null for endpoints that are not ours (other size, magic or version). */
    public static EndpointInfo decodeOrNull(byte[] bytes) {
        if (bytes == null || bytes.length != SIZE) return null;
        if (bytes[0] != Protocol.MAGIC_0 || bytes[1] != Protocol.MAGIC_1 || bytes[2] != Protocol.VERSION) return null;
        try {
            LeReader r = new LeReader(bytes, 3, SIZE - 3);
            return new EndpointInfo(NodeId.of(r.bytes(NodeId.SIZE)), Mode.fromCode(r.u8()));
        } catch (MalformedException e) {
            return null;
        }
    }
}
