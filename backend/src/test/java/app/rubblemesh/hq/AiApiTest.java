package app.rubblemesh.hq;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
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

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:hq-ai-test;DB_CLOSE_DELAY=-1",
        "rm.api-key=test-key",
})
@AutoConfigureMockMvc
class AiApiTest {
    private static final String KEY = "test-key";
    private static final String CIPHERTEXT = "Q0lQSEVSVEVYVENJUEhFUlRFWFRDSVBIRVJURVhUQ0lQSEVSVEVYVENJUEhFUlRFWFQ=";

    @Autowired
    MockMvc mvc;

    /** Nothing is sent here; the input shows derived fields only, never the profile ciphertext. */
    @Test
    void inputListsDerivedFieldsAndNoProfile() throws Exception {
        String body = """
                {"rescuerId":"a1b2c3d4e5f6","sentAt":1764939600,"victims":[{"nodeId":"0000000000b1","recordVersion":1,
                  "createdAt":1764939000,"floor":4,"battery":12,"mode":"SOS","tags":["CHILD","CRITICAL_MEDICATION"],
                  "basePriority":5,"observedAt":1764939590,"profileCt":"%s"}]}""".formatted(CIPHERTEXT);
        mvc.perform(post("/api/sync").header("X-Api-Key", KEY).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mvc.perform(get("/api/ai/input").header("X-Api-Key", KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.victims").value(1))
                .andExpect(jsonPath("$.detected").value(1))
                .andExpect(jsonPath("$.prompt", containsString("id=0000000000b1 status=DETECTED")))
                .andExpect(jsonPath("$.prompt", containsString("tags=CHILD,CRITICAL_MEDICATION")))
                .andExpect(jsonPath("$.prompt", containsString("floor=4")))
                .andExpect(jsonPath("$.prompt", not(containsString(CIPHERTEXT))));
    }

    @Test
    void requiresApiKey() throws Exception {
        mvc.perform(get("/api/ai/input")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/ai/analyze")).andExpect(status().isUnauthorized());
    }
}
