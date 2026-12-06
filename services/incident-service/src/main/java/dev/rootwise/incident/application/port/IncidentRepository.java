package dev.rootwise.incident.application.port;

import dev.rootwise.incident.domain.AgentStep;
import dev.rootwise.incident.domain.AlertRecord;
import dev.rootwise.incident.domain.Analysis;
import dev.rootwise.incident.domain.Incident;
import dev.rootwise.incident.domain.RemediationProposal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface IncidentRepository {

    /**
     * Serializes alert ingestion until the current transaction ends, so concurrent
     * webhooks for the same fault correlate into one incident instead of racing to open two.
     */
    void lockAlertIngestion();

    void insert(Incident incident);

    void update(Incident incident);

    Optional<Incident> findById(UUID id);

    Optional<Incident> findLatestActiveOpenedSince(Instant since);

    List<Incident> findRecent(int limit);

    void addAlert(UUID incidentId, AlertRecord alert);

    Optional<UUID> findIncidentWithFiringAlert(String fingerprint);

    void resolveAlert(UUID incidentId, String fingerprint, Instant endsAt);

    int countFiringAlerts(UUID incidentId);

    List<AlertRecord> alerts(UUID incidentId);

    void addStep(UUID incidentId, AgentStep step);

    List<AgentStep> steps(UUID incidentId);

    void saveAnalysis(UUID incidentId, Analysis analysis);

    Optional<Analysis> analysis(UUID incidentId);

    void savePostmortem(UUID incidentId, String markdown);

    Optional<String> postmortem(UUID incidentId);

    void insertProposal(RemediationProposal proposal);

    /** Compare-and-set update: only succeeds if the stored status still equals {@code expected}. */
    boolean updateProposal(RemediationProposal proposal, RemediationProposal.Status expected);

    Optional<RemediationProposal> findProposal(UUID incidentId, UUID proposalId);

    List<RemediationProposal> proposals(UUID incidentId);
}
