package dev.rootwise.incident.application;

import dev.rootwise.incident.domain.Incident;
import dev.rootwise.incident.domain.RemediationProposal;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Builds NotificationRequested events (contracts/events/notification-requested.schema.json).
 *
 * They go through the same transactional outbox as domain events, so a notification is
 * sent if and only if the state change it describes committed. The outbox destination
 * {@code amqp:<routing key>} tells the relay to publish to RabbitMQ instead of a stream.
 * Routing key: {@code <kind>.<severity>.<service>}, which lets each channel's queue bind
 * only the patterns it cares about (e.g. email: {@code approval_required.#}).
 */
public final class Notifications {

    public static final String DESTINATION_PREFIX = "amqp:";
    public static final String TYPE = "NotificationRequested";

    private Notifications() {}

    public record Notification(String destination, EventEnvelope event) {}

    public static Notification opened(Incident i, String baseUrl, Instant now) {
        return build("opened", i.severity(), i, "Incident opened: " + i.title(),
                "Rootwise opened an incident and started its analysis.", baseUrl, now,
                facts("incident", i.title(), "openedAt", i.openedAt().toString()));
    }

    public static Notification approvalRequired(Incident i, RemediationProposal p, String baseUrl, Instant now) {
        return build("approval_required", i.severity(), i, "Approval required: " + p.describe(),
                "Rootwise proposes: " + p.describe() + ". A responder must approve or reject it.", baseUrl, now,
                facts("incident", i.title(), "proposedAction", action(p), "rationale", p.rationale()));
    }

    public static Notification executed(Incident i, RemediationProposal p, String baseUrl, Instant now) {
        return build("executed", "info", i, "Remediation executed: " + p.describe(),
                p.describe() + " was approved by " + p.decidedBy() + " and executed.", baseUrl, now,
                facts("incident", i.title(), "action", action(p), "approvedBy", p.decidedBy()));
    }

    public static Notification failed(Incident i, RemediationProposal p, String error, String baseUrl, Instant now) {
        return build("failed", "critical", i, "Remediation FAILED: " + p.describe(),
                p.describe() + " failed: " + error + ". The incident needs manual attention.", baseUrl, now,
                facts("incident", i.title(), "action", action(p), "error", error));
    }

    public static Notification resolved(Incident i, String baseUrl, Instant now) {
        Instant end = i.resolvedAt() != null ? i.resolvedAt() : now;
        long minutes = Math.max(1, Duration.between(i.openedAt(), end).toMinutes());
        return build("resolved", "info", i, "Resolved: " + i.title(),
                "All alerts resolved after about " + minutes + " min.", baseUrl, now,
                facts("incident", i.title(), "durationMinutes", minutes));
    }

    public static Notification digest(String title, String message, Map<String, Object> facts, String baseUrl, Instant now) {
        Map<String, Object> p = payload("digest", "info", "all", title, message, baseUrl + "/#/reports", facts);
        return new Notification(DESTINATION_PREFIX + "digest.info.all",
                new EventEnvelope(UUID.randomUUID(), TYPE, now, null, p));
    }

    private static Notification build(String kind, String severity, Incident i, String title, String message,
                                      String baseUrl, Instant now, Map<String, Object> facts) {
        String sev = normaliseSeverity(severity);
        String service = i.primaryService().toLowerCase().replaceAll("[^a-z0-9-]", "-");
        Map<String, Object> p = payload(kind, sev, service, title, message, baseUrl + "/#/incidents/" + i.id(), facts);
        return new Notification(DESTINATION_PREFIX + kind + "." + sev + "." + service,
                new EventEnvelope(UUID.randomUUID(), TYPE, now, i.id(), p));
    }

    private static Map<String, Object> payload(String kind, String severity, String service, String title,
                                               String message, String url, Map<String, Object> facts) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("kind", kind);
        p.put("severity", severity);
        p.put("service", service);
        p.put("title", title.length() > 200 ? title.substring(0, 197) + "..." : title);
        p.put("message", message);
        p.put("url", url);
        p.put("facts", facts);
        return p;
    }

    static String normaliseSeverity(String severity) {
        if (severity == null) {
            return "warning";
        }
        String s = severity.toLowerCase();
        return switch (s) {
            case "critical", "page" -> "critical";
            case "info", "none" -> "info";
            default -> "warning";
        };
    }

    private static String action(RemediationProposal p) {
        return p.action().name() + " " + p.targetService() + (p.parameter() == null ? "" : " " + p.parameter());
    }

    private static Map<String, Object> facts(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int k = 0; k < kv.length; k += 2) {
            Object v = kv[k + 1];
            m.put((String) kv[k], v == null || v instanceof Number ? v : v.toString());
        }
        return m;
    }
}
