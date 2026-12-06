package app.rubblemesh.hq.api;

import app.rubblemesh.hq.ai.AiService;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** AI analysis for the dashboard (SPEC §14). Behind {@link ApiKeyFilter} like every endpoint: each call costs money. */
@RestController
@RequestMapping("/api/ai")
public class AiController {
    private final AiService ai;

    public AiController(AiService ai) {
        this.ai = ai;
    }

    /** What would be sent: counts, model and the exact text. Nothing leaves HQ here. */
    @GetMapping("/input")
    public AiService.AiInput input() {
        return ai.input();
    }

    @PostMapping("/analyze")
    public ResponseEntity<?> analyze() {
        try {
            return ResponseEntity.ok(ai.analyze());
        } catch (IllegalStateException e) {
            return status(HttpStatus.CONFLICT, e.getMessage());
        } catch (UnauthorizedException e) {
            return status(HttpStatus.BAD_GATEWAY, "Anthropic rejected the API key (set ANTHROPIC_API_KEY on the HQ machine)");
        } catch (RateLimitException e) {
            return status(HttpStatus.TOO_MANY_REQUESTS, "Anthropic rate limit, try again in a minute");
        } catch (AnthropicServiceException e) {
            return status(HttpStatus.BAD_GATEWAY, "Anthropic API error " + e.statusCode());
        } catch (AnthropicIoException e) {
            return status(HttpStatus.SERVICE_UNAVAILABLE, "No connection to the AI service (HQ offline?)");
        } catch (RuntimeException e) {
            return status(HttpStatus.BAD_GATEWAY, "AI analysis failed: " + e.getMessage());
        }
    }

    private static ResponseEntity<Map<String, String>> status(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
