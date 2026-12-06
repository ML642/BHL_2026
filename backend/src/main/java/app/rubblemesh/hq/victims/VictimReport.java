package app.rubblemesh.hq.victims;

import app.rubblemesh.hq.links.MeshLink;
import app.rubblemesh.hq.rescuers.RescuerReport;
import java.util.List;

/**
 * One victim as a rescuer phone reports it in {@code POST /api/sync} (SPEC §13.1).
 * Derived fields, plus {@code profileCt}: the record's HPKE profile ciphertext (base64, may be null), which HQ stores
 * but cannot open (SPEC §13.1).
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
        Integer lastRssi,
        String profileCt) {

    /**
     * {@code links} is the RSSI neighbour graph and {@code rescuer} the rescuer phone's own fix (SPEC §13.1);
     * both are absent in uploads from older apps.
     */
    public record SyncRequest(String rescuerId, long sentAt, List<VictimReport> victims, List<MeshLink> links,
            RescuerReport rescuer) {
    }
}
