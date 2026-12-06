package dev.rootwise.incident.application;

import java.time.Instant;

/** An alert notification as received from the alerting system, independent of its wire format. */
public record IncomingAlert(
        String fingerprint,
        String alertname,
        String service,
        String severity,
        String summary,
        boolean firing,
        Instant startsAt,
        Instant endsAt) {}
