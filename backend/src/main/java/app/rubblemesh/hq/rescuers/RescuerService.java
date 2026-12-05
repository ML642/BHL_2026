package app.rubblemesh.hq.rescuers;

import app.rubblemesh.hq.stream.SseHub;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** Rescuer positions for the dashboard map: one row per rescuer phone, the newest upload ({@code sentAt}) wins. */
@Service
public class RescuerService {
    private static final Pattern NODE_ID = Pattern.compile("[0-9a-f]{12}");

    private final RescuerRepository repository;
    private final SseHub hub;

    public RescuerService(RescuerRepository repository, SseHub hub) {
        this.repository = repository;
        this.hub = hub;
    }

    /** @return true when the report was well-formed, whether or not it changed anything. */
    public boolean report(String rescuerId, long sentAt, RescuerReport report) {
        RescuerPosition next = sanitize(rescuerId, sentAt, report);
        if (next == null) return false;
        boolean changed = false;
        synchronized (this) {
            Optional<RescuerPosition> existing = repository.find(rescuerId);
            if (existing.isEmpty() || existing.get().updatedAt() < next.updatedAt()) {
                repository.save(next);
                changed = true;
            }
        }
        if (changed) hub.publishRescuer(next);
        return true;
    }

    public List<RescuerPosition> list() {
        return repository.findAll();
    }

    /** Drops malformed ids and impossible coordinates; a negative accuracy becomes unknown. */
    private static RescuerPosition sanitize(String rescuerId, long sentAt, RescuerReport r) {
        if (r == null || rescuerId == null || !NODE_ID.matcher(rescuerId).matches()) return null;
        if (r.lat() == null || r.lon() == null || !(Math.abs(r.lat()) <= 90) || !(Math.abs(r.lon()) <= 180)) return null;
        Integer accuracy = r.accuracyM() == null || r.accuracyM() < 0 ? null : Math.min(r.accuracyM(), 65_535);
        return new RescuerPosition(rescuerId, r.lat(), r.lon(), accuracy, sentAt);
    }
}
