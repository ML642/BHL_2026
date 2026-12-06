package app.rubblemesh.hq;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:hq-test;DB_CLOSE_DELAY=-1",
        "rm.api-key=test-key",
})
@AutoConfigureMockMvc
class VictimApiTest {
    private static final String KEY = "test-key";

    @Autowired
    MockMvc mvc;

    private ResultActions sync(String nodeId, long recordVersion, int floor, long observedAt, int rssi) throws Exception {
        String body = """
                {"rescuerId":"a1b2c3d4e5f6","sentAt":1764939600,"victims":[{
                  "nodeId":"%s","recordVersion":%d,"createdAt":1764939000,
                  "lat":52.2297,"lon":21.0122,"accuracyM":25,"floor":%d,"dhDm":-62,
                  "battery":41,"mode":"SOS","tags":["CHILD","CRITICAL_MEDICATION","<script>"],
                  "basePriority":6,"observedAt":%d,"lastRssi":%d}]}
                """.formatted(nodeId, recordVersion, floor, observedAt, rssi);
        return mvc.perform(post("/api/sync").header("X-Api-Key", KEY).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** Posts one victim given as JSON fields after nodeId, e.g. {@code "recordVersion":1,...}. */
    private ResultActions syncVictim(String nodeId, String fields) throws Exception {
        String body = "{\"rescuerId\":\"a1b2c3d4e5f6\",\"sentAt\":1764939600,\"victims\":[{\"nodeId\":\"" + nodeId + "\","
                + fields + "}]}";
        return mvc.perform(post("/api/sync").header("X-Api-Key", KEY).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions victims() throws Exception {
        return mvc.perform(get("/api/victims").header("X-Api-Key", KEY));
    }

    private ResultActions setStatus(String nodeId, String status) throws Exception {
        return mvc.perform(patch("/api/victims/" + nodeId).header("X-Api-Key", KEY)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"" + status + "\"}"));
    }

    @Test
    void requiresApiKey() throws Exception {
        mvc.perform(get("/api/victims")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/victims").header("X-Api-Key", "wrong")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/victims").param("key", KEY)).andExpect(status().isOk());
    }

    /** Spring drops ";params" from path segments when it maps a request, so they must not skip the key check. */
    @Test
    void pathParametersDoNotBypassTheApiKey() throws Exception {
        mvc.perform(get("/api;x=1/victims")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api;/victims")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api;x/sync").contentType(MediaType.APPLICATION_JSON)
                .content("{\"rescuerId\":\"a1b2c3d4e5f6\",\"sentAt\":1,\"victims\":[]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void dashboardFilesArePublic() throws Exception {
        mvc.perform(get("/index.html")).andExpect(status().isOk());
        mvc.perform(get("/app.js")).andExpect(status().isOk());
        mvc.perform(get("/style.css")).andExpect(status().isOk());
    }

    @Test
    void newVictimStartsDetectedWithKnownTagsOnly() throws Exception {
        sync("000000000001", 100, 3, 50, -70).andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1))
                .andExpect(jsonPath("$.stored[0]").value("000000000001"));
        victims()
                .andExpect(jsonPath("$[?(@.nodeId=='000000000001')].status").value("DETECTED"))
                .andExpect(jsonPath("$[?(@.nodeId=='000000000001')].tags.length()").value(2));
    }

    @Test
    void olderRecordVersionDoesNotOverwrite() throws Exception {
        sync("000000000002", 200, 3, 50, -70);
        sync("000000000002", 100, 9, 40, -50);
        victims()
                .andExpect(jsonPath("$[?(@.nodeId=='000000000002')].floor").value(3))
                .andExpect(jsonPath("$[?(@.nodeId=='000000000002')].lastRssi").value(-70));
    }

    @Test
    void newerObservationUpdatesRssiButNotRecordFields() throws Exception {
        sync("000000000003", 200, 3, 50, -70);
        sync("000000000003", 100, 9, 60, -55);
        victims()
                .andExpect(jsonPath("$[?(@.nodeId=='000000000003')].floor").value(3))
                .andExpect(jsonPath("$[?(@.nodeId=='000000000003')].lastRssi").value(-55))
                .andExpect(jsonPath("$[?(@.nodeId=='000000000003')].observedAt").value(60));
    }

    @Test
    void syncNeverChangesStatus() throws Exception {
        sync("000000000004", 100, 3, 50, -70);
        setStatus("000000000004", "TEAM_ASSIGNED").andExpect(status().isOk());
        sync("000000000004", 300, 3, 90, -60);
        victims().andExpect(jsonPath("$[?(@.nodeId=='000000000004')].status").value("TEAM_ASSIGNED"));
    }

    @Test
    void newSosSessionStartsAgainAtDetected() throws Exception {
        sync("000000000007", 100, 3, 50, -70);
        setStatus("000000000007", "EXTRACTED").andExpect(status().isOk());
        syncVictim("000000000007", """
                "recordVersion":300,"createdAt":1764950000,"battery":80,"mode":"SOS","basePriority":0,"observedAt":90""");
        victims().andExpect(jsonPath("$[?(@.nodeId=='000000000007')].status").value("DETECTED"));
    }

    @Test
    void leftSosUpdatesAKnownVictimButNeverAddsOne() throws Exception {
        String retired = """
                "recordVersion":300,"createdAt":0,"battery":80,"mode":"IDLE","basePriority":0,"observedAt":90""";
        syncVictim("000000000008", retired).andExpect(jsonPath("$.accepted").value(1));
        victims().andExpect(jsonPath("$[?(@.nodeId=='000000000008')]").isEmpty());

        sync("000000000009", 100, 3, 50, -70);
        syncVictim("000000000009", retired);
        victims()
                .andExpect(jsonPath("$[?(@.nodeId=='000000000009')].mode").value("IDLE"))
                .andExpect(jsonPath("$[?(@.nodeId=='000000000009')].priority").value(0));
    }

    @Test
    void outOfRangeValuesAreClamped() throws Exception {
        syncVictim("00000000000a", """
                "recordVersion":1,"createdAt":1764939000,"lat":999,"lon":21.0,"accuracyM":5,"battery":50,"mode":"SOS",
                "basePriority":999,"observedAt":1""");
        victims()
                .andExpect(jsonPath("$[?(@.nodeId=='00000000000a' && @.lat == null && @.lon == null)]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.nodeId=='00000000000a')].priority").value(10 + 72));
    }

    @Test
    void statusMovesOnlyForward() throws Exception {
        sync("000000000005", 100, 3, 50, -70);
        setStatus("000000000005", "EXTRACTED").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXTRACTED"));
        setStatus("000000000005", "TEAM_ASSIGNED").andExpect(status().isConflict());
        setStatus("000000000005", "EXTRACTED").andExpect(status().isOk());
        setStatus("ffffffffffff", "EXTRACTED").andExpect(status().isNotFound());
        setStatus("000000000005", "LOST").andExpect(status().isBadRequest());
    }

    @Test
    void malformedNodeIdIsNotAccepted() throws Exception {
        sync("NOT-A-NODE", 1, 1, 1, -70).andExpect(jsonPath("$.accepted").value(0))
                .andExpect(jsonPath("$.stored").isEmpty());
    }

    @Test
    void victimsCarryPriorityFromSharedFormula() throws Exception {
        sync("000000000006", 100, 3, 50, -70);
        // base 6 + at least 72 h since 2025-12-05 (capped) → 78
        victims().andExpect(jsonPath("$[?(@.nodeId=='000000000006')].priority").value(78));
    }

    @Test
    void liveModeAndBatteryFollowNewerOfRecordVersionAndObservedAt() throws Exception {
        // Retire at recordVersion=10_000_000 ms (10_000 s), observedAt=9_000 s
        syncVictim("00000000000b", """
                "recordVersion":5000000,"createdAt":1764939000,"battery":50,"mode":"SOS","basePriority":0,"observedAt":9000""");
        syncVictim("00000000000b", """
                "recordVersion":10000000,"createdAt":0,"battery":48,"mode":"IDLE","basePriority":0,"observedAt":9000""");
        // Newer observation (9500 > 9000) that is STILL older than recordVersion (10_000 s) must not revert IDLE -> SOS
        syncVictim("00000000000b", """
                "recordVersion":5000000,"createdAt":1764939000,"battery":49,"mode":"SOS","basePriority":0,"observedAt":9500,"lastRssi":-65""");
        victims()
                .andExpect(jsonPath("$[?(@.nodeId=='00000000000b')].mode").value("IDLE"))
                .andExpect(jsonPath("$[?(@.nodeId=='00000000000b')].battery").value(48))
                .andExpect(jsonPath("$[?(@.nodeId=='00000000000b')].lastRssi").value(-65));
    }

    @Test
    void futureStampedReportCannotFreezeAVictim() throws Exception {
        long farFuture = Long.MAX_VALUE;
        syncVictim("00000000000c", """
                "recordVersion":%d,"createdAt":1764939000,"lat":10.0,"lon":10.0,"battery":5,"mode":"SOS",
                "basePriority":10,"observedAt":%d""".formatted(farFuture, farFuture))
                .andExpect(jsonPath("$.accepted").value(0));
        victims().andExpect(jsonPath("$[?(@.nodeId=='00000000000c')]").isEmpty());

        sync("00000000000c", 100, 3, 50, -70);
        syncVictim("00000000000c", """
                "recordVersion":%d,"createdAt":1764939000,"lat":10.0,"lon":10.0,"battery":5,"mode":"SOS",
                "basePriority":10,"observedAt":60""".formatted(farFuture));
        syncVictim("00000000000c", """
                "recordVersion":200,"createdAt":1764939000,"lat":52.0,"lon":21.0,"battery":40,"mode":"SOS",
                "basePriority":0,"observedAt":70""");
        victims().andExpect(jsonPath("$[?(@.nodeId=='00000000000c')].lat").value(52.0));
    }

    @Test
    void laterObservationFillsAPositionTheFirstUploadLacked() throws Exception {
        syncVictim("00000000000d", """
                "recordVersion":100,"createdAt":1764939000,"battery":50,"mode":"BEACON_ONLY","basePriority":0,"observedAt":50""");
        syncVictim("00000000000d", """
                "recordVersion":100,"createdAt":1764939000,"lat":52.1,"lon":21.1,"accuracyM":20,"battery":50,
                "mode":"BEACON_ONLY","basePriority":0,"observedAt":60""");
        victims()
                .andExpect(jsonPath("$[?(@.nodeId=='00000000000d')].lat").value(52.1))
                .andExpect(jsonPath("$[?(@.nodeId=='00000000000d')].lon").value(21.1))
                .andExpect(jsonPath("$[?(@.nodeId=='00000000000d')].accuracyM").value(20));
    }

    @Test
    void oversizedUploadIsRejected() throws Exception {
        String one = "{\"nodeId\":\"000000000001\",\"recordVersion\":1,\"createdAt\":0,\"battery\":1,\"observedAt\":1}";
        String many = String.join(",", java.util.Collections.nCopies(1001, one));
        mvc.perform(post("/api/sync").header("X-Api-Key", KEY).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rescuerId\":\"a1b2c3d4e5f6\",\"sentAt\":1,\"victims\":[" + many + "]}"))
                .andExpect(status().isPayloadTooLarge());
    }
}
