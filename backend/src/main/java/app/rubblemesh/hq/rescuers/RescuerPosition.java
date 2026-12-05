package app.rubblemesh.hq.rescuers;

/** Last known position of one rescuer phone, as the dashboard draws it (SPEC §13.6). {@code updatedAt} in unix s. */
public record RescuerPosition(String rescuerId, double lat, double lon, Integer accuracyM, long updatedAt) {
}
