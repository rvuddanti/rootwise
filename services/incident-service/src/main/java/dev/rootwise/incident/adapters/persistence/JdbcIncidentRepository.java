package dev.rootwise.incident.adapters.persistence;

import static dev.rootwise.incident.adapters.persistence.Sql.instant;
import static dev.rootwise.incident.adapters.persistence.Sql.ts;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rootwise.incident.application.port.IncidentRepository;
import dev.rootwise.incident.domain.AgentStep;
import dev.rootwise.incident.domain.AlertRecord;
import dev.rootwise.incident.domain.Analysis;
import dev.rootwise.incident.domain.Incident;
import dev.rootwise.incident.domain.IncidentStatus;
import dev.rootwise.incident.domain.RemediationAction;
import dev.rootwise.incident.domain.RemediationProposal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcIncidentRepository implements IncidentRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcIncidentRepository(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ------------------------------------------------------------------ incidents

    /** Arbitrary constant key for the transaction-scoped advisory lock ("ROOTWISE" in ASCII). */
    private static final long ALERT_INGESTION_LOCK = 0x53454E54494E454CL;

    @Override
    public void lockAlertIngestion() {
        // Released automatically at commit/rollback; blocks other ingesting transactions meanwhile.
        jdbc.sql("SELECT pg_advisory_xact_lock(:key)").param("key", ALERT_INGESTION_LOCK).query().listOfRows();
    }

    @Override
    public void insert(Incident i) {
        jdbc.sql("""
                INSERT INTO incidents (id, title, primary_service, severity, status, opened_at, updated_at, resolved_at)
                VALUES (:id, :title, :service, :severity, :status, :opened, :updated, :resolved)""")
                .param("id", i.id())
                .param("title", i.title())
                .param("service", i.primaryService())
                .param("severity", i.severity())
                .param("status", i.status().name())
                .param("opened", ts(i.openedAt()))
                .param("updated", ts(i.updatedAt()))
                .param("resolved", ts(i.resolvedAt()))
                .update();
    }

    @Override
    public void update(Incident i) {
        jdbc.sql("UPDATE incidents SET status = :status, updated_at = :updated, resolved_at = :resolved WHERE id = :id")
                .param("id", i.id())
                .param("status", i.status().name())
                .param("updated", ts(i.updatedAt()))
                .param("resolved", ts(i.resolvedAt()))
                .update();
    }

    @Override
    public Optional<Incident> findById(UUID id) {
        return jdbc.sql("SELECT * FROM incidents WHERE id = :id").param("id", id).query(this::incident).optional();
    }

    @Override
    public Optional<Incident> findLatestActiveOpenedSince(Instant since) {
        return jdbc.sql("""
                SELECT * FROM incidents
                WHERE status <> 'RESOLVED' AND opened_at >= :since
                ORDER BY opened_at DESC LIMIT 1""")
                .param("since", ts(since))
                .query(this::incident)
                .optional();
    }

    @Override
    public List<Incident> findRecent(int limit) {
        return jdbc.sql("SELECT * FROM incidents ORDER BY opened_at DESC LIMIT :limit")
                .param("limit", limit)
                .query(this::incident)
                .list();
    }

    private Incident incident(ResultSet rs, int row) throws SQLException {
        return new Incident(
                rs.getObject("id", UUID.class),
                rs.getString("title"),
                rs.getString("primary_service"),
                rs.getString("severity"),
                IncidentStatus.valueOf(rs.getString("status")),
                instant(rs, "opened_at"),
                instant(rs, "updated_at"),
                instant(rs, "resolved_at"));
    }

    // ------------------------------------------------------------------ alerts

    @Override
    public void addAlert(UUID incidentId, AlertRecord a) {
        jdbc.sql("""
                INSERT INTO alerts (incident_id, fingerprint, alertname, service, severity, summary, status, starts_at, ends_at)
                VALUES (:incident, :fp, :name, :service, :severity, :summary, :status, :starts, :ends)
                ON CONFLICT (incident_id, fingerprint)
                DO UPDATE SET status = EXCLUDED.status, starts_at = EXCLUDED.starts_at, ends_at = NULL""")
                .param("incident", incidentId)
                .param("fp", a.fingerprint())
                .param("name", a.alertname())
                .param("service", a.service())
                .param("severity", a.severity())
                .param("summary", a.summary())
                .param("status", a.status().name())
                .param("starts", ts(a.startsAt()))
                .param("ends", ts(a.endsAt()))
                .update();
    }

    @Override
    public Optional<UUID> findIncidentWithFiringAlert(String fingerprint) {
        return jdbc.sql("SELECT incident_id FROM alerts WHERE fingerprint = :fp AND status = 'FIRING' LIMIT 1")
                .param("fp", fingerprint)
                .query(UUID.class)
                .optional();
    }

    @Override
    public void resolveAlert(UUID incidentId, String fingerprint, Instant endsAt) {
        jdbc.sql("UPDATE alerts SET status = 'RESOLVED', ends_at = :ends WHERE incident_id = :incident AND fingerprint = :fp")
                .param("ends", ts(endsAt))
                .param("incident", incidentId)
                .param("fp", fingerprint)
                .update();
    }

    @Override
    public int countFiringAlerts(UUID incidentId) {
        return jdbc.sql("SELECT count(*) FROM alerts WHERE incident_id = :incident AND status = 'FIRING'")
                .param("incident", incidentId)
                .query(Integer.class)
                .single();
    }

    @Override
    public List<AlertRecord> alerts(UUID incidentId) {
        return jdbc.sql("SELECT * FROM alerts WHERE incident_id = :incident ORDER BY starts_at")
                .param("incident", incidentId)
                .query((rs, row) -> new AlertRecord(
                        rs.getString("fingerprint"),
                        rs.getString("alertname"),
                        rs.getString("service"),
                        rs.getString("severity"),
                        rs.getString("summary"),
                        AlertRecord.Status.valueOf(rs.getString("status")),
                        instant(rs, "starts_at"),
                        instant(rs, "ends_at")))
                .list();
    }

    // ------------------------------------------------------------------ analysis

    @Override
    public void addStep(UUID incidentId, AgentStep s) {
        jdbc.sql("""
                INSERT INTO agent_steps (incident_id, step, status, summary, duration_ms, recorded_at)
                VALUES (:incident, :step, :status, :summary, :duration, :at)""")
                .param("incident", incidentId)
                .param("step", s.step())
                .param("status", s.status())
                .param("summary", s.summary())
                .param("duration", s.durationMs())
                .param("at", ts(s.recordedAt()))
                .update();
    }

    @Override
    public List<AgentStep> steps(UUID incidentId) {
        return jdbc.sql("SELECT * FROM agent_steps WHERE incident_id = :incident ORDER BY id")
                .param("incident", incidentId)
                .query((rs, row) -> new AgentStep(
                        rs.getString("step"),
                        rs.getString("status"),
                        rs.getString("summary"),
                        (Long) rs.getObject("duration_ms"),
                        instant(rs, "recorded_at")))
                .list();
    }

    @Override
    public void saveAnalysis(UUID incidentId, Analysis analysis) {
        try {
            jdbc.sql("UPDATE incidents SET analysis = CAST(:analysis AS jsonb) WHERE id = :id")
                    .param("analysis", json.writeValueAsString(analysis))
                    .param("id", incidentId)
                    .update();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize analysis", e);
        }
    }

    @Override
    public Optional<Analysis> analysis(UUID incidentId) {
        return jdbc.sql("SELECT analysis::text FROM incidents WHERE id = :id AND analysis IS NOT NULL")
                .param("id", incidentId)
                .query(String.class)
                .optional()
                .map(text -> {
                    try {
                        return json.readValue(text, Analysis.class);
                    } catch (JsonProcessingException e) {
                        throw new IllegalStateException("corrupt analysis for " + incidentId, e);
                    }
                });
    }

    @Override
    public void savePostmortem(UUID incidentId, String markdown) {
        jdbc.sql("UPDATE incidents SET postmortem = :pm WHERE id = :id").param("pm", markdown).param("id", incidentId).update();
    }

    @Override
    public Optional<String> postmortem(UUID incidentId) {
        return jdbc.sql("SELECT postmortem FROM incidents WHERE id = :id AND postmortem IS NOT NULL")
                .param("id", incidentId)
                .query(String.class)
                .optional();
    }

    // ------------------------------------------------------------------ proposals

    @Override
    public void insertProposal(RemediationProposal p) {
        jdbc.sql("""
                INSERT INTO remediation_proposals
                  (id, incident_id, action, target_service, parameter, rationale, status, status_reason, decided_by, decided_at, created_at)
                VALUES (:id, :incident, :action, :target, :param, :rationale, :status, :reason, :by, :at, :created)""")
                .param("id", p.id())
                .param("incident", p.incidentId())
                .param("action", p.action().name())
                .param("target", p.targetService())
                .param("param", p.parameter())
                .param("rationale", p.rationale())
                .param("status", p.status().name())
                .param("reason", p.statusReason())
                .param("by", p.decidedBy())
                .param("at", ts(p.decidedAt()))
                .param("created", ts(p.createdAt()))
                .update();
    }

    @Override
    public boolean updateProposal(RemediationProposal p, RemediationProposal.Status expected) {
        return jdbc.sql("""
                UPDATE remediation_proposals
                SET status = :status, status_reason = :reason, decided_by = :by, decided_at = :at
                WHERE id = :id AND status = :expected""")
                .param("status", p.status().name())
                .param("reason", p.statusReason())
                .param("by", p.decidedBy())
                .param("at", ts(p.decidedAt()))
                .param("id", p.id())
                .param("expected", expected.name())
                .update() == 1;
    }

    @Override
    public Optional<RemediationProposal> findProposal(UUID incidentId, UUID proposalId) {
        return jdbc.sql("SELECT * FROM remediation_proposals WHERE incident_id = :incident AND id = :id")
                .param("incident", incidentId)
                .param("id", proposalId)
                .query(this::proposal)
                .optional();
    }

    @Override
    public List<RemediationProposal> proposals(UUID incidentId) {
        return jdbc.sql("SELECT * FROM remediation_proposals WHERE incident_id = :incident ORDER BY created_at")
                .param("incident", incidentId)
                .query(this::proposal)
                .list();
    }

    private RemediationProposal proposal(ResultSet rs, int row) throws SQLException {
        return new RemediationProposal(
                rs.getObject("id", UUID.class),
                rs.getObject("incident_id", UUID.class),
                RemediationAction.valueOf(rs.getString("action")),
                rs.getString("target_service"),
                rs.getString("parameter"),
                rs.getString("rationale"),
                RemediationProposal.Status.valueOf(rs.getString("status")),
                rs.getString("status_reason"),
                rs.getString("decided_by"),
                instant(rs, "decided_at"),
                instant(rs, "created_at"));
    }
}
