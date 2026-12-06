package app.rubblemesh.hq;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/** Runs through real Tomcat: MockMvc does not parse path parameters the way the container does. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:hq-filter-test;DB_CLOSE_DELAY=-1",
        "rm.api-key=test-key",
})
class ApiKeyFilterTest {
    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newHttpClient();

    private int get(String path, String key) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (key != null) request.header("X-Api-Key", key);
        return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private int patchStatus(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"status\":\"EXTRACTED\"}"))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    void pathParametersDoNotSkipTheKeyCheck() throws Exception {
        assertEquals(401, get("/api;x/victims", null));
        assertEquals(401, get("/api;jsessionid=1/victims", null));
        assertEquals(401, get("/api/victims;x", null));
        assertEquals(401, patchStatus("/api;x/victims/000000000001"));
        assertEquals(200, get("/api;x/victims", "test-key"));
    }

    @Test
    void dotSegmentsDoNotSkipTheKeyCheck() throws Exception {
        assertEquals(401, get("/x/../api/victims", null));
        assertEquals(401, get("/%61pi/victims", null));
    }

    @Test
    void dashboardFilesStayPublic() throws Exception {
        assertEquals(200, get("/index.html", null));
        assertEquals(200, get("/app.js", null));
        assertEquals(200, get("/profile.js", null));
    }
}
