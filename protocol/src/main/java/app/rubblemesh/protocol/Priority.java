package app.rubblemesh.protocol;

/**
 * Transparent triage score (SPEC §11). The same code runs on the rescuer phone and on HQ.
 * Higher first; ties broken by the older trigger.
 */
public final class Priority {
    public static final int ELDERLY_AGE = 70;
    public static final int MAX_HOURS = 72;
    public static final int LOW_BATTERY = 20;
    /** Highest possible {@link #base}: every rule matched. */
    public static final int MAX_BASE = 10;

    private Priority() {
    }

    /** Profile-only part of the score; HQ receives this number instead of the profile. */
    public static int base(ProfileV1 p, int currentYear) {
        int score = 0;
        if (p.getChildren() > 0) score += 3;
        if (isElderly(p, currentYear)) score += 2;
        if (p.hasFlag(ProfileV1.MED_INSULIN) || p.hasFlag(ProfileV1.MED_CRITICAL_MEDICATION)) score += 3;
        if (p.hasFlag(ProfileV1.MED_PREGNANT)) score += 2;
        return score;
    }

    /** Adds one point per hour since the trigger (capped at 72) and 2 points for a low battery. */
    public static int score(int base, long createdAtSeconds, long nowSeconds, int battery) {
        if (createdAtSeconds == 0) return 0;
        long elapsed = (createdAtSeconds < 0 && nowSeconds > Long.MAX_VALUE + createdAtSeconds)
                ? Long.MAX_VALUE : nowSeconds - createdAtSeconds;
        long hours = Math.max(0, elapsed / 3600);
        int score = base + (int) Math.min(MAX_HOURS, hours);
        if (battery < LOW_BATTERY) score += 2;
        return score;
    }

    /** Sort order: score descending, then createdAt ascending. */
    public static int compare(int scoreA, long createdAtA, int scoreB, long createdAtB) {
        if (scoreA != scoreB) return Integer.compare(scoreB, scoreA);
        return Long.compare(createdAtA, createdAtB);
    }

    static boolean isElderly(ProfileV1 p, int currentYear) {
        return p.getBirthYear() != 0 && currentYear - p.getBirthYear() >= ELDERLY_AGE;
    }
}
