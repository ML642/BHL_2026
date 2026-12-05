package app.rubblemesh.hq;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
        "spring.datasource.url=jdbc:h2:mem:hq-links-test;DB_CLOSE_DELAY=-1",
        "rm.api-key=test-key",
})
@AutoConfigureMockMvc
class LinkApiTest {
    private static final String KEY = "test-key";

    @Autowired
    MockMvc mvc;

    private ResultActions sync(String linksJson) throws Exception {
        String body = """
                {"rescuerId":"a1b2c3d4e5f6","sentAt":1764939600,"victims":[],"links":%s}
                """.formatted(linksJson);
        return mvc.perform(post("/api/sync").header("X-Api-Key", KEY).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String link(String from, String to, int rssi, long observedAt, String mode) {
        return """
                {"from":"%s","to":"%s","rssi":%d,"observedAt":%d,"fromMode":"%s"}""".formatted(from, to, rssi, observedAt, mode);
    }

    private ResultActions links() throws Exception {
        return mvc.perform(get("/api/links").header("X-Api-Key", KEY));
    }

    @Test
    void storesLinksAndKeepsTheNewestObservation() throws Exception {
        sync("[" + link("100000000001", "100000000002", -61, 100, "RELAY") + "]")
                .andExpect(status().isOk()).andExpect(jsonPath("$.acceptedLinks").value(1));
        sync("[" + link("100000000001", "100000000002", -90, 50, "RELAY") + "]");
        links().andExpect(jsonPath("$[?(@.from=='100000000001' && @.to=='100000000002')].rssi").value(-61));
        sync("[" + link("100000000001", "100000000002", -70, 200, "RELAY") + "]");
        links().andExpect(jsonPath("$[?(@.from=='100000000001' && @.to=='100000000002')].rssi").value(-70));
    }

    @Test
    void dropsMalformedLinksAndUnknownModes() throws Exception {
        sync("[" + link("bad", "100000000004", -61, 1, "RELAY") + ","
                + link("100000000003", "100000000003", -61, 1, "RELAY") + ","
                + link("100000000003", "100000000004", -300, 1, "<script>") + "]")
                .andExpect(jsonPath("$.acceptedLinks").value(1));
        links()
                .andExpect(jsonPath("$[?(@.from=='100000000003')].rssi").value(-128))
                .andExpect(jsonPath("$[?(@.from=='100000000003')].fromMode").value("RELAY"));
    }

    @Test
    void uploadsWithoutLinksStillWork() throws Exception {
        mvc.perform(post("/api/sync").header("X-Api-Key", KEY).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rescuerId\":\"a1b2c3d4e5f6\",\"sentAt\":1,\"victims\":[]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.acceptedLinks").value(0));
    }

    @Test
    void linksNeedTheApiKey() throws Exception {
        mvc.perform(get("/api/links")).andExpect(status().isUnauthorized());
    }
}
