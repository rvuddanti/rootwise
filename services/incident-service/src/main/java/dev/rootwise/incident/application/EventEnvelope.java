package dev.rootwise.incident.application;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Wire envelope shared by all events (contracts/events/*.schema.json). */
public record EventEnvelope(UUID eventId, String type, Instant occurredAt, UUID incidentId, Map<String, Object> payload) {}
