package app.rubblemesh.hq.victims;

import app.rubblemesh.hq.Freshness;
import app.rubblemesh.hq.stream.SseHub;
import app.rubblemesh.protocol.Mode;
import app.rubblemesh.protocol.Priority;
import app.rubblemesh.protocol.Tag;
import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** Victim registry rules: idempotent upserts, forward-only status, priority from the shared protocol code. */
@Service
public class VictimService {
    private static final Pattern NODE_ID = Pattern.compile("[0-9a-f]{12}");

    private final VictimRepository repository;
    private final SseHub hub;
    private final Clock clock;

    public VictimService(VictimRepository repository, SseHub hub, Clock clock) {
        this.repository = repository;
        this.hub = hub;
        this.clock = clock;
    }

    /**
     * @return node ids of the reports accepted (well-formed), whether or not they changed anything: HQ holds the
     *     data of each, so a rescuer phone may mark them downloaded (SPEC §13.1).
     */
    public List<String> sync(List<VictimReport> reports) {
        java.util.List<String> accepted = new java.util.ArrayList<>();
        java.util.List<VictimView> published = new java.util.ArrayList<>();
        synchronized (this) {
            for (VictimReport raw : reports) {
                long now = now();
                VictimReport report = sanitize(raw, now);
                if (report == null) continue;
                accepted.add(report.nodeId());
                Optional<Victim> existing = repository.find(report.nodeId());
                // createdAt = 0: the node left SOS (cancelled or rescued). It updates a known victim, never adds one.
                if (existing.isEmpty() && report.createdAt() == 0) continue;
                Victim next = existing.map(v -> v.merge(report, now)).orElseGet(() -> Victim.detected(report, now));
                if (existing.isPresent() && next == existing.get()) continue;
                repository.save(next);
                published.add(view(next));
            }
        }
        published.forEach(hub::publishVictim);
        return accepted;
    }

    public StatusChange changeStatus(String nodeId, Status next) {
        VictimView published = null;
        synchronized (this) {
            Optional<Victim> existing = repository.find(nodeId);
            if (existing.isEmpty()) return StatusChange.NOT_FOUND;
            Victim victim = existing.get();
            if (!victim.status().canMoveTo(next)) return StatusChange.BACKWARDS;
            if (victim.status() != next) {
                Victim updated = victim.withStatus(next, now());
                repository.save(updated);
                published = view(updated);
            }
        }
        if (published != null) hub.publishVictim(published);
        return StatusChange.OK;
    }

    public List<VictimView> list() {
        return repository.findAll().stream()
                .map(this::view)
                .sorted(Comparator.comparing((VictimView v) -> v.createdAt() == 0)
                        .thenComparingInt(v -> -v.priority())
                        .thenComparingLong(VictimView::createdAt))
                .toList();
    }

    public Optional<VictimView> get(String nodeId) {
        return repository.find(nodeId).map(this::view);
    }

    private VictimView view(Victim v) {
        int priority = v.createdAt() == 0 ? 0 : Priority.score(v.basePriority(), v.createdAt(), now(), v.battery());
        return VictimView.of(v, priority);
    }

    private long now() {
        return clock.instant().getEpochSecond();
    }

    /**
     * Drops malformed reports and reports stamped in the future (they would freeze the row, {@link Freshness});
     * keeps only known tags and modes so the dashboard never renders arbitrary input.
     */
    private static VictimReport sanitize(VictimReport r, long now) {
        if (r == null || r.nodeId() == null || !NODE_ID.matcher(r.nodeId()).matches()) return null;
        if (!Freshness.notInFuture(r.recordVersion() / 1000, now) || !Freshness.notInFuture(r.createdAt(), now)
                || !Freshness.notInFuture(r.observedAt(), now)) {
            return null;
        }
        String mode = isKnownMode(r.mode()) ? r.mode() : Mode.SOS.name();
        List<String> tags = r.tags() == null ? List.of()
                : r.tags().stream().filter(VictimService::isKnownTag).distinct().toList();
        boolean located = isLatitude(r.lat()) && isLongitude(r.lon());
        return new VictimReport(r.nodeId(), r.recordVersion(), r.createdAt(), located ? r.lat() : null,
                located ? r.lon() : null, located ? r.accuracyM() : null, r.floor(), r.dhDm(),
                Math.max(0, Math.min(100, r.battery())), mode, tags,
                Math.max(0, Math.min(Priority.MAX_BASE, r.basePriority())), r.observedAt(), r.lastRssi(), null);
    }

    private static boolean isLatitude(Double lat) {
        return lat != null && lat >= -90 && lat <= 90;
    }

    private static boolean isLongitude(Double lon) {
        return lon != null && lon >= -180 && lon <= 180;
    }

    private static boolean isKnownMode(String mode) {
        for (Mode m : Mode.values()) if (m.name().equals(mode)) return true;
        return false;
    }

    private static boolean isKnownTag(String tag) {
        for (Tag t : Tag.values()) if (t.name().equals(tag)) return true;
        return false;
    }

    public enum StatusChange { OK, NOT_FOUND, BACKWARDS }
}
