package app.rubblemesh.hq.ai;

import app.rubblemesh.hq.links.LinkService;
import app.rubblemesh.hq.links.MeshLink;
import app.rubblemesh.hq.rescuers.RescuerService;
import app.rubblemesh.hq.victims.VictimService;
import app.rubblemesh.hq.victims.VictimView;
import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonSchemaLocalValidation;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.anthropic.models.beta.messages.StructuredMessage;
import com.anthropic.models.beta.messages.StructuredMessageCreateParams;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * AI analysis for the HQ operator (SPEC §14). Sends only what HQ already stores (score, tags, floor, position,
 * battery, mode, status, timing, who hears whom): never a profile, plaintext or encrypted. Advisory only.
 */
@Service
public class AiService {
    static final String MODEL = "claude-opus-5-5";
    private static final String SYSTEM = """
            You assist the operator at an earthquake rescue HQ. Phones of people trapped under rubble report through a
            Bluetooth mesh; each victim line below is what HQ knows. Fields: id (12-hex node id), status (HQ status:
            DETECTED = nobody sent yet, TEAM_ASSIGNED = a team is on the way, EXTRACTED = rescued), score (rule-based
            priority, higher = more urgent), tags (from the encrypted profile: CHILD, ELDERLY,
            CRITICAL_MEDICATION, PREGNANT, REDUCED_MOBILITY, HEARING_IMPAIRED), mode (SOS = actively calling,
            BEACON_ONLY = data already downloaded, still waiting for rescue; IDLE = no longer in SOS), sosMin (minutes
            since SOS), heardMin (minutes since HQ last had news of the phone), battery (%), floor, fallM (metres fallen,
            from the barometer), pos (lat,lon ±accuracy m), rssi (signal at the rescuer phone, dBm; closer to 0 = nearer).
            Neighbour lines say which phones hear each other. Ids listed as rescuer phones are rescue teams, not
            victims: never report them as unknown or missing victims, and raise no alerts about them.

            Help the operator decide where to send teams next. Focus on DETECTED victims; TEAM_ASSIGNED and EXTRACTED
            are context only. Use only ids that appear in the input. Do not invent facts; if data is missing, say so.
            Be brief and concrete: the operator reads this under stress. Write in English. In free text (summary,
            reasons, suggestions, messages) refer to a victim by the first 4 characters of its id in upper case
            (e.g. 7F8B), never the full id; the nodeId fields keep the full 12-hex id.
            """;

    private final VictimService victims;
    private final LinkService links;
    private final RescuerService rescuers;
    private final Clock clock;
    /** From the environment or backend/.env (application.yml); never logged or sent to the dashboard. */
    private final String apiKey;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile AnthropicClient client;

    public AiService(VictimService victims, LinkService links, RescuerService rescuers, Clock clock,
            @Value("${ANTHROPIC_API_KEY:}") String apiKey) {
        this.victims = victims;
        this.links = links;
        this.rescuers = rescuers;
        this.clock = clock;
        this.apiKey = apiKey.trim();
    }

    /** What the next analysis would send, so the dashboard can show it before anything leaves HQ. */
    public AiInput input() {
        List<VictimView> all = victims.list();
        long detected = all.stream().filter(v -> "DETECTED".equals(v.status().name())).count();
        return new AiInput(apiKeyConfigured(), all.size(), detected, MODEL, prompt(all));
    }

    /** @throws IllegalStateException when an analysis is already running (one at a time: each costs money). */
    public AiResult analyze() {
        if (!running.compareAndSet(false, true)) throw new IllegalStateException("An analysis is already running");
        try {
            List<VictimView> all = victims.list();
            long started = System.currentTimeMillis();
            // Server-side fallback: if a safety classifier declines, the API retries on a fallback model by itself.
            StructuredMessageCreateParams<AiAnalysis> params = MessageCreateParams.builder()
                    .model(MODEL)
                    .maxTokens(16000L)
                    .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                    .fallbacksDefault()
                    .system(SYSTEM)
                    .outputConfig(AiAnalysis.class, BetaOutputConfig.Effort.MEDIUM, JsonSchemaLocalValidation.YES)
                    .addUserMessage(prompt(all))
                    .build();
            StructuredMessage<AiAnalysis> response = client().beta().messages().create(params);
            AiAnalysis analysis = response.content().stream()
                    .flatMap(block -> block.text().stream())
                    .map(typed -> typed.text())
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(
                            "No analysis in the answer (stop reason: " + response.stopReason().orElse(null) + ")"));
            Set<String> known = all.stream().map(VictimView::nodeId).collect(Collectors.toSet());
            return new AiResult(onlyKnown(analysis, known), MODEL, all.size(),
                    response.usage().inputTokens(), response.usage().outputTokens(),
                    System.currentTimeMillis() - started);
        } finally {
            running.set(false);
        }
    }

    private AnthropicClient client() {
        if (client == null) {
            synchronized (this) {
                if (client == null) {
                    client = apiKey.isEmpty()
                            ? AnthropicOkHttpClient.fromEnv()
                            : AnthropicOkHttpClient.builder().fromEnv().apiKey(apiKey).build();
                }
            }
        }
        return client;
    }

    private boolean apiKeyConfigured() {
        return !apiKey.isEmpty();
    }

    /** One line per victim and per heard pair; compact so a thousand victims stay a cheap request. */
    String prompt(List<VictimView> all) {
        long now = clock.instant().getEpochSecond();
        StringBuilder out = new StringBuilder("Victims (").append(all.size()).append("):\n");
        all.forEach(v -> out.append(victimLine(v, now)).append('\n'));
        List<MeshLink> heard = links.list();
        if (!heard.isEmpty()) {
            out.append("\nNeighbours (from hears to, dBm, minutes ago):\n");
            heard.forEach(l -> out.append(l.from()).append(" hears ").append(l.to()).append(' ').append(l.rssi())
                    .append(" dBm ").append(Math.max(0, (now - l.observedAt()) / 60)).append(" min\n"));
        }
        Set<String> rescuerIds = new java.util.TreeSet<>();
        rescuers.list().forEach(r -> rescuerIds.add(r.rescuerId()));
        heard.stream().filter(l -> "RESCUER".equals(l.fromMode())).forEach(l -> rescuerIds.add(l.from()));
        out.append("\nRescuer phones (rescue teams, not victims): ")
                .append(rescuerIds.isEmpty() ? "none known" : String.join(", ", rescuerIds)).append('\n');
        return out.toString();
    }

    private static String victimLine(VictimView v, long now) {
        StringBuilder s = new StringBuilder("id=").append(v.nodeId())
                .append(" status=").append(v.status())
                .append(" score=").append(v.priority())
                .append(" tags=").append(v.tags().isEmpty() ? "-" : String.join(",", v.tags()))
                .append(" mode=").append(v.mode())
                .append(" sosMin=").append(v.createdAt() > 0 ? Math.max(0, (now - v.createdAt()) / 60) : "-")
                .append(" heardMin=").append(Math.max(0, (now - v.observedAt()) / 60))
                .append(" battery=").append(v.battery());
        if (v.floor() != null) s.append(" floor=").append(v.floor());
        if (v.dhDm() != null && v.dhDm() != 0) s.append(" fallM=").append(String.format(Locale.ROOT, "%.1f", -v.dhDm() / 10.0));
        if (v.lat() != null && v.lon() != null) {
            s.append(String.format(Locale.ROOT, " pos=%.6f,%.6f", v.lat(), v.lon()));
            if (v.accuracyM() != null) s.append("±").append(v.accuracyM());
        }
        if (v.lastRssi() != null) s.append(" rssi=").append(v.lastRssi());
        return s.toString();
    }

    /** The model may only point at victims HQ knows; anything else is dropped rather than shown. */
    private static AiAnalysis onlyKnown(AiAnalysis a, Set<String> known) {
        List<AiAnalysis.NextRescue> next = a.nextRescues() == null ? List.of()
                : a.nextRescues().stream().filter(n -> known.contains(n.nodeId())).toList();
        List<AiAnalysis.Cluster> clusters = a.clusters() == null ? List.of()
                : a.clusters().stream()
                        .map(c -> new AiAnalysis.Cluster(c.title(),
                                c.nodeIds() == null ? List.of() : c.nodeIds().stream().filter(known::contains).toList(),
                                c.suggestion()))
                        .filter(c -> !c.nodeIds().isEmpty())
                        .toList();
        List<AiAnalysis.Alert> alerts = a.alerts() == null ? List.of()
                : a.alerts().stream()
                        .map(al -> known.contains(al.nodeId()) ? al : new AiAnalysis.Alert("", al.severity(), al.message()))
                        .toList();
        return new AiAnalysis(a.summary(), next, clusters, alerts);
    }

    public record AiInput(boolean apiKeyConfigured, int victims, long detected, String model, String prompt) {
    }

    public record AiResult(AiAnalysis analysis, String model, int victims, long inputTokens, long outputTokens,
            long durationMs) {
    }

}
