package app.rubblemesh.hq.victims;

/** Rescue status on HQ. Only forward transitions are allowed (SPEC §13.3). */
public enum Status {
    DETECTED,
    TEAM_ASSIGNED,
    EXTRACTED;

    public boolean canMoveTo(Status next) {
        return next.ordinal() >= ordinal();
    }
}
