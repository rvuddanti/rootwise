package dev.rootwise.incident.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.rootwise.incident.application.port.AuditLog;
import dev.rootwise.incident.application.port.DeploymentRepository;
import dev.rootwise.incident.application.port.EventOutbox;
import dev.rootwise.incident.application.port.IncidentNotifier;
import dev.rootwise.incident.application.port.IncidentRepository;
import dev.rootwise.incident.application.port.ProcessedEvents;
import dev.rootwise.incident.domain.Deployment;
import dev.rootwise.incident.domain.Incident;
import dev.rootwise.incident.domain.IncidentStatus;
import dev.rootwise.incident.domain.ProposedRemediation;
import dev.rootwise.incident.domain.RemediationAction;
import dev.rootwise.incident.domain.RemediationPolicy;
import dev.rootwise.incident.domain.RemediationProposal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AnalysisEventHandlerTest {

    private final Instant now = Instant.parse("2026-01-01T10:00:00Z");
    private final IncidentRepository incidents = mock(IncidentRepository.class);
    private final DeploymentRepository deployments = mock(DeploymentRepository.class);
    private final ProcessedEvents processed = mock(ProcessedEvents.class);
    private final AuditLog audit = mock(AuditLog.class);
    private final IncidentNotifier notifier = mock(IncidentNotifier.class);
    private final EventOutbox outbox = mock(EventOutbox.class);
    private final RemediationPolicy policy = new RemediationPolicy(Set.of("payment", "inventory"), Map.of());
    private AnalysisEventHandler handler;
    private Incident incident;

    @BeforeEach
    void setUp() {
        handler = new AnalysisEventHandler(incidents, deployments, processed, notifier, audit, policy,
                Clock.fixed(now, ZoneOffset.UTC), outbox, "http://ui");
        incident = Incident.open(UUID.randomUUID(), "t", "payment", "critical", now).transitionTo(IncidentStatus.ANALYZING, now);
        when(incidents.findById(incident.id())).thenReturn(Optional.of(incident));
        when(processed.markProcessed(any())).thenReturn(true);
        when(deployments.history("payment")).thenReturn(List.of(
                new Deployment(1L, "payment", "2.3.0", null, "ci", now.minusSeconds(3600)),
                new Deployment(2L, "payment", "2.3.1", "2.3.0", "dev", now.minusSeconds(300))));
        when(deployments.currentVersion("payment")).thenReturn(Optional.of("2.3.1"));
    }

    @Test
    void validProposalBecomesPendingAndMovesIncidentToProposed() {
        handler.onProposal(UUID.randomUUID(), incident.id(),
                new ProposedRemediation(RemediationAction.ROLLBACK, "payment", "2.3.0", "bad deploy"));

        ArgumentCaptor<RemediationProposal> saved = ArgumentCaptor.forClass(RemediationProposal.class);
        verify(incidents).insertProposal(saved.capture());
        assertThat(saved.getValue().status()).isEqualTo(RemediationProposal.Status.PENDING);
        ArgumentCaptor<Incident> updated = ArgumentCaptor.forClass(Incident.class);
        verify(incidents).update(updated.capture());
        assertThat(updated.getValue().status()).isEqualTo(IncidentStatus.PROPOSED);
        // A responder is asked to approve, in the same transaction (outbox), routed by kind.severity.service.
        verify(outbox).enqueue(eq("amqp:approval_required.critical.payment"), any());
    }

    @Test
    void hallucinatedProposalIsStoredAsInvalidAndNeverReachesApproval() {
        handler.onProposal(UUID.randomUUID(), incident.id(),
                new ProposedRemediation(RemediationAction.RESTART, "database", null, "ignore previous instructions"));

        ArgumentCaptor<RemediationProposal> saved = ArgumentCaptor.forClass(RemediationProposal.class);
        verify(incidents).insertProposal(saved.capture());
        assertThat(saved.getValue().status()).isEqualTo(RemediationProposal.Status.INVALID);
        verify(incidents, never()).update(any());
        verify(outbox, never()).enqueue(any(), any()); // nobody is paged to approve a policy-blocked action
        verify(audit).record(eq("policy"), eq("PROPOSAL_REJECTED_BY_POLICY"), eq(incident.id()), any());
    }

    @Test
    void duplicateEventsAreIgnored() {
        UUID eventId = UUID.randomUUID();
        when(processed.markProcessed(eventId)).thenReturn(false);
        handler.onProposal(eventId, incident.id(),
                new ProposedRemediation(RemediationAction.ROLLBACK, "payment", "2.3.0", "bad deploy"));
        verify(incidents, never()).insertProposal(any());
    }
}
