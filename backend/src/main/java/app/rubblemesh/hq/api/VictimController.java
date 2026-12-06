package app.rubblemesh.hq.api;

import app.rubblemesh.hq.links.LinkService;
import app.rubblemesh.hq.links.MeshLink;
import app.rubblemesh.hq.profiles.ProfileService;
import app.rubblemesh.hq.rescuers.RescuerPosition;
import app.rubblemesh.hq.rescuers.RescuerService;
import app.rubblemesh.hq.stream.SseHub;
import app.rubblemesh.hq.victims.Status;
import app.rubblemesh.hq.victims.VictimReport;
import app.rubblemesh.hq.victims.VictimService;
import app.rubblemesh.hq.victims.VictimView;
import app.rubblemesh.protocol.Neighbour;
import app.rubblemesh.protocol.Protocol;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** HQ API (SPEC §13). Authentication is done by {@link ApiKeyFilter}. */
@RestController
@RequestMapping("/api")
public class VictimController {
    /** A phone holds at most 500 records (SPEC §7); anything far bigger is not a real upload. */
    static final int MAX_VICTIMS = 2 * Protocol.MAX_RECORDS;
    /** Each record lists at most 8 neighbours, plus what the rescuer phone hears itself. */
    static final int MAX_LINKS = (Neighbour.MAX_COUNT + 1) * Protocol.MAX_RECORDS;

    private final VictimService victims;
    private final LinkService links;
    private final RescuerService rescuers;
    private final ProfileService profiles;
    private final SseHub hub;

    public VictimController(VictimService victims, LinkService links, RescuerService rescuers, ProfileService profiles,
            SseHub hub) {
        this.victims = victims;
        this.links = links;
        this.rescuers = rescuers;
        this.profiles = profiles;
        this.hub = hub;
    }

    @PostMapping("/sync")
    public ResponseEntity<?> sync(@RequestBody VictimReport.SyncRequest request) {
        List<VictimReport> reports = request.victims() == null ? List.of() : request.victims();
        List<MeshLink> meshLinks = request.links() == null ? List.of() : request.links();
        if (reports.size() > MAX_VICTIMS || meshLinks.size() > MAX_LINKS) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("error", "too many victims or links"));
        }
        profiles.sync(reports); // first: a dashboard that sees the victim event may fetch the profile at once
        List<String> stored = victims.sync(reports);
        int rescuer = rescuers.report(request.rescuerId(), request.sentAt(), request.rescuer()) ? 1 : 0;
        return ResponseEntity.ok(Map.of("accepted", stored.size(), "stored", stored,
                "acceptedLinks", links.sync(meshLinks), "acceptedRescuer", rescuer));
    }

    /** Rescuer phones' last GPS fix for the dashboard map (SPEC §13.6). */
    @GetMapping("/rescuers")
    public List<RescuerPosition> rescuers() {
        return rescuers.list();
    }

    /** RSSI neighbour graph for the dashboard (SPEC §13.5). */
    @GetMapping("/links")
    public List<MeshLink> links() {
        return links.list();
    }

    @GetMapping("/victims")
    public List<VictimView> list() {
        return victims.list();
    }

    /** Profile ciphertext, opened only in a browser that loaded the rescuer key (SPEC §13.7). */
    @GetMapping("/victims/{nodeId}/profile")
    public ResponseEntity<?> profile(@PathVariable String nodeId) {
        return profiles.get(nodeId).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "no profile")));
    }

    @PatchMapping("/victims/{nodeId}")
    public ResponseEntity<?> changeStatus(@PathVariable String nodeId, @RequestBody StatusBody body) {
        Status next;
        try {
            next = Status.valueOf(String.valueOf(body.status()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "unknown status"));
        }
        return switch (victims.changeStatus(nodeId, next)) {
            case OK -> ResponseEntity.ok(victims.get(nodeId).orElseThrow());
            case NOT_FOUND -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "unknown node"));
            case BACKWARDS -> ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "status can only move forward"));
        };
    }

    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        return hub.subscribe();
    }

    public record StatusBody(String status) {
    }
}
