package dev.rootwise.incident.application;

import dev.rootwise.incident.domain.AgentStep;
import dev.rootwise.incident.domain.AlertRecord;
import dev.rootwise.incident.domain.Analysis;
import dev.rootwise.incident.domain.Incident;
import dev.rootwise.incident.domain.IncidentView;
import dev.rootwise.incident.domain.RemediationProposal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Builds the events incident-service publishes. Shapes follow contracts/events. */
public final class IncidentEvents {

    private IncidentEvents() {}

    public static EventEnvelope opened(Incident incident, List<AlertRecord> alerts, Instant now) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("title", incident.title());
        p.put("primaryService", incident.primaryService());
        p.put("severity", incident.severity());
        p.put("openedAt", incident.openedAt().toString());
        p.put("alerts", alerts.stream().map(IncidentEvents::alert).toList());
        return new EventEnvelope(UUID.randomUUID(), "IncidentOpened", now, incident.id(), p);
    }

    public static EventEnvelope resolved(IncidentView view, Instant now) {
        Incident i = view.incident();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("title", i.title());
        p.put("primaryService", i.primaryService());
        p.put("openedAt", i.openedAt().toString());
        p.put("resolvedAt", (i.resolvedAt() != null ? i.resolvedAt() : now).toString());
        p.put("alerts", view.alerts().stream().map(IncidentEvents::alert).toList());
        p.put("hypotheses", view.analysis() == null ? List.of()
                : view.analysis().hypotheses().stream().map(IncidentEvents::hypothesis).toList());
        p.put("actions", view.proposals().stream().map(IncidentEvents::action).toList());
        p.put("steps", view.steps().stream().filter(s -> !"started".equals(s.status())).map(IncidentEvents::step).toList());
        return new EventEnvelope(UUID.randomUUID(), "IncidentResolved", now, i.id(), p);
    }

    static Map<String, Object> alert(AlertRecord a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("alertname", a.alertname());
        m.put("service", a.service());
        m.put("severity", a.severity());
        m.put("summary", a.summary());
        m.put("status", a.status().name());
        m.put("startsAt", a.startsAt().toString());
        m.put("endsAt", a.endsAt() == null ? null : a.endsAt().toString());
        return m;
    }

    static Map<String, Object> hypothesis(Analysis.Hypothesis h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", h.title());
        m.put("service", h.service());
        m.put("category", h.category());
        m.put("confidence", h.confidence());
        m.put("reasoning", h.reasoning());
        return m;
    }

    static Map<String, Object> action(RemediationProposal r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", r.action().name());
        m.put("targetService", r.targetService());
        m.put("parameter", r.parameter());
        m.put("status", r.status().name());
        m.put("decidedBy", r.decidedBy());
        m.put("decidedAt", r.decidedAt() == null ? null : r.decidedAt().toString());
        return m;
    }

    static Map<String, Object> step(AgentStep s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("step", s.step());
        m.put("status", s.status());
        m.put("summary", s.summary());
        m.put("at", s.recordedAt().toString());
        return m;
    }
}
