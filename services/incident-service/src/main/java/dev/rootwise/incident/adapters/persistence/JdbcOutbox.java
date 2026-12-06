package dev.rootwise.incident.adapters.persistence;

import static dev.rootwise.incident.adapters.persistence.Sql.ts;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rootwise.incident.application.EventEnvelope;
import dev.rootwise.incident.application.port.EventOutbox;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcOutbox implements EventOutbox {

    public record Pending(UUID id, String stream, String payload) {}

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcOutbox(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void enqueue(String stream, EventEnvelope event) {
        try {
            jdbc.sql("""
                    INSERT INTO outbox (id, stream, event_type, payload, created_at)
                    VALUES (:id, :stream, :type, CAST(:payload AS jsonb), :at)""")
                    .param("id", event.eventId())
                    .param("stream", stream)
                    .param("type", event.type())
                    .param("payload", json.writeValueAsString(event))
                    .param("at", ts(event.occurredAt()))
                    .update();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize event", e);
        }
    }

    /**
     * Locks a batch of unpublished events for one transport; must run inside a transaction.
     * Rows whose destination starts with {@code prefix} are selected, or, with
     * {@code exclude}, all other rows. Each transport has its own relay, so one broker
     * being down never blocks the other's events.
     */
    public List<Pending> lockBatch(int limit, String prefix, boolean exclude) {
        return jdbc.sql("""
                SELECT id, stream, payload::text AS payload FROM outbox
                WHERE published_at IS NULL AND (starts_with(stream, :prefix) <> :exclude)
                ORDER BY created_at
                LIMIT :limit
                FOR UPDATE SKIP LOCKED""")
                .param("limit", limit)
                .param("prefix", prefix)
                .param("exclude", exclude)
                .query((rs, row) -> new Pending(rs.getObject("id", UUID.class), rs.getString("stream"), rs.getString("payload")))
                .list();
    }

    public void markPublished(UUID id, Instant at) {
        jdbc.sql("UPDATE outbox SET published_at = :at WHERE id = :id").param("at", ts(at)).param("id", id).update();
    }
}
