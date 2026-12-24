package com.tomato.live.tracking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages open SSE emitters for per-order customer tracking and the multiplexed Ops stream.
 * Sends a 15-second keepalive comment so reverse proxies (Nginx/Caddy) never drop idle connections.
 */
@Component
public class SseRegistry {

    private static final Logger log = LoggerFactory.getLogger(SseRegistry.class);
    private static final long EMITTER_TIMEOUT_MS = 10 * 60 * 1000L; // 10 minutes

    private final ConcurrentHashMap<String, CopyOnWriteArrayList<SseEmitter>> orderEmitters = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<SseEmitter> opsEmitters = new CopyOnWriteArrayList<>();

    public SseEmitter registerOrder(String orderId) {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        CopyOnWriteArrayList<SseEmitter> list = orderEmitters.computeIfAbsent(orderId, k -> new CopyOnWriteArrayList<>());
        list.add(emitter);

        Runnable cleanup = () -> removeOrderEmitter(orderId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());
        return emitter;
    }

    public SseEmitter registerOps() {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        opsEmitters.add(emitter);

        Runnable cleanup = () -> opsEmitters.remove(emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());
        return emitter;
    }

    public void sendToOrder(String orderId, String eventName, Object payload) {
        List<SseEmitter> list = orderEmitters.get(orderId);
        if (list == null || list.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : list) {
            if (!trySend(emitter, eventName, payload)) {
                removeOrderEmitter(orderId, emitter);
            }
        }
    }

    public void sendToOps(String eventName, Object payload) {
        if (opsEmitters.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : opsEmitters) {
            if (!trySend(emitter, eventName, payload)) {
                opsEmitters.remove(emitter);
            }
        }
    }

    public void completeOrder(String orderId) {
        List<SseEmitter> list = orderEmitters.remove(orderId);
        if (list == null) {
            return;
        }
        for (SseEmitter emitter : list) {
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // Already closed
            }
        }
    }

    public boolean trySend(SseEmitter emitter, String eventName, Object payload) {
        try {
            emitter.send(SseEmitter.event().name(eventName).data(payload));
            return true;
        } catch (Exception ex) {
            log.debug("SSE client send failed ({}): removing emitter", ex.getClass().getSimpleName());
            return false;
        }
    }

    public int countOrderSubscribers(String orderId) {
        List<SseEmitter> list = orderEmitters.get(orderId);
        return list == null ? 0 : list.size();
    }

    @Scheduled(fixedDelay = 15000L)
    public void sendKeepalives() {
        orderEmitters.forEach((orderId, list) -> {
            for (SseEmitter emitter : list) {
                if (!tryKeepalive(emitter)) {
                    removeOrderEmitter(orderId, emitter);
                }
            }
        });
        for (SseEmitter emitter : opsEmitters) {
            if (!tryKeepalive(emitter)) {
                opsEmitters.remove(emitter);
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        orderEmitters.values().forEach(list -> list.forEach(this::safeComplete));
        orderEmitters.clear();
        opsEmitters.forEach(this::safeComplete);
        opsEmitters.clear();
    }

    private boolean tryKeepalive(SseEmitter emitter) {
        try {
            emitter.send(SseEmitter.event().comment("keepalive"));
            return true;
        } catch (Exception ex) {
            log.debug("SSE keepalive failed ({}): removing emitter", ex.getClass().getSimpleName());
            return false;
        }
    }

    private void removeOrderEmitter(String orderId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> list = orderEmitters.get(orderId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                orderEmitters.remove(orderId, list);
            }
        }
    }

    private void safeComplete(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) {
            log.debug("Emitter already completed during shutdown");
        }
    }
}
