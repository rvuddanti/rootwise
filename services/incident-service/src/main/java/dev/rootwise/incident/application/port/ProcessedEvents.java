package dev.rootwise.incident.application.port;

import java.util.UUID;

/** Inbox de-duplication for at-least-once delivery. */
public interface ProcessedEvents {
    /** @return true the first time an event id is seen, false for duplicates. */
    boolean markProcessed(UUID eventId);
}
