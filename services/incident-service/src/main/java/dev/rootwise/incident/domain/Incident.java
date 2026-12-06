package dev.rootwise.incident.domain;

import java.time.Instant;
import java.util.UUID;

public record Incident(
        UUID id,
        String title,
        String primaryService,
        String severity,
        IncidentStatus status,
        Instant openedAt,
        Instant updatedAt,
        Instant resolvedAt) {

    public static Incident open(UUID id, String title, String service, String severity, Instant now) {
        return new Incident(id, title, service, severity, IncidentStatus.OPEN, now, now, null);
    }

    public Incident transitionTo(IncidentStatus next, Instant now) {
        if (!status.canTransitionTo(next)) {
            throw new DomainException("Illegal incident transition " + status + " -> " + next);
        }
        return new Incident(id, title, primaryService, severity, next, openedAt, now,
                next == IncidentStatus.RESOLVED ? now : resolvedAt);
    }

    public boolean isActive() {
        return status != IncidentStatus.RESOLVED;
    }
}
