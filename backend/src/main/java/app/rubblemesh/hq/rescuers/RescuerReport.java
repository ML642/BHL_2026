package app.rubblemesh.hq.rescuers;

/**
 * The rescuer phone's own GPS fix in {@code POST /api/sync} (SPEC §13.1 {@code rescuer}). Optional: absent when the
 * phone has no fix. A rescuer's position is not a profile: it is the rescue team's own location.
 */
public record RescuerReport(Double lat, Double lon, Integer accuracyM) {
}
