package app.rubblemesh.hq.api;

import app.rubblemesh.hq.links.LinkService;
import app.rubblemesh.hq.links.MeshLink;
import app.rubblemesh.hq.rescuers.RescuerPosition;
import app.rubblemesh.hq.rescuers.RescuerService;
import app.rubblemesh.hq.stream.SseHub;
import app.rubblemesh.hq.victims.Status;
import app.rubblemesh.hq.victims.VictimReport;
import app.rubblemesh.hq.victims.VictimService;
import app.rubblemesh.hq.victims.VictimView;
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
    private final VictimService victims;
    private final LinkService links;
    private final RescuerService rescuers;
    private final SseHub hub;

    public VictimController(VictimService victims, LinkService links, RescuerService rescuers, SseHub hub) {
        this.victims = victims;
        this.links = links;
        this.rescuers = rescuers;
        this.hub = hub;
    }

    @PostMapping("/sync")
    public Map<String, Integer> sync(@RequestBody VictimReport.SyncRequest request) {
        List<VictimReport> reports = request.victims() == null ? List.of() : request.victims();
        int accepted = victims.sync(reports);
        int rescuer = rescuers.report(request.rescuerId(), request.sentAt(), request.rescuer()) ? 1 : 0;
        return Map.of("accepted", accepted, "acceptedLinks", links.sync(request.links()), "acceptedRescuer", rescuer);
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
