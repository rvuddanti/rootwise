package dev.rootwise.incident.application;

import dev.rootwise.incident.application.port.AuditLog;
import dev.rootwise.incident.application.port.EventOutbox;
import dev.rootwise.incident.application.port.IncidentNotifier;
import dev.rootwise.incident.application.port.IncidentRepository;
import dev.rootwise.incident.application.port.RemediationExecutor;
import dev.rootwise.incident.domain.DomainException;
import dev.rootwise.incident.domain.Incident;
import dev.rootwise.incident.domain.IncidentStatus;
import dev.rootwise.incident.domain.NotFoundException;
import dev.rootwise.incident.domain.RemediationProposal;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Human-in-the-loop remediation. Approval and execution are separate transactions:
 * the approval is durable before any side effect happens, and the outcome of the
 * side effect is recorded afterwards.
 */
public class RemediationService {

    private static final Logger log = LoggerFactory.getLogger(RemediationService.class);

    private final IncidentRepository incidents;
    private final RemediationExecutor executor;
    private final DeploymentService deployments;
    private final AuditLog audit;
    private final IncidentNotifier notifier;
    private final TransactionOperations tx;
    private final Clock clock;
    private final EventOutbox outbox;
    private final String uiBaseUrl;

    public RemediationService(IncidentRepository incidents, RemediationExecutor executor, DeploymentService deployments,
                              AuditLog audit, IncidentNotifier notifier, TransactionOperations tx, Clock clock,
                              EventOutbox outbox, String uiBaseUrl) {
        this.incidents = incidents;
        this.executor = executor;
        this.deployments = deployments;
        this.audit = audit;
        this.notifier = notifier;
        this.tx = tx;
        this.clock = clock;
        this.outbox = outbox;
        this.uiBaseUrl = uiBaseUrl;
    }

    private void sendNotification(Notifications.Notification n) {
        outbox.enqueue(n.destination(), n.event());
    }

    public RemediationProposal approve(UUID incidentId, UUID proposalId, String actor) {
        RemediationProposal approved = tx.execute(status -> {
            RemediationProposal p = proposal(incidentId, proposalId);
            Incident incident = incidents.findById(incidentId).orElseThrow(() -> new NotFoundException("incident " + incidentId));
            RemediationProposal a = p.approve(actor, clock.instant());
            if (!incidents.updateProposal(a, RemediationProposal.Status.PENDING)) {
                throw new DomainException("proposal " + proposalId + " was decided concurrently");
            }
            incidents.update(incident.transitionTo(IncidentStatus.MITIGATING, clock.instant()));
            audit.record(actor, "APPROVED", incidentId, a.describe());
            notifier.incidentChanged(incidentId);
            return a;
        });

        try {
            execute(approved);
        } catch (RuntimeException e) {
            log.error("remediation {} failed", approved.id(), e);
            return tx.execute(status -> {
                RemediationProposal f = approved.failed(e.getMessage());
                incidents.updateProposal(f, RemediationProposal.Status.APPROVED);
                incidents.findById(incidentId).ifPresent(i -> {
                    if (i.status().canTransitionTo(IncidentStatus.PROPOSED)) {
                        incidents.update(i.transitionTo(IncidentStatus.PROPOSED, clock.instant()));
                    }
                    sendNotification(Notifications.failed(i, f, String.valueOf(e.getMessage()), uiBaseUrl, clock.instant()));
                });
                audit.record("rootwise", "EXECUTION_FAILED", incidentId, approved.describe() + ": " + e.getMessage());
                notifier.incidentChanged(incidentId);
                return f;
            });
        }

        return tx.execute(status -> {
            RemediationProposal done = approved.executed();
            incidents.updateProposal(done, RemediationProposal.Status.APPROVED);
            incidents.findById(incidentId).ifPresent(i -> {
                if (i.status().canTransitionTo(IncidentStatus.MITIGATED)) {
                    incidents.update(i.transitionTo(IncidentStatus.MITIGATED, clock.instant()));
                }
                sendNotification(Notifications.executed(i, done, uiBaseUrl, clock.instant()));
            });
            audit.record("rootwise", "EXECUTED", incidentId, approved.describe());
            notifier.incidentChanged(incidentId);
            return done;
        });
    }

    public RemediationProposal reject(UUID incidentId, UUID proposalId, String actor, String reason) {
        return tx.execute(status -> {
            RemediationProposal p = proposal(incidentId, proposalId);
            RemediationProposal r = p.reject(actor, reason, clock.instant());
            if (!incidents.updateProposal(r, RemediationProposal.Status.PENDING)) {
                throw new DomainException("proposal " + proposalId + " was decided concurrently");
            }
            incidents.findById(incidentId).ifPresent(i -> {
                boolean otherPending = incidents.proposals(incidentId).stream()
                        .anyMatch(o -> o.status() == RemediationProposal.Status.PENDING);
                if (!otherPending && i.status().canTransitionTo(IncidentStatus.ANALYZING)) {
                    incidents.update(i.transitionTo(IncidentStatus.ANALYZING, clock.instant()));
                }
            });
            audit.record(actor, "REJECTED", incidentId, r.describe() + (reason == null ? "" : ": " + reason));
            notifier.incidentChanged(incidentId);
            return r;
        });
    }

    private void execute(RemediationProposal p) {
        switch (p.action()) {
            case ROLLBACK -> deployments.deploy(p.targetService(), p.parameter(), "rootwise (approved by " + p.decidedBy() + ")");
            case RESTART -> executor.restart(p.targetService());
            case SET_FLAG -> executor.setFlag(p.targetService(), p.parameter(), true);
        }
    }

    private RemediationProposal proposal(UUID incidentId, UUID proposalId) {
        return incidents.findProposal(incidentId, proposalId)
                .orElseThrow(() -> new NotFoundException("proposal " + proposalId));
    }
}
