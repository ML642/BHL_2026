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
        "spring.datasource.url=jdbc:h2:mem:hq-rescuers-test;DB_CLOSE_DELAY=-1",
        "rm.api-key=test-key",
})
@AutoConfigureMockMvc
class RescuerApiTest {
    private static final String KEY = "test-key";

    @Autowired
    MockMvc mvc;

    private ResultActions sync(String rescuerId, long sentAt, String rescuerJson) throws Exception {
        String body = """
                {"rescuerId":"%s","sentAt":%d,"victims":[],"rescuer":%s}
                """.formatted(rescuerId, sentAt, rescuerJson);
        return mvc.perform(post("/api/sync").header("X-Api-Key", KEY).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions rescuers() throws Exception {
        return mvc.perform(get("/api/rescuers").header("X-Api-Key", KEY));
    }

    @Test
    void storesTheRescuerFixAndKeepsTheNewestUpload() throws Exception {
        sync("200000000001", 100, "{\"lat\":52.23,\"lon\":21.01,\"accuracyM\":12}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.acceptedRescuer").value(1));
        sync("200000000001", 50, "{\"lat\":10.0,\"lon\":10.0,\"accuracyM\":5}"); // older upload arriving late
        rescuers()
                .andExpect(jsonPath("$[?(@.rescuerId=='200000000001')].lat").value(52.23))
                .andExpect(jsonPath("$[?(@.rescuerId=='200000000001')].accuracyM").value(12))
                .andExpect(jsonPath("$[?(@.rescuerId=='200000000001')].updatedAt").value(100));
        sync("200000000001", 200, "{\"lat\":52.24,\"lon\":21.02,\"accuracyM\":null}");
        rescuers()
                .andExpect(jsonPath("$[?(@.rescuerId=='200000000001')].lat").value(52.24))
                .andExpect(jsonPath("$[?(@.rescuerId=='200000000001' && @.accuracyM == null)]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.rescuerId=='200000000001')].updatedAt").value(200));
    }

    @Test
    void dropsImpossibleCoordinatesAndBadIds() throws Exception {
        sync("200000000002", 1, "{\"lat\":91.0,\"lon\":21.0,\"accuracyM\":5}").andExpect(jsonPath("$.acceptedRescuer").value(0));
        sync("200000000002", 1, "{\"lat\":null,\"lon\":21.0,\"accuracyM\":5}").andExpect(jsonPath("$.acceptedRescuer").value(0));
        sync("not-an-id", 1, "{\"lat\":52.0,\"lon\":21.0,\"accuracyM\":5}").andExpect(jsonPath("$.acceptedRescuer").value(0));
        rescuers().andExpect(jsonPath("$[?(@.rescuerId=='200000000002')]").isEmpty());
    }

    @Test
    void uploadsWithoutAFixStillWork() throws Exception {
        mvc.perform(post("/api/sync").header("X-Api-Key", KEY).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rescuerId\":\"200000000003\",\"sentAt\":1,\"victims\":[]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.acceptedRescuer").value(0));
    }

    @Test
    void rescuersNeedTheApiKey() throws Exception {
        mvc.perform(get("/api/rescuers")).andExpect(status().isUnauthorized());
    }
}
