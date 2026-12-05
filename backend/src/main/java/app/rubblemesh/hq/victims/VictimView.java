package app.rubblemesh.hq.victims;

import java.util.List;

/** JSON shape of {@code GET /api/victims} items and SSE {@code victim} events (SPEC §13.2). */
public record VictimView(
        String nodeId,
        long recordVersion,
        long createdAt,
        Double lat,
        Double lon,
        Integer accuracyM,
        Integer floor,
        Integer dhDm,
        int battery,
        String mode,
        List<String> tags,
        int basePriority,
        long observedAt,
        Integer lastRssi,
        Status status,
        int priority,
        long updatedAt) {

    static VictimView of(Victim v, int priority) {
        return new VictimView(v.nodeId(), v.recordVersion(), v.createdAt(), v.lat(), v.lon(), v.accuracyM(), v.floor(),
                v.dhDm(), v.battery(), v.mode(), v.tags(), v.basePriority(), v.observedAt(), v.lastRssi(), v.status(),
                priority, v.updatedAt());
    }
}
