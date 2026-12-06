package app.rubblemesh.hq.profiles;

import app.rubblemesh.hq.Freshness;
import app.rubblemesh.hq.victims.VictimReport;
import app.rubblemesh.protocol.Protocol;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** Keeps the newest profile ciphertext per node; HQ stores it opaque and never decrypts it (SPEC §13.1). */
@Service
public class ProfileService {
    private static final Pattern NODE_ID = Pattern.compile("[0-9a-f]{12}");
    /** HPKE output for X25519: 32-byte encapsulated key plus the 16-byte AES-GCM tag, at least. */
    private static final int MIN_CIPHERTEXT = 48;

    private final ProfileRepository repository;
    private final Clock clock;

    public ProfileService(ProfileRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    public synchronized void sync(List<VictimReport> reports) {
        long now = clock.instant().getEpochSecond();
        for (VictimReport r : reports) {
            VictimProfile profile = sanitize(r, now);
            if (profile == null) continue;
            Optional<VictimProfile> existing = repository.find(profile.nodeId());
            if (existing.isPresent() && existing.get().recordVersion() >= profile.recordVersion()) continue;
            repository.save(profile);
        }
    }

    public Optional<VictimProfile> get(String nodeId) {
        return repository.find(nodeId);
    }

    /**
     * Drops reports without a profile, with a malformed id, a far-future version ({@link Freshness}) or a ciphertext
     * no record could carry.
     */
    private static VictimProfile sanitize(VictimReport r, long now) {
        if (r == null || r.profileCt() == null || r.nodeId() == null || !NODE_ID.matcher(r.nodeId()).matches()) return null;
        if (!Freshness.notInFuture(r.recordVersion() / 1000, now)) return null;
        byte[] ct;
        try {
            ct = Base64.getDecoder().decode(r.profileCt());
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (ct.length < MIN_CIPHERTEXT || ct.length > Protocol.MAX_CIPHERTEXT) return null;
        return new VictimProfile(r.nodeId(), r.recordVersion(), Base64.getEncoder().encodeToString(ct));
    }
}
