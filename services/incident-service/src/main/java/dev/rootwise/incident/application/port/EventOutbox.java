package dev.rootwise.incident.application.port;

import dev.rootwise.incident.application.EventEnvelope;

/**
 * Transactional outbox: events are stored in the same database transaction as the
 * state change and published to the event bus afterwards (see docs/adr/003).
 */
public interface EventOutbox {
    void enqueue(String stream, EventEnvelope event);
}
