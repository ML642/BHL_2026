package app.rubblemesh.hq.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Every API call needs the shared key (SPEC §13): header {@code X-Api-Key}, or query parameter {@code key} because
 * the browser's EventSource cannot send headers.
 * <p>
 * Fail-closed: only the dashboard's own files are public, matched exactly. A prefix check such as
 * {@code startsWith("/api/")} is not enough, because Spring drops {@code ;params} from path segments when it maps a
 * request, so {@code /api;x/victims} would reach the controller without a key.
 */
@Component
public class ApiKeyFilter extends OncePerRequestFilter {
    public static final String HEADER = "X-Api-Key";
    /** The default in application.yml; fine on a laptop, never on a shared network. */
    static final String DEMO_KEY = "rubblemesh-demo";

    private static final Logger LOG = LoggerFactory.getLogger(ApiKeyFilter.class);

    private static final Set<String> PUBLIC_PATHS =
            Set.of("/", "/index.html", "/app.js", "/profile.js", "/style.css", "/favicon.ico");

    private final byte[] expected;

    public ApiKeyFilter(@Value("${rm.api-key}") String apiKey) {
        if (apiKey == null || apiKey.isBlank()) throw new IllegalStateException("rm.api-key (RM_API_KEY) must not be empty");
        if (apiKey.equals(DEMO_KEY)) LOG.warn("HQ runs with the public demo API key: set RM_API_KEY before the demo");
        this.expected = apiKey.getBytes(StandardCharsets.UTF_8);
    }

    /** Only an exact dashboard file is public; any other URI, odd spellings included, needs the key. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return PUBLIC_PATHS.contains(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String given = request.getHeader(HEADER);
        if (given == null) given = request.getParameter("key");
        if (given != null && MessageDigest.isEqual(expected, given.getBytes(StandardCharsets.UTF_8))) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"missing or wrong X-Api-Key\"}");
    }
}
