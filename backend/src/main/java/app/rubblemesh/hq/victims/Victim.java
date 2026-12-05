package app.rubblemesh.hq.victims;

import java.util.List;

/** A victim as HQ stores it: the latest report merged by the rules of SPEC §13.1, plus the HQ status. */
public record Victim(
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
        long updatedAt) {

    static Victim detected(VictimReport r, long now) {
        return new Victim(r.nodeId(), r.recordVersion(), r.createdAt(), r.lat(), r.lon(), r.accuracyM(), r.floor(),
                r.dhDm(), r.battery(), r.mode(), r.tags(), r.basePriority(), r.observedAt(), r.lastRssi(),
                Status.DETECTED, now);
    }

    /**
     * Applies a report: record fields only from a higher {@code recordVersion}, observation fields only from a newer
     * {@code observedAt}. Battery and mode follow whichever of the two is newer. The status is kept, except that a
     * new SOS session (another non-zero {@code createdAt}) starts again at {@code DETECTED}. A position missing from
     * the stored record is filled from a newer observation of the same record version.
     * Returns {@code this} when nothing changed, so repeated or out-of-order uploads are harmless.
     */
    Victim merge(VictimReport r, long now) {
        boolean newerRecord = r.recordVersion() > recordVersion;
        boolean newerObservation = r.observedAt() > observedAt;
        if (!newerRecord && !newerObservation) return this;

        boolean newSession = newerRecord && r.createdAt() != 0 && r.createdAt() != createdAt;
        // The rescuer decodes the position against its own GPS fix (SPEC §5.2): an upload made before that fix has
        // none. A later observation of the same record fills it in, which matters most for BEACON_ONLY victims,
        // whose record may not change again for a long time.
        boolean fillPosition = !newerRecord && newerObservation && r.recordVersion() == recordVersion
                && lat == null && r.lat() != null && r.lon() != null;
        long nextRecordVersion = newerRecord ? r.recordVersion() : recordVersion;
        long nextObservedAt = newerObservation ? r.observedAt() : observedAt;
        boolean useReportLive;
        if (newerRecord) {
            useReportLive = r.createdAt() == 0 || createdAt == 0 || newerObservation
                    || r.recordVersion() / 1000 >= observedAt;
        } else if (r.recordVersion() == recordVersion) {
            useReportLive = createdAt != 0;
        } else {
            useReportLive = createdAt != 0 && r.observedAt() >= recordVersion / 1000;
        }
        int nextBattery = useReportLive ? r.battery() : battery;
        String nextMode = useReportLive ? r.mode() : mode;
        return new Victim(
                nodeId,
                nextRecordVersion,
                newerRecord ? r.createdAt() : createdAt,
                newerRecord || fillPosition ? r.lat() : lat,
                newerRecord || fillPosition ? r.lon() : lon,
                newerRecord || fillPosition ? r.accuracyM() : accuracyM,
                newerRecord ? r.floor() : floor,
                newerRecord ? r.dhDm() : dhDm,
                nextBattery,
                nextMode,
                newerRecord ? r.tags() : tags,
                newerRecord ? r.basePriority() : basePriority,
                nextObservedAt,
                newerObservation ? r.lastRssi() : lastRssi,
                newSession ? Status.DETECTED : status,
                now);
    }

    Victim withStatus(Status next, long now) {
        return new Victim(nodeId, recordVersion, createdAt, lat, lon, accuracyM, floor, dhDm, battery, mode, tags,
                basePriority, observedAt, lastRssi, next, now);
    }
}
