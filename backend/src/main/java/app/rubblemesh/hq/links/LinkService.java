package app.rubblemesh.hq.links;

import app.rubblemesh.hq.Freshness;
import app.rubblemesh.hq.stream.SseHub;
import app.rubblemesh.protocol.Mode;
import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** Neighbour-graph registry: idempotent upserts keyed by (from, to), newest {@code observedAt} wins. */
@Service
public class LinkService {
    private static final Pattern NODE_ID = Pattern.compile("[0-9a-f]{12}");

    private final LinkRepository repository;
    private final SseHub hub;
    private final Clock clock;

    public LinkService(LinkRepository repository, SseHub hub, Clock clock) {
        this.repository = repository;
        this.hub = hub;
        this.clock = clock;
    }

    /** @return the number of well-formed links, whether or not they changed anything. */
    public int sync(List<MeshLink> links) {
        if (links == null) return 0;
        int accepted = 0;
        long now = clock.instant().getEpochSecond();
        java.util.List<MeshLink> published = new java.util.ArrayList<>();
        synchronized (this) {
            for (MeshLink raw : links) {
                MeshLink link = sanitize(raw, now);
                if (link == null) continue;
                accepted++;
                Optional<MeshLink> existing = repository.find(link.from(), link.to());
                if (existing.isPresent() && existing.get().observedAt() >= link.observedAt()) continue;
                repository.save(link);
                published.add(link);
            }
        }
        published.forEach(hub::publishLink);
        return accepted;
    }

    public List<MeshLink> list() {
        return repository.findAll().stream()
                .sorted(Comparator.comparing(MeshLink::from).thenComparing(MeshLink::to))
                .toList();
    }

    /** Drops malformed, future-stamped ({@link Freshness}) and self-loop links; clamps RSSI to the i8 range. */
    private static MeshLink sanitize(MeshLink l, long now) {
        if (l == null || !isNodeId(l.from()) || !isNodeId(l.to()) || l.from().equals(l.to())) return null;
        if (!Freshness.notInFuture(l.observedAt(), now)) return null;
        String mode = isKnownMode(l.fromMode()) ? l.fromMode() : Mode.RELAY.name();
        return new MeshLink(l.from(), l.to(), Math.max(-128, Math.min(127, l.rssi())), l.observedAt(), mode);
    }

    private static boolean isNodeId(String id) {
        return id != null && NODE_ID.matcher(id).matches();
    }

    private static boolean isKnownMode(String mode) {
        for (Mode m : Mode.values()) if (m.name().equals(mode)) return true;
        return false;
    }
}
