package app.rubblemesh.protocol;

/**
 * Owner profile v1 (SPEC §6.1). Plaintext only inside the owner's encrypted store and the rescuer's memory:
 * never log it, never send it unencrypted.
 */
public final class ProfileV1 {
    public static final int VERSION = 1;
    public static final int LAT_UNKNOWN = Integer.MIN_VALUE;
    public static final int MAX_NAME = 48;
    public static final int MAX_NOTES = 160;
    public static final int MAX_CONTACT = 24;

    public static final int MED_INSULIN = 1;
    public static final int MED_CRITICAL_MEDICATION = 1 << 1;
    public static final int MED_PREGNANT = 1 << 2;
    public static final int MED_REDUCED_MOBILITY = 1 << 3;
    public static final int MED_HEARING_IMPAIRED = 1 << 4;

    private final int birthYear;
    private final int adults;
    private final int children;
    private final int medFlags;
    private final int homeFloor;
    private final int homeLatE6;
    private final int homeLonE6;
    private final String displayName;
    private final String medicalNotes;
    private final String emergencyContact;

    private ProfileV1(Builder b) {
        this.birthYear = b.birthYear;
        this.adults = b.adults;
        this.children = b.children;
        this.medFlags = b.medFlags;
        this.homeFloor = b.homeFloor;
        this.homeLatE6 = b.homeLatE6;
        this.homeLonE6 = b.homeLonE6;
        this.displayName = b.displayName;
        this.medicalNotes = b.medicalNotes;
        this.emergencyContact = b.emergencyContact;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        return new Builder()
                .birthYear(birthYear).adults(adults).children(children).medFlags(medFlags)
                .homeFloor(homeFloor).home(homeLatE6, homeLonE6)
                .displayName(displayName).medicalNotes(medicalNotes).emergencyContact(emergencyContact);
    }

    public byte[] encode() {
        return new LeWriter(64 + MAX_NAME + MAX_NOTES + MAX_CONTACT)
                .u8(VERSION)
                .u16(birthYear)
                .u8(adults)
                .u8(children)
                .u16(medFlags)
                .i8(homeFloor)
                .i32(homeLatE6)
                .i32(homeLonE6)
                .str(displayName, MAX_NAME)
                .str(medicalNotes, MAX_NOTES)
                .str(emergencyContact, MAX_CONTACT)
                .toByteArray();
    }

    public static ProfileV1 decode(byte[] bytes) {
        if (bytes == null) throw new MalformedException("null profile");
        LeReader r = new LeReader(bytes);
        int version = r.u8();
        if (version != VERSION) throw new MalformedException("unsupported profile version " + version);
        Builder b = new Builder()
                .birthYear(r.u16())
                .adults(r.u8())
                .children(r.u8())
                .medFlags(r.u16())
                .homeFloor(r.i8());
        int lat = r.i32();
        int lon = r.i32();
        b.home(lat, lon)
                .displayName(r.str(MAX_NAME))
                .medicalNotes(r.str(MAX_NOTES))
                .emergencyContact(r.str(MAX_CONTACT));
        r.expectEnd();
        return b.build();
    }

    public boolean hasFlag(int flag) {
        return (medFlags & flag) != 0;
    }

    public boolean hasHome() {
        return homeLatE6 != LAT_UNKNOWN;
    }

    public int getBirthYear() {
        return birthYear;
    }

    public int getAdults() {
        return adults;
    }

    public int getChildren() {
        return children;
    }

    public int getMedFlags() {
        return medFlags;
    }

    public int getHomeFloor() {
        return homeFloor;
    }

    public int getHomeLatE6() {
        return homeLatE6;
    }

    public int getHomeLonE6() {
        return homeLonE6;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getMedicalNotes() {
        return medicalNotes;
    }

    public String getEmergencyContact() {
        return emergencyContact;
    }

    /** Never put profile fields in logs: this deliberately prints nothing personal. */
    @Override
    public String toString() {
        return "ProfileV1(redacted)";
    }

    public static final class Builder {
        private int birthYear;
        private int adults;
        private int children;
        private int medFlags;
        private int homeFloor = Beacon.FLOOR_UNKNOWN;
        private int homeLatE6 = LAT_UNKNOWN;
        private int homeLonE6;
        private String displayName = "";
        private String medicalNotes = "";
        private String emergencyContact = "";

        public Builder birthYear(int year) {
            this.birthYear = check(year, 0, 0xFFFF, "birthYear");
            return this;
        }

        public Builder adults(int n) {
            this.adults = check(n, 0, 0xFF, "adults");
            return this;
        }

        public Builder children(int n) {
            this.children = check(n, 0, 0xFF, "children");
            return this;
        }

        public Builder medFlags(int flags) {
            this.medFlags = check(flags, 0, 0xFFFF, "medFlags");
            return this;
        }

        public Builder homeFloor(int floor) {
            this.homeFloor = check(floor, Byte.MIN_VALUE, Byte.MAX_VALUE, "homeFloor");
            return this;
        }

        /** Microdegrees; pass {@link #LAT_UNKNOWN} as latitude when there is no home position. */
        public Builder home(int latE6, int lonE6) {
            this.homeLatE6 = latE6;
            this.homeLonE6 = lonE6;
            return this;
        }

        public Builder displayName(String s) {
            this.displayName = truncate(s, MAX_NAME);
            return this;
        }

        public Builder medicalNotes(String s) {
            this.medicalNotes = truncate(s, MAX_NOTES);
            return this;
        }

        public Builder emergencyContact(String s) {
            this.emergencyContact = truncate(s, MAX_CONTACT);
            return this;
        }

        public ProfileV1 build() {
            return new ProfileV1(this);
        }

        private static int check(int v, int min, int max, String name) {
            if (v < min || v > max) throw new IllegalArgumentException(name + " out of range: " + v);
            return v;
        }

        /** Cuts to at most {@code maxBytes} of UTF-8 without splitting a character. */
        static String truncate(String s, int maxBytes) {
            if (s == null) return "";
            String out = s;
            while (out.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > maxBytes) {
                out = out.substring(0, out.offsetByCodePoints(out.length(), -1));
            }
            return out;
        }
    }
}
