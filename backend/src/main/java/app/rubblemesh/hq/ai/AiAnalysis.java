package app.rubblemesh.hq.ai;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.List;

/**
 * What the model returns (structured output, SPEC §14 AI analysis). Advisory only: the score-based list stays the
 * source of priority. Node ids are the full 12-hex ids from the input; unknown ids are dropped before display.
 */
public record AiAnalysis(
        @JsonPropertyDescription("Two or three sentences on the overall situation for the HQ operator.")
        String summary,
        @JsonPropertyDescription("Up to 10 victims to send a team to next, most urgent first.")
        List<NextRescue> nextRescues,
        @JsonPropertyDescription("Groups of victims one team could reach together (same floor or close positions).")
        List<Cluster> clusters,
        @JsonPropertyDescription("Things the operator should check: dying batteries, victims not heard for long, odd data.")
        List<Alert> alerts) {

    public record NextRescue(
            @JsonPropertyDescription("Full 12-hex node id from the input.") String nodeId,
            @JsonPropertyDescription("Short reason, citing the fields that drove it.") String reason) {
    }

    public record Cluster(
            @JsonPropertyDescription("Short title, e.g. 'Floor 4, east side'.") String title,
            @JsonPropertyDescription("Full 12-hex node ids from the input.") List<String> nodeIds,
            @JsonPropertyDescription("One-sentence suggestion for the team.") String suggestion) {
    }

    public record Alert(
            @JsonPropertyDescription("Full 12-hex node id from the input, or empty for a general alert.") String nodeId,
            @JsonPropertyDescription("One of: high, medium, low.") String severity,
            @JsonPropertyDescription("One short sentence.") String message) {
    }
}
