package app.rubblemesh.protocol;

/** Node mode with its wire value (SPEC §2). */
public enum Mode {
    IDLE(0),
    SOS(1),
    RELAY(2),
    BEACON_ONLY(3),
    RESCUER(4);

    private final int code;

    Mode(int code) {
        this.code = code;
    }

    public int getCode() {
        return code;
    }

    public static Mode fromCode(int code) {
        for (Mode m : values()) {
            if (m.code == code) return m;
        }
        throw new MalformedException("unknown mode " + code);
    }
}
