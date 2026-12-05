package app.rubblemesh.hq;

/**
 * Upserts keep the newest version or time, so one report stamped far in the future would freeze a row forever
 * (SPEC §13.1). Reports more than a day ahead of the HQ clock are dropped; a day covers badly set phone clocks.
 */
public final class Freshness {
    public static final long MAX_CLOCK_SKEW_S = 24 * 3600;

    private Freshness() {
    }

    /** @return true when {@code epochSeconds} is acceptable at HQ time {@code nowSeconds}. */
    public static boolean notInFuture(long epochSeconds, long nowSeconds) {
        return epochSeconds <= nowSeconds + MAX_CLOCK_SKEW_S;
    }
}
