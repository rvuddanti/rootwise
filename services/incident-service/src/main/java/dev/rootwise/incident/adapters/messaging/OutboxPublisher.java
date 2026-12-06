package dev.rootwise.incident.adapters.messaging;

import static dev.rootwise.incident.application.Notifications.DESTINATION_PREFIX;

import dev.rootwise.incident.adapters.persistence.JdbcOutbox;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Relays outbox rows to their transport. Delivery is at-least-once: if the process dies
 * between publishing and the commit, the event is published again and consumers
 * de-duplicate on the event id.
 *
 * <ul>
 *   <li>Domain events go to Redis Streams (ordered, replayable, consumer groups) for ai-service.</li>
 *   <li>Notifications ({@code amqp:<routing key>}) go to the RabbitMQ topic exchange, with
 *       publisher confirms: a row is marked published only after the broker confirms it.</li>
 * </ul>
 * The two relays are independent (a bulkhead): RabbitMQ being down delays notifications
 * but never stalls incident analysis, and the reverse.
 */
@Component
public class OutboxPublisher {

    public static final String EXCHANGE = "rootwise.notifications";

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final JdbcOutbox outbox;
    private final StringRedisTemplate redis;
    private final RabbitTemplate rabbit;
    private final TransactionOperations tx;

    public OutboxPublisher(JdbcOutbox outbox, StringRedisTemplate redis, RabbitTemplate rabbit, TransactionOperations tx) {
        this.outbox = outbox;
        this.redis = redis;
        this.rabbit = rabbit;
        this.tx = tx;
    }

    @Scheduled(fixedDelay = 500)
    public void publishStreams() {
        try {
            tx.executeWithoutResult(status -> {
                for (JdbcOutbox.Pending p : outbox.lockBatch(50, DESTINATION_PREFIX, true)) {
                    redis.opsForStream().add(MapRecord.create(p.stream(), Map.of("event", p.payload())));
                    outbox.markPublished(p.id(), Instant.now());
                }
            });
        } catch (RuntimeException e) {
            log.warn("stream relay failed, will retry: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelay = 1000)
    public void publishNotifications() {
        try {
            tx.executeWithoutResult(status -> {
                List<JdbcOutbox.Pending> batch = outbox.lockBatch(50, DESTINATION_PREFIX, false);
                if (batch.isEmpty()) {
                    return;
                }
                rabbit.invoke(ops -> {
                    for (JdbcOutbox.Pending p : batch) {
                        ops.send(EXCHANGE, p.stream().substring(DESTINATION_PREFIX.length()), message(p));
                    }
                    ops.waitForConfirmsOrDie(5_000); // nack or timeout throws: rollback, retry the whole batch
                    return null;
                });
                Instant now = Instant.now();
                batch.forEach(p -> outbox.markPublished(p.id(), now));
            });
        } catch (RuntimeException e) {
            log.warn("notification relay failed, will retry: {}", e.getMessage());
        }
    }

    private static Message message(JdbcOutbox.Pending p) {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setContentEncoding("utf-8");
        props.setMessageId(p.id().toString());
        props.setType("NotificationRequested");
        props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        props.setAppId("incident-service");
        return new Message(p.payload().getBytes(StandardCharsets.UTF_8), props);
    }
}
