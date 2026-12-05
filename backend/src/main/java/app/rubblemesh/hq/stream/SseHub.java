package app.rubblemesh.hq.stream;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Fan-out of {@code victim}, {@code link} and {@code rescuer} events to every open dashboard, with a 15 s heartbeat (SPEC §13.4). */
@Component
public class SseHub {
    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();

    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(0L); // no timeout: the dashboard stays open all demo long
        emitters.add(emitter);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitter.onError(e -> emitters.remove(emitter));
        return emitter;
    }

    public void publishVictim(Object victim) {
        broadcast(() -> SseEmitter.event().name("victim").data(victim));
    }

    public void publishLink(Object link) {
        broadcast(() -> SseEmitter.event().name("link").data(link));
    }

    public void publishRescuer(Object rescuer) {
        broadcast(() -> SseEmitter.event().name("rescuer").data(rescuer));
    }

    @Scheduled(fixedRate = 15_000)
    public void heartbeat() {
        broadcast(() -> SseEmitter.event().comment("heartbeat"));
    }

    private void broadcast(Supplier<SseEmitter.SseEventBuilder> eventFactory) {
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(eventFactory.get());
            } catch (IOException | IllegalStateException e) {
                emitters.remove(emitter);
                try {
                    emitter.completeWithError(e);
                } catch (IllegalStateException ignored) {
                    // Already completed.
                }
            }
        }
    }
}
