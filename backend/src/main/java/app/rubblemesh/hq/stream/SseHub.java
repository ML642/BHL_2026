package app.rubblemesh.hq.stream;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Fan-out of {@code victim}, {@code link} and {@code rescuer} events to every open dashboard, with a 15 s heartbeat
 * (SPEC §13.4).
 *
 * Each dashboard has its own queue drained by at most one task at a time, so it gets events in publish order: two
 * quick updates of one victim never arrive swapped. A slow dashboard only delays itself; one that falls
 * {@link #MAX_QUEUED} events behind is dropped and reconnects. At most {@link #MAX_CLIENTS} dashboards at once.
 */
@Component
public class SseHub {
    static final int MAX_CLIENTS = 32;
    static final int MAX_QUEUED = 500;

    private static final class Client {
        final SseEmitter emitter;
        final Queue<SseEmitter.SseEventBuilder> queue = new ConcurrentLinkedQueue<>();
        final AtomicInteger queued = new AtomicInteger();
        final AtomicBoolean draining = new AtomicBoolean();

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

    /** @throws ResponseStatusException 503 when {@link #MAX_CLIENTS} dashboards are already open */
    public SseEmitter subscribe() {
        if (clients.size() >= MAX_CLIENTS) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "too many open dashboards");
        }
        SseEmitter emitter = new SseEmitter(0L); // no timeout: the dashboard stays open all demo long
        Client client = new Client(emitter);
        clients.add(client);
        emitter.onCompletion(() -> drop(client));
        emitter.onTimeout(() -> drop(client));
        emitter.onError(e -> drop(client));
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
            if (client.queued.incrementAndGet() > MAX_QUEUED) {
                close(client); // too slow to keep up; the dashboard reconnects and reloads
                continue;
            }
            client.queue.add(eventFactory.get());
            scheduleDrain(client);
        }
    }

    private void scheduleDrain(Client client) {
        if (client.draining.compareAndSet(false, true)) executor.execute(() -> drain(client));
    }

    /** Sends queued events in order; only one drain per client runs at a time. */
    private void drain(Client client) {
        try {
            SseEmitter.SseEventBuilder event;
            while ((event = client.queue.poll()) != null) {
                client.queued.decrementAndGet();
                if (!clients.contains(client)) continue;
                try {
                    client.emitter.send(event);
                } catch (IOException | IllegalStateException e) {
                    close(client);
                }
            }
        } finally {
            client.draining.set(false);
        }
        if (!client.queue.isEmpty()) scheduleDrain(client); // an event arrived after the loop ended
    }

    private void drop(Client client) {
        clients.remove(client);
        client.queue.clear();
    }

    private void close(Client client) {
        drop(client);
        try {
            client.emitter.complete();
        } catch (IllegalStateException ignored) {
            // Already completed.
        }
    }
}
