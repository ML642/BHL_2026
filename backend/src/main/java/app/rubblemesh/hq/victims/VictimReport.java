package app.rubblemesh.hq.victims;

import app.rubblemesh.hq.links.MeshLink;
import java.util.List;

/**
 * One victim as a rescuer phone reports it in {@code POST /api/sync} (SPEC §13.1).
 * Derived fields only: the profile itself never reaches HQ.
 */
public record VictimReport(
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
        Integer lastRssi) {

    /** {@code links} is the RSSI neighbour graph (SPEC §13.1); absent in uploads from older apps. */
    public record SyncRequest(String rescuerId, long sentAt, List<VictimReport> victims, List<MeshLink> links) {
    }
}
