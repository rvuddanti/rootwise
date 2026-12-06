package dev.rootwise.incident.application;

import dev.rootwise.incident.application.port.AuditLog;
import dev.rootwise.incident.application.port.DeploymentRepository;
import dev.rootwise.incident.application.port.EventOutbox;
import dev.rootwise.incident.application.port.IncidentNotifier;
import dev.rootwise.incident.application.port.IncidentRepository;
import dev.rootwise.incident.application.port.ProcessedEvents;
import dev.rootwise.incident.domain.AgentStep;
import dev.rootwise.incident.domain.Analysis;
import dev.rootwise.incident.domain.Incident;
import dev.rootwise.incident.domain.IncidentStatus;
import dev.rootwise.incident.domain.ProposedRemediation;
import dev.rootwise.incident.domain.RemediationPolicy;
import dev.rootwise.incident.domain.RemediationProposal;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applies analysis events from ai-service. Every handler is idempotent on the event id,
 * so redelivery after a crash is harmless.
 */
public class AnalysisEventHandler {

    private static final Logger log = LoggerFactory.getLogger(AnalysisEventHandler.class);

    private final IncidentRepository incidents;
    private final DeploymentRepository deployments;
    private final ProcessedEvents processed;
    private final IncidentNotifier notifier;
    private final AuditLog audit;
    private final RemediationPolicy policy;
    private final Clock clock;
    private final EventOutbox outbox;
    private final String uiBaseUrl;

    public AnalysisEventHandler(IncidentRepository incidents, DeploymentRepository deployments, ProcessedEvents processed,
                                IncidentNotifier notifier, AuditLog audit, RemediationPolicy policy, Clock clock,
                                EventOutbox outbox, String uiBaseUrl) {
        this.incidents = incidents;
        this.deployments = deployments;
        this.processed = processed;
        this.notifier = notifier;
        this.audit = audit;
        this.policy = policy;
        this.clock = clock;
        this.outbox = outbox;
        this.uiBaseUrl = uiBaseUrl;
    }

    @Transactional
    public void onStep(UUID eventId, UUID incidentId, AgentStep step) {
        Optional<Incident> incident = accept(eventId, incidentId);
        if (incident.isEmpty()) {
            return;
        }
        incidents.addStep(incidentId, step);
        if (incident.get().status() == IncidentStatus.OPEN) {
            incidents.update(incident.get().transitionTo(IncidentStatus.ANALYZING, clock.instant()));
        }
        notifier.incidentChanged(incidentId);
    }

    @Transactional
    public void onHypotheses(UUID eventId, UUID incidentId, Analysis analysis) {
        if (accept(eventId, incidentId).isEmpty()) {
            return;
        }
        incidents.saveAnalysis(incidentId, analysis);
        notifier.incidentChanged(incidentId);
    }

    @Transactional
    public void onProposal(UUID eventId, UUID incidentId, ProposedRemediation proposed) {
        Optional<Incident> found = accept(eventId, incidentId);
        if (found.isEmpty()) {
            return;
        }
        Incident incident = found.get();
        Instant now = clock.instant();

        Optional<String> violation = incident.isActive()
                ? policy.violation(proposed, deployments.history(proposed.targetService()),
                        deployments.currentVersion(proposed.targetService()).orElse(null))
                : Optional.of("incident is already resolved");

        if (violation.isPresent()) {
            RemediationProposal invalid = RemediationProposal.invalid(incidentId, proposed, violation.get(), now);
            incidents.insertProposal(invalid);
            audit.record("policy", "PROPOSAL_REJECTED_BY_POLICY", incidentId, invalid.describe() + ": " + violation.get());
            log.warn("rejected AI proposal for incident {}: {}", incidentId, violation.get());
        } else {
            RemediationProposal pending = RemediationProposal.pending(incidentId, proposed, now);
            incidents.insertProposal(pending);
            if (incident.status().canTransitionTo(IncidentStatus.PROPOSED)) {
                incidents.update(incident.transitionTo(IncidentStatus.PROPOSED, now));
            }
            audit.record("ai-service", "PROPOSAL_RECEIVED", incidentId, pending.describe());
            Notifications.Notification n = Notifications.approvalRequired(incident, pending, uiBaseUrl, now);
            outbox.enqueue(n.destination(), n.event());
        }
        notifier.incidentChanged(incidentId);
    }

    @Transactional
    public void onPostmortem(UUID eventId, UUID incidentId, String markdown) {
        if (accept(eventId, incidentId).isEmpty()) {
            return;
        }
        incidents.savePostmortem(incidentId, markdown);
        notifier.incidentChanged(incidentId);
    }

    private Optional<Incident> accept(UUID eventId, UUID incidentId) {
        if (!processed.markProcessed(eventId)) {
            log.debug("duplicate event {} ignored", eventId);
            return Optional.empty();
        }
        Optional<Incident> incident = incidents.findById(incidentId);
        if (incident.isEmpty()) {
            log.warn("event {} references unknown incident {}", eventId, incidentId);
        }
        return incident;
    }
}
