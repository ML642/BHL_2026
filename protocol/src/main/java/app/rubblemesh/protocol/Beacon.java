package app.rubblemesh.protocol;

/**
 * BLE beacon payload v2, 27 bytes, carried as manufacturer data under {@link Protocol#COMPANY_ID} (SPEC §4.2).
 * Immutable; use {@link #builder(NodeId, Mode)} or {@link #toBuilder()} to make one.
 */
public final class Beacon {
    public static final int SIZE = 27;
    public static final int FLOOR_UNKNOWN = -128;
    public static final int DEFAULT_TX_POWER_1M = -59;
    public static final int MINUTES_MAX = 0xFFFF;

    private static final int FLAG_POSITION_VALID = 1;
    private static final int FLAG_HAS_PROFILE = 1 << 1;
    private static final int FLAG_AUTO_RELAY = 1 << 2;
    /** Offset of the mode byte in the payload: after magic(2), version(1) and nodeId(6). */
    private static final int MODE_OFFSET = 3 + NodeId.SIZE;

    private final NodeId nodeId;
    private final Mode mode;
    private final int battery;
    private final int txPower1m;
    private final int dx;
    private final int dy;
    private final int floor;
    private final int dh;
    private final int accuracy;
    private final int minutesSinceTrigger;
    private final byte[] dataHash;
    private final boolean positionValid;
    private final boolean hasProfile;
    private final boolean autoRelay;

    private Beacon(Builder b) {
        this.nodeId = b.nodeId;
        this.mode = b.mode;
        this.battery = b.battery;
        this.txPower1m = b.txPower1m;
        this.dx = b.dx;
        this.dy = b.dy;
        this.floor = b.floor;
        this.dh = b.dh;
        this.accuracy = b.accuracy;
        this.minutesSinceTrigger = b.minutesSinceTrigger;
        this.dataHash = b.dataHash.clone();
        this.positionValid = b.positionValid;
        this.hasProfile = b.hasProfile;
        this.autoRelay = b.autoRelay;
    }

    public static Builder builder(NodeId nodeId, Mode mode) {
        return new Builder(nodeId, mode);
    }

    public Builder toBuilder() {
        return new Builder(nodeId, mode)
                .battery(battery).txPower1m(txPower1m)
                .position(dx, dy, accuracy, positionValid)
                .floor(floor).dh(dh)
                .minutesSinceTrigger(minutesSinceTrigger)
                .dataHash(dataHash).hasProfile(hasProfile).autoRelay(autoRelay);
    }

    /** Copy with {@code dataHash} and {@code minutesSinceTrigger} zeroed, as stored inside a NodeRecord (SPEC §7). */
    public Beacon snapshot() {
        return toBuilder().minutesSinceTrigger(0).dataHash(new byte[Protocol.DATA_HASH_SIZE]).build();
    }

    /** Saturating conversion for {@code minutesSinceTrigger}; 0 when never triggered. */
    public static int minutesSince(long createdAtSeconds, long nowSeconds) {
        if (createdAtSeconds == 0) return 0;
        long elapsed = (createdAtSeconds < 0 && nowSeconds > Long.MAX_VALUE + createdAtSeconds)
                ? Long.MAX_VALUE : nowSeconds - createdAtSeconds;
        long minutes = Math.max(0, elapsed / 60);
        return (int) Math.min(MINUTES_MAX, minutes);
    }

    public byte[] encode() {
        return new LeWriter(SIZE)
                .u8(Protocol.MAGIC_0 & 0xFF).u8(Protocol.MAGIC_1 & 0xFF).u8(Protocol.VERSION)
                .bytes(nodeId.toBytes())
                .u8(mode.getCode())
                .u8(battery)
                .i8(txPower1m)
                .i16(dx).i16(dy)
                .i8(floor)
                .i16(dh)
                .u8(accuracy)
                .u16(minutesSinceTrigger)
                .bytes(dataHash, Protocol.DATA_HASH_SIZE)
                .u8((positionValid ? FLAG_POSITION_VALID : 0) | (hasProfile ? FLAG_HAS_PROFILE : 0)
                        | (autoRelay ? FLAG_AUTO_RELAY : 0))
                .toByteArray();
    }

    public static Beacon decode(byte[] bytes) {
        if (bytes == null || bytes.length != SIZE) throw new MalformedException("beacon must be " + SIZE + " bytes");
        LeReader r = new LeReader(bytes);
        if ((byte) r.u8() != Protocol.MAGIC_0 || (byte) r.u8() != Protocol.MAGIC_1) {
            throw new MalformedException("bad magic");
        }
        int version = r.u8();
        if (version != Protocol.VERSION) throw new MalformedException("unsupported beacon version " + version);
        Builder b = new Builder(NodeId.of(r.bytes(NodeId.SIZE)), Mode.fromCode(r.u8()));
        b.battery(Math.min(100, r.u8()));
        b.txPower1m(r.i8());
        int dx = r.i16();
        int dy = r.i16();
        b.floor(r.i8());
        b.dh(r.i16());
        int accuracy = r.u8();
        b.minutesSinceTrigger(r.u16());
        b.dataHash(r.bytes(Protocol.DATA_HASH_SIZE));
        int flags = r.u8();
        b.position(dx, dy, accuracy, (flags & FLAG_POSITION_VALID) != 0);
        b.hasProfile((flags & FLAG_HAS_PROFILE) != 0);
        b.autoRelay((flags & FLAG_AUTO_RELAY) != 0);
        r.expectEnd();
        return b.build();
    }

    /** Manufacturer-data prefix for the scan filter: magic + version (SPEC §4.3). */
    public static byte[] filterPrefix() {
        return new byte[] {Protocol.MAGIC_0, Protocol.MAGIC_1, (byte) Protocol.VERSION};
    }

    /**
     * Manufacturer-data prefix that matches any node in {@code mode} (SPEC §15.4 auto-relay): magic + version,
     * nodeId bytes left for {@link #modeFilterMask()} to ignore, then the mode byte.
     */
    public static byte[] modeFilterPrefix(Mode mode) {
        byte[] out = new byte[MODE_OFFSET + 1];
        System.arraycopy(filterPrefix(), 0, out, 0, 3);
        out[MODE_OFFSET] = (byte) mode.getCode();
        return out;
    }

    /** Mask for {@link #modeFilterPrefix(Mode)}: magic, version and mode must match; nodeId is ignored. */
    public static byte[] modeFilterMask() {
        byte[] mask = new byte[MODE_OFFSET + 1];
        mask[0] = mask[1] = mask[2] = mask[MODE_OFFSET] = (byte) 0xFF;
        return mask;
    }

    /** Manufacturer-data prefix for the finder: magic + version + target nodeId. */
    public static byte[] filterPrefix(NodeId target) {
        byte[] prefix = filterPrefix();
        byte[] id = target.toBytes();
        byte[] out = new byte[prefix.length + id.length];
        System.arraycopy(prefix, 0, out, 0, prefix.length);
        System.arraycopy(id, 0, out, prefix.length, id.length);
        return out;
    }

    public NodeId getNodeId() {
        return nodeId;
    }

    public Mode getMode() {
        return mode;
    }

    public int getBattery() {
        return battery;
    }

    public int getTxPower1m() {
        return txPower1m;
    }

    public int getDx() {
        return dx;
    }

    public int getDy() {
        return dy;
    }

    public int getFloor() {
        return floor;
    }

    public int getDh() {
        return dh;
    }

    public int getAccuracy() {
        return accuracy;
    }

    public int getMinutesSinceTrigger() {
        return minutesSinceTrigger;
    }

    public byte[] getDataHash() {
        return dataHash.clone();
    }

    public boolean isPositionValid() {
        return positionValid;
    }

    public boolean getHasProfile() {
        return hasProfile;
    }

    /** True for a relay that switched itself on after hearing an SOS: its owner may be unconscious (SPEC §15.4). */
    public boolean isAutoRelay() {
        return autoRelay;
    }

    /** Fluent builder; every setter validates its range so {@link #encode()} cannot fail later. */
    public static final class Builder {
        private final NodeId nodeId;
        private final Mode mode;
        private int battery = 100;
        private int txPower1m = DEFAULT_TX_POWER_1M;
        private int dx;
        private int dy;
        private int floor = FLOOR_UNKNOWN;
        private int dh;
        private int accuracy;
        private int minutesSinceTrigger;
        private byte[] dataHash = new byte[Protocol.DATA_HASH_SIZE];
        private boolean positionValid;
        private boolean hasProfile;
        private boolean autoRelay;

        private Builder(NodeId nodeId, Mode mode) {
            if (nodeId == null || mode == null) throw new IllegalArgumentException("nodeId and mode are required");
            this.nodeId = nodeId;
            this.mode = mode;
        }

        public Builder battery(int percent) {
            this.battery = check(percent, 0, 100, "battery");
            return this;
        }

        public Builder txPower1m(int dbm) {
            this.txPower1m = check(dbm, Byte.MIN_VALUE, Byte.MAX_VALUE, "txPower1m");
            return this;
        }

        /** {@code accuracy} in metres, capped at 255; 0 means "home address". */
        public Builder position(int dx, int dy, int accuracy, boolean valid) {
            this.dx = check(dx, Short.MIN_VALUE, Short.MAX_VALUE, "dx");
            this.dy = check(dy, Short.MIN_VALUE, Short.MAX_VALUE, "dy");
            this.accuracy = Math.max(0, Math.min(255, accuracy));
            this.positionValid = valid;
            return this;
        }

        public Builder floor(int floor) {
            this.floor = check(floor, Byte.MIN_VALUE, Byte.MAX_VALUE, "floor");
            return this;
        }

        public Builder dh(int decimetres) {
            this.dh = check(decimetres, Short.MIN_VALUE, Short.MAX_VALUE, "dh");
            return this;
        }

        public Builder minutesSinceTrigger(int minutes) {
            this.minutesSinceTrigger = Math.max(0, Math.min(MINUTES_MAX, minutes));
            return this;
        }

        public Builder dataHash(byte[] hash) {
            if (hash.length != Protocol.DATA_HASH_SIZE) throw new IllegalArgumentException("dataHash must be 4 bytes");
            this.dataHash = hash.clone();
            return this;
        }

        public Builder hasProfile(boolean hasProfile) {
            this.hasProfile = hasProfile;
            return this;
        }

        public Builder autoRelay(boolean autoRelay) {
            this.autoRelay = autoRelay;
            return this;
        }

        public Beacon build() {
            return new Beacon(this);
        }

        private static int check(int v, int min, int max, String name) {
            if (v < min || v > max) throw new IllegalArgumentException(name + " out of range: " + v);
            return v;
        }
    }
}
