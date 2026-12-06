package app.rubblemesh.hq;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:hq-profile-test;DB_CLOSE_DELAY=-1",
        "rm.api-key=test-key",
})
@AutoConfigureMockMvc
class ProfileApiTest {
    private static final String KEY = "test-key";

    @Autowired
    MockMvc mvc;

    private static String ct(int size, int fill) {
        byte[] b = new byte[size];
        java.util.Arrays.fill(b, (byte) fill);
        return Base64.getEncoder().encodeToString(b);
    }

    private ResultActions sync(String nodeId, long recordVersion, String profileCt) throws Exception {
        String ct = profileCt == null ? "null" : "\"" + profileCt + "\"";
        String body = """
                {"rescuerId":"a1b2c3d4e5f6","sentAt":1764939600,"victims":[{"nodeId":"%s","recordVersion":%d,
                  "createdAt":1764939000,"battery":41,"mode":"SOS","basePriority":0,"observedAt":1764939590,
                  "profileCt":%s}]}""".formatted(nodeId, recordVersion, ct);
        return mvc.perform(post("/api/sync").header("X-Api-Key", KEY).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions profile(String nodeId) throws Exception {
        return mvc.perform(get("/api/victims/" + nodeId + "/profile").header("X-Api-Key", KEY));
    }

    @Test
    void storesCiphertextAsIsAndKeepsTheNewestRecordVersion() throws Exception {
        sync("0000000000a1", 200, ct(100, 2)).andExpect(status().isOk());
        sync("0000000000a1", 100, ct(100, 1)).andExpect(status().isOk());
        profile("0000000000a1").andExpect(status().isOk())
                .andExpect(jsonPath("$.recordVersion").value(200))
                .andExpect(jsonPath("$.ciphertext").value(ct(100, 2)));
    }

    @Test
    void dropsMissingMalformedAndOversizedCiphertext() throws Exception {
        sync("0000000000a2", 1, null).andExpect(status().isOk());
        sync("0000000000a3", 1, "not base64!").andExpect(status().isOk());
        sync("0000000000a4", 1, ct(1025, 1)).andExpect(status().isOk());
        sync("0000000000a5", 1, ct(10, 1)).andExpect(status().isOk());
        for (String id : new String[] {"0000000000a2", "0000000000a3", "0000000000a4", "0000000000a5"}) {
            profile(id).andExpect(status().isNotFound());
        }
    }

    @Test
    void requiresApiKey() throws Exception {
        mvc.perform(get("/api/victims/0000000000a1/profile")).andExpect(status().isUnauthorized());
    }
}
