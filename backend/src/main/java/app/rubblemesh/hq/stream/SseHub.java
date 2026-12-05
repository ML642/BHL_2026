package app.rubblemesh.hq.stream;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Fan-out of {@code victim}, {@code link} and {@code rescuer} events to every open dashboard, with a 15 s heartbeat (SPEC §13.4). */
@Component
public class SseHub {
    private static final class Client {
        final SseEmitter emitter;

        Client(SseEmitter emitter) {
            this.emitter = emitter;
        }
    }

    private final List<Client> clients = new CopyOnWriteArrayList<>();
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "sse-hub");
        t.setDaemon(true);
        return t;
    });

    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(0L); // no timeout: the dashboard stays open all demo long
        Client client = new Client(emitter);
        clients.add(client);
        emitter.onCompletion(() -> clients.remove(client));
        emitter.onTimeout(() -> clients.remove(client));
        emitter.onError(e -> clients.remove(client));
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

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    private void broadcast(Supplier<SseEmitter.SseEventBuilder> eventFactory) {
        for (Client client : clients) {
            executor.execute(() -> send(client, eventFactory.get()));
        }
    }

    private void send(Client client, SseEmitter.SseEventBuilder event) {
        if (!clients.contains(client)) return;
        synchronized (client) {
            if (!clients.contains(client)) return;
            try {
                client.emitter.send(event);
            } catch (IOException | IllegalStateException e) {
                clients.remove(client);
                try {
                    client.emitter.complete();
                } catch (IllegalStateException ignored) {
                    // Already completed.
                }
            }
        }
    }
}
