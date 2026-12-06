package dev.rootwise.incident.adapters.persistence;

import static dev.rootwise.incident.adapters.persistence.Sql.ts;

import dev.rootwise.incident.application.port.ProcessedEvents;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcProcessedEvents implements ProcessedEvents {

    private final JdbcClient jdbc;

    public JdbcProcessedEvents(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean markProcessed(UUID eventId) {
        return jdbc.sql("INSERT INTO processed_events (event_id, processed_at) VALUES (:id, :at) ON CONFLICT DO NOTHING")
                .param("id", eventId)
                .param("at", ts(Instant.now()))
                .update() == 1;
    }
}
