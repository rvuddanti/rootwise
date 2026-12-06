package dev.rootwise.incident.adapters.web;

import dev.rootwise.incident.application.port.IncidentNotifier;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Server-sent events. Clients receive a lightweight "incident changed" signal and
 * re-fetch the read model, so the stream never carries stale or partial state.
 */
@Component
public class SseHub implements IncidentNotifier {

    private record Subscription(SseEmitter emitter, UUID incidentId) {}

    private final List<Subscription> subscriptions = new CopyOnWriteArrayList<>();

    public SseEmitter subscribe(UUID incidentId) {
        SseEmitter emitter = new SseEmitter(30 * 60 * 1000L);
        Subscription sub = new Subscription(emitter, incidentId);
        subscriptions.add(sub);
        emitter.onCompletion(() -> subscriptions.remove(sub));
        emitter.onTimeout(() -> subscriptions.remove(sub));
        emitter.onError(e -> subscriptions.remove(sub));
        send(sub, SseEmitter.event().name("ready").data(Map.of("ok", true)));
        return emitter;
    }

    @Override
    public void incidentChanged(UUID incidentId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    broadcast(incidentId);
                }
            });
        } else {
            broadcast(incidentId);
        }
    }

    private void broadcast(UUID incidentId) {
        for (Subscription sub : subscriptions) {
            if (sub.incidentId() == null || sub.incidentId().equals(incidentId)) {
                send(sub, SseEmitter.event().name("incident").data(Map.of("id", incidentId.toString())));
            }
        }
    }

    @Scheduled(fixedRate = 15_000)
    public void heartbeat() {
        for (Subscription sub : subscriptions) {
            send(sub, SseEmitter.event().comment("keep-alive"));
        }
    }

    private void send(Subscription sub, SseEmitter.SseEventBuilder event) {
        try {
            sub.emitter().send(event);
        } catch (IOException | IllegalStateException e) {
            subscriptions.remove(sub);
        }
    }
}
