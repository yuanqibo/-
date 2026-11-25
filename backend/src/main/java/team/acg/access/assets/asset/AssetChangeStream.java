package team.acg.access.assets.asset;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fan-out for asset catalog changes. Clients receive a tiny "assets-changed"
 * signal only; they then pull the delta endpoint with their own permissions, so
 * this stream never carries asset data or bypasses visibility rules.
 */
@Component
public class AssetChangeStream {
    private static final long EMITTER_TIMEOUT_MS = 30L * 60L * 1_000L;
    private static final long HEARTBEAT_MS = 20_000L;
    private static final long DEBOUNCE_MS = 150L;

    private final Map<String, SseEmitter> emitters = new ConcurrentHashMap<String, SseEmitter>();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1, runnable -> {
        Thread thread = new Thread(runnable, "asset-change-stream");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean flushScheduled = new AtomicBoolean(false);
    private volatile boolean heartbeatStarted = false;

    public SseEmitter subscribe() {
        ensureHeartbeat();
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        String id = UUID.randomUUID().toString();
        emitters.put(id, emitter);
        Runnable cleanup = () -> emitters.remove(id);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            try {
                emitter.complete();
            } catch (RuntimeException ignored) {
                // Already closed by the container.
            }
        });
        emitter.onError(error -> cleanup.run());
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().comment("connected"));
            }
        } catch (IOException error) {
            cleanup.run();
        }
        return emitter;
    }

    /** Broadcasts once the surrounding transaction commits; never on rollback. */
    public void publishAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publishSoon();
                }
            });
            return;
        }
        publishSoon();
    }

    /** Coalesces bursts (a 2,480-row import fires this thousands of times). */
    public void publishSoon() {
        if (emitters.isEmpty()) return;
        if (!flushScheduled.compareAndSet(false, true)) return;
        scheduler.schedule(() -> {
            flushScheduled.set(false);
            broadcast();
        }, DEBOUNCE_MS, TimeUnit.MILLISECONDS);
    }

    private void broadcast() {
        for (Map.Entry<String, SseEmitter> entry : emitters.entrySet()) {
            try {
                synchronized (entry.getValue()) {
                    entry.getValue().send(SseEmitter.event().name("assets-changed").data("changed"));
                }
            } catch (Exception error) {
                emitters.remove(entry.getKey());
                try {
                    entry.getValue().complete();
                } catch (RuntimeException ignored) {
                    // Already closed.
                }
            }
        }
    }

    private void ensureHeartbeat() {
        if (heartbeatStarted) return;
        synchronized (this) {
            if (heartbeatStarted) return;
            heartbeatStarted = true;
            scheduler.scheduleAtFixedRate(this::heartbeat, HEARTBEAT_MS, HEARTBEAT_MS, TimeUnit.MILLISECONDS);
        }
    }

    private void heartbeat() {
        for (Map.Entry<String, SseEmitter> entry : emitters.entrySet()) {
            try {
                synchronized (entry.getValue()) {
                    entry.getValue().send(SseEmitter.event().comment("ping"));
                }
            } catch (Exception error) {
                emitters.remove(entry.getKey());
            }
        }
    }

    int connectionCount() {
        return emitters.size();
    }

    @PreDestroy
    void shutdown() {
        scheduler.shutdownNow();
        emitters.values().forEach(emitter -> {
            try {
                emitter.complete();
            } catch (RuntimeException ignored) {
                // Best effort on shutdown.
            }
        });
        emitters.clear();
    }
}
