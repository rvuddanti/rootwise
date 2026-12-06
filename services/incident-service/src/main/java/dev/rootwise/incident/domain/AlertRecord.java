package dev.rootwise.incident.domain;

import java.time.Instant;

public record AlertRecord(
        String fingerprint,
        String alertname,
        String service,
        String severity,
        String summary,
        Status status,
        Instant startsAt,
        Instant endsAt) {

    public enum Status { FIRING, RESOLVED }
}
