package dev.rootwise.incident.adapters.persistence;

import static dev.rootwise.incident.adapters.persistence.Sql.ts;

import dev.rootwise.incident.application.port.AuditLog;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcAuditLog implements AuditLog {

    private final JdbcClient jdbc;

    public JdbcAuditLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(String actor, String action, UUID incidentId, String detail) {
        jdbc.sql("INSERT INTO audit_log (at, actor, action, incident_id, detail) VALUES (:at, :actor, :action, :incident, :detail)")
                .param("at", ts(Instant.now()))
                .param("actor", actor)
                .param("action", action)
                .param("incident", incidentId)
                .param("detail", detail)
                .update();
    }
}
